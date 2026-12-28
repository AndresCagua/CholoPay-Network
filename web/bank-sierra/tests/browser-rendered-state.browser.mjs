import assert from "node:assert/strict";
import { chromium } from "playwright";

const accountId = "00000000-0000-4000-8000-000000000013";
const response = (body, status = 200) => ({ status, contentType: "application/json", body: JSON.stringify(body) });

async function openWithRoutes(page, status = 200) {
  await page.route("**/api/**", async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === "/api/v1/accounts" && status !== 200) return route.fulfill({ status, body: "backend unavailable" });
    if (url.pathname === "/api/v1/accounts") return route.fulfill(response({ accounts: [{ account_id: accountId, currency: "USD", balance_minor: 325, available_balance_minor: 325 }] }));
    if (url.pathname.endsWith("/balance")) return route.fulfill(response({ account_id: accountId, currency: "USD", balance_minor: 325, available_balance_minor: 325 }));
    if (url.pathname.endsWith("/movements")) return route.fulfill(response({ data: [], next_cursor: null }));
    if (url.pathname.endsWith("/journals")) return route.fulfill(response({ data: [{ id: "journal-real-1", transaction_id: "tx-1", idempotency_key: "idem-1", correlation_id: "cor-1", entries: [], created_at: "2025-01-01T00:00:00Z" }], next_cursor: null }));
    if (url.pathname.endsWith("/transfers")) return route.fulfill(response({ data: [], next_cursor: null }));
    return route.fulfill({ status: 404, body: "not found" });
  });
  await page.goto("http://127.0.0.1:8080", { waitUntil: "domcontentloaded" });
}

const browser = await chromium.launch({ headless: true });
try {
  const successPage = await browser.newPage();
  await openWithRoutes(successPage);
  await successPage.getByText("journal-real-1").waitFor();
  assert.equal(await successPage.getByText("Cargando cuenta, saldo y movimientos…").count(), 0, "successful async load must leave the rendered loading state");
  await successPage.close();

  const errorPage = await browser.newPage();
  await openWithRoutes(errorPage, 503);
  await errorPage.getByRole("alert").waitFor();
  assert.match(await errorPage.getByRole("alert").innerText(), /503|no está disponible/i, "async errors must reach the rendered alert");
} finally {
  await browser.close();
}
