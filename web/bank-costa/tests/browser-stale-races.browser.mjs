import assert from "node:assert/strict";
import { chromium } from "playwright";

const browser = await chromium.launch({ headless: true });
try {
  const page = await browser.newPage();
  const stalePage = new Promise((resolve) => { page.__releaseStalePage = resolve; });
  await page.route("**/api/**", async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === "/api/v1/accounts") return route.fulfill({ json: { accounts: [
      { account_id: "account-a", currency: "USD", balance_minor: 1000, available_balance_minor: 1000 },
      { account_id: "account-b", currency: "USD", balance_minor: 2000, available_balance_minor: 2000 },
    ] } });
    if (url.pathname.endsWith("/balance")) return route.fulfill({ json: { account_id: url.pathname.split("/")[4], currency: "USD", balance_minor: 1000, available_balance_minor: 1000 } });
    if (url.pathname.endsWith("/movements")) {
      const accountId = url.pathname.split("/")[4];
      const cursor = url.searchParams.get("cursor");
      if (accountId === "account-a" && cursor === "a-next") {
        await stalePage;
        return route.fulfill({ json: { data: [{ id: "stale-a", account_id: accountId, amount_minor: 1, direction: "DEBIT", currency: "USD", created_at: "stale" }], next_cursor: null } });
      }
      return route.fulfill({ json: { data: [{ id: accountId === "account-a" ? "first-a" : "current-b", account_id: accountId, amount_minor: 10, direction: "CREDIT", currency: "USD", created_at: accountId }], next_cursor: accountId === "account-a" ? "a-next" : null } });
    }
    if (url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
    return route.fulfill({ status: 404, body: "not found" });
  });
  await page.goto("http://127.0.0.1:3000", { waitUntil: "domcontentloaded" });
  await page.getByLabel("Token sintético del cliente").fill("customer-token");
  await page.getByRole("button", { name: "Consultar cuentas" }).click();
  await page.getByText("account-a", { exact: true }).waitFor();
  await page.getByRole("button", { name: "Ver más movimientos" }).click();
  await page.getByLabel("Cuenta", { exact: true }).selectOption("account-b");
  await page.getByText("account-b", { exact: true }).waitFor();
  page.__releaseStalePage();
  await page.waitForTimeout(50);
  assert.equal(await page.getByText("stale", { exact: true }).count(), 0, "stale pagination must not append to the newly selected account");
  assert.ok(await page.getByText("account-b", { exact: true }).count() > 0);
} finally {
  await browser.close();
}
