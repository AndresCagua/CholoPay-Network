import assert from "node:assert/strict";
import { chromium } from "playwright";

const browser = await chromium.launch({ headless: true });
try {
  const page = await browser.newPage();
  let releaseTransfers, transferStarted;
  const transfers = new Promise(resolve => { releaseTransfers = resolve; });
  const started = new Promise(resolve => { transferStarted = resolve; });
  await page.route("**/api/**", async route => {
    const url = new URL(route.request().url());
    if (url.pathname === "/api/v1/accounts") return route.fulfill({ json: { accounts: [{ account_id: "account-a", currency: "USD", balance_minor: 1000, available_balance_minor: 1000 }] } });
    if (url.pathname.endsWith("/balance")) return route.fulfill({ json: { account_id: "account-a", currency: "USD", balance_minor: 1000, available_balance_minor: 1000 } });
    if (url.pathname.endsWith("/movements")) return route.fulfill({ json: { data: [], next_cursor: url.searchParams.has("cursor") ? null : "next-page" } });
    if (url.pathname.endsWith("/transfers")) { transferStarted(); await transfers; return route.fulfill({ json: { data: [], next_cursor: null } }); }
    return route.fulfill({ status: 404, body: "not found" });
  });
  await page.goto("http://127.0.0.1:3000", { waitUntil: "domcontentloaded" });
  await page.getByLabel("Token sintético del cliente").fill("customer-token");
  await page.getByRole("button", { name: "Consultar cuentas" }).click();
  await started;
  await page.getByRole("button", { name: "Ver más movimientos" }).click();
  await page.getByRole("button", { name: "Ver más movimientos" }).waitFor({ state: "hidden" });
  releaseTransfers();
  await page.waitForTimeout(100);
  assert.equal(await page.getByText("Cargando transferencias…").count(), 0, "superseding the account load must not strand transfer loading");
  assert.equal(await page.getByRole("button", { name: "Consultar cuentas" }).isEnabled(), true);
} finally {
  await browser.close();
}
