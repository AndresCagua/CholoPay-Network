import assert from "node:assert/strict";
import { chromium } from "playwright";

const accountId = "00000000-0000-4000-8000-000000000013";
const browser = await chromium.launch({ headless: true });
try {
  const page = await browser.newPage();
  let releaseStale;
  const stale = new Promise(resolve => { releaseStale = resolve; });
  let staleStarted;
  const started = new Promise(resolve => { staleStarted = resolve; });
  let refreshStarted;
  const refreshed = new Promise(resolve => { refreshStarted = resolve; });
  let accountLoads = 0;
  await page.route("**/api/**", async route => {
    const url = new URL(route.request().url());
    if (url.pathname === "/api/v1/accounts") {
      if (++accountLoads === 2) refreshStarted();
      return route.fulfill({ json: { accounts: [{ account_id: accountId, currency: "USD", balance_minor: 325, available_balance_minor: 325 }] } });
    }
    if (url.pathname.endsWith("/balance")) return route.fulfill({ json: { account_id: accountId, currency: "USD", balance_minor: 325, available_balance_minor: 325 } });
    if (url.pathname.endsWith("/movements")) {
      if (url.searchParams.has("cursor")) { staleStarted(); await stale; return route.fulfill({ json: { data: [], next_cursor: null } }); }
      return route.fulfill({ json: { data: [], next_cursor: "next-page" } });
    }
    if (url.pathname.endsWith("/journals") || url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
    return route.fulfill({ status: 404, body: "not found" });
  });
  await page.goto("http://127.0.0.1:8080", { waitUntil: "domcontentloaded" });
  await page.getByRole("button", { name: "Ver más movimientos" }).click();
  await started;
  await page.getByRole("button", { name: "Actualizar" }).click();
  await refreshed;
  await page.getByRole("button", { name: "Ver más movimientos" }).waitFor();
  releaseStale();
  await page.waitForTimeout(100);
  const more = page.getByRole("button", { name: "Ver más movimientos" });
  assert.equal(await more.count(), 1, "new load must clear the stale pagination loading state");
  assert.equal(await more.isEnabled(), true);
} finally {
  await browser.close();
}
