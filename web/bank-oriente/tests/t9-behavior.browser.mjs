import assert from "node:assert/strict";
import { createServer } from "node:net";
import { once } from "node:events";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";
import react from "@vitejs/plugin-react";
import { createServer as createViteServer } from "vite";

const fakeSession = fileURLToPath(new URL("./browser-session.mjs", import.meta.url));
const portProbe = createServer();
portProbe.listen(0, "127.0.0.1");
await once(portProbe, "listening");
const port = portProbe.address().port;
await new Promise((resolve, reject) => portProbe.close((error) => error ? reject(error) : resolve()));
const vite = await createViteServer({
  configFile: false,
  root: fileURLToPath(new URL("../", import.meta.url)),
  plugins: [react()],
  resolve: { alias: [{ find: "./customer-session", replacement: fakeSession }] },
  server: { host: "127.0.0.1", port, strictPort: true },
});
let browser;
const cases = {
  qrRetry: testQrRetry,
  stalePreview: testStalePreview,
  completedAfterRefreshFailure: testCompletedAfterRefreshFailure,
  rejectedTransfer: testRejectedTransfer,
  stalePagination: testStalePagination,
  strictModeCallback: testStrictModeCallback,
};

try {
  await vite.listen();
  const address = vite.httpServer.address();
  assert.ok(address && typeof address === "object");
  const origin = `http://127.0.0.1:${address.port}`;
  browser = await chromium.launch({ headless: true, executablePath: "/usr/bin/google-chrome" });
  const selected = process.env.T9_CASE ? [[process.env.T9_CASE, cases[process.env.T9_CASE]]] : Object.entries(cases);
  assert.ok(selected.every(([, fn]) => typeof fn === "function"), `unknown T9_CASE=${process.env.T9_CASE}`);
  for (const [name, run] of selected) {
    const page = await browser.newPage();
    const outsideRequests = [];
    page.on("request", (request) => {
      const url = new URL(request.url());
      if (url.origin !== origin && url.origin !== "http://fake-issuer.test") outsideRequests.push(request.url());
    });
    await page.route("http://fake-issuer.test/**", (route) => route.fulfill({ status: 404, body: "synthetic issuer only" }));
    try {
      await run(page, origin);
      assert.deepEqual(outsideRequests, [], `${name}: no request may leave the loopback app/fake issuer`);
      console.log(`PASS ${name}`);
    } finally { await page.close(); }
  }
} finally {
  await browser?.close();
  await vite.close();
}

function account(id) { return { account_id: id, currency: "USD", balance_minor: 100000, available_balance_minor: 100000 }; }
function pageOf(data = [], next_cursor = null) { return { data, next_cursor }; }
function preview(payload) { return { ownerParticipantId: "owner-1", qrKeyId: `key-${payload}`, payloadHash: `hash-${payload}`, owner: "Banco sintético", recipient: `Destino ${payload}`, kind: "STATIC", amountMinor: null, currency: "USD" }; }
function movement(id) { return { id, direction: "DEBIT", created_at: id, amount_minor: 100, currency: "USD" }; }

async function prepareQr(page, payload = "QR-ORIGINAL") {
  await page.getByLabel("Payload del QR").fill(payload);
  await page.getByLabel("Importe USD (solo QR estático)").fill("12.50");
  await page.getByRole("button", { name: "Verificar QR con el banco" }).click();
  await page.getByText(`Destino ${payload}`).waitFor();
}

async function testQrRetry(page, origin) {
  const requests = [];
  let releaseRetry;
  let retryStarted;
  const retrySeen = new Promise((resolve) => { retryStarted = resolve; });
  const deferredRetry = new Promise((resolve) => { releaseRetry = resolve; });
  await page.route("**/api/**", async (route) => {
    const req = route.request(); const url = new URL(req.url()); const p = url.pathname;
    if (p === "/api/v1/wallet/accounts") return route.fulfill({ json: { accounts: [account("account-a")] } });
    if (p.endsWith("/balance")) return route.fulfill({ json: account("account-a") });
    if (p.endsWith("/movements") || p.endsWith("/journals") || p.endsWith("/transfers")) return route.fulfill({ json: pageOf() });
    if (p.endsWith("/payment-previews")) return route.fulfill({ json: preview(JSON.parse(req.postData()).payload) });
    if (p.endsWith("/qr/payments")) {
      requests.push({ key: req.headers()["idempotency-key"], body: JSON.parse(req.postData()) });
      if (requests.length === 1) return route.fulfill({ status: 503, json: { detail: "synthetic ambiguous timeout" } });
      retryStarted(); await deferredRetry;
      return route.fulfill({ json: { transfer_id: "transfer-1", state: "PENDING", amount_minor: 1250, currency: "USD" } });
    }
    return route.fulfill({ status: 404, json: { detail: "unhandled" } });
  });
  await page.goto(origin, { waitUntil: "networkidle" }); await page.locator(".balance-card").waitFor();
  await prepareQr(page);
  await page.getByRole("button", { name: "Pagar QR" }).click();
  await page.getByRole("button", { name: "Reintentar con la misma clave" }).waitFor();
  await page.getByRole("button", { name: "Reintentar con la misma clave" }).click();
  await retrySeen;
  assert.equal(requests.length, 2);
  assert.equal(requests[1].key, requests[0].key, "retry must retain idempotency key");
  assert.deepEqual(requests[1].body, requests[0].body, "retry must retain exact payment payload/account");
  assert.equal(requests[0].body.payload, "QR-ORIGINAL");
  releaseRetry();
  await page.getByText("PENDING", { exact: true }).waitFor();
}

async function testStalePreview(page, origin) {
  let releaseA;
  let startedA;
  const previewAStarted = new Promise((resolve) => { startedA = resolve; });
  const deferredA = new Promise((resolve) => { releaseA = resolve; });
  await page.route("**/api/**", async (route) => {
    const req = route.request(); const url = new URL(req.url()); const p = url.pathname;
    if (p === "/api/v1/wallet/accounts") return route.fulfill({ json: { accounts: [account("account-a")] } });
    if (p.endsWith("/balance")) return route.fulfill({ json: account("account-a") });
    if (p.endsWith("/movements") || p.endsWith("/journals") || p.endsWith("/transfers")) return route.fulfill({ json: pageOf() });
    if (p.endsWith("/payment-previews")) {
      const payload = JSON.parse(req.postData()).payload;
      if (payload === "QR-A") { startedA(); await deferredA; return route.fulfill({ json: preview(payload) }); }
      return route.fulfill({ json: preview(payload) });
    }
    return route.fulfill({ status: 404, json: { detail: "unhandled" } });
  });
  await page.goto(origin, { waitUntil: "networkidle" }); await page.locator(".balance-card").waitFor();
  const qrInput = page.getByLabel("Payload del QR");
  await qrInput.fill("QR-A"); await page.getByLabel("Importe USD (solo QR estático)").fill("12.50");
  await page.getByRole("button", { name: "Verificar QR con el banco" }).click(); await previewAStarted;
  const responseA = page.waitForResponse((response) => response.url().includes("payment-previews") && response.request().postData()?.includes("QR-A"));
  await qrInput.fill("QR-B");
  releaseA();
  await responseA;
  assert.equal(await page.getByText("Destino QR-A").count(), 0, "late A preview must not render for payload B");
  assert.equal(await page.getByRole("button", { name: "Pagar QR" }).isEnabled(), false, "stale A preview must not authorize a payment for B");
  await page.getByRole("button", { name: "Verificar QR con el banco" }).click();
  await page.getByText("Destino QR-B").waitFor();
}

async function testCompletedAfterRefreshFailure(page, origin) {
  let accountReads = 0;
  let failRefresh = false;
  await page.route("**/api/**", async (route) => {
    const req = route.request(); const p = new URL(req.url()).pathname;
    if (p === "/api/v1/wallet/accounts") {
      accountReads++;
      return failRefresh ? route.fulfill({ status: 503, json: { detail: "synthetic refresh failure" } }) : route.fulfill({ json: { accounts: [account("account-a")] } });
    }
    if (p.endsWith("/balance")) return route.fulfill({ json: account("account-a") });
    if (p.endsWith("/movements") || p.endsWith("/journals") || p.endsWith("/transfers")) return route.fulfill({ json: pageOf() });
    if (p.endsWith("/payment-previews")) return route.fulfill({ json: preview(JSON.parse(req.postData()).payload) });
    if (p.endsWith("/qr/payments")) return route.fulfill({ json: { transfer_id: "transfer-complete", journal_id: "journal-1", state: "COMPLETED", amount_minor: 1250, currency: "USD" } });
    return route.fulfill({ status: 404, json: { detail: "unhandled" } });
  });
  await page.goto(origin, { waitUntil: "networkidle" }); await page.locator(".balance-card").waitFor();
  const initialAccountReads = accountReads;
  await prepareQr(page); failRefresh = true; await page.getByRole("button", { name: "Pagar QR" }).click();
  await page.getByRole("status").filter({ hasText: "COMPLETED" }).waitFor();
  await page.getByRole("alert").filter({ hasText: "synthetic refresh failure" }).waitFor();
  assert.equal(await page.getByText("Pago local completado").count(), 1, "completed QR result must survive account refresh failure");
  assert.equal(accountReads, initialAccountReads + 1, "the failed account refresh must follow initial session loads");
}

async function testRejectedTransfer(page, origin) {
  let transferCalls = 0;
  await page.route("**/api/**", async (route) => {
    const p = new URL(route.request().url()).pathname;
    if (p === "/api/v1/wallet/accounts") return route.fulfill({ json: { accounts: [account("account-a")] } });
    if (p.endsWith("/balance")) return route.fulfill({ json: account("account-a") });
    if (p.endsWith("/wallet/transfers")) { transferCalls++; return route.fulfill({ status: 409, json: { detail: "synthetic definitive rejection" } }); }
    if (p.endsWith("/movements") || p.endsWith("/journals") || p.endsWith("/transfers")) return route.fulfill({ json: pageOf() });
    return route.fulfill({ status: 404, json: { detail: "unhandled" } });
  });
  await page.goto(origin, { waitUntil: "networkidle" }); await page.locator(".balance-card").waitFor();
  await page.getByLabel("Cuenta destino del mismo cliente").fill("account-b");
  await page.getByLabel("Importe USD", { exact: true }).fill("10.00");
  await page.getByRole("button", { name: "Enviar transferencia" }).click();
  await page.getByRole("alert").filter({ hasText: "synthetic definitive rejection" }).waitFor();
  assert.equal(await page.getByText(/Resultado incierto/).count(), 0, "definite 4xx must not retain pending retry state");
  assert.equal(await page.getByLabel("Cuenta destino del mismo cliente").isEnabled(), true);
  assert.equal(await page.getByLabel("Importe USD", { exact: true }).isEnabled(), true);
  assert.equal(await page.getByRole("button", { name: "Enviar transferencia" }).isEnabled(), true);
  assert.equal(transferCalls, 1);
}

async function testStalePagination(page, origin) {
  let releaseA;
  let startedA;
  const aPageStarted = new Promise((resolve) => { startedA = resolve; });
  const deferredA = new Promise((resolve) => { releaseA = resolve; });
  await page.route("**/api/**", async (route) => {
    const req = route.request(); const url = new URL(req.url()); const p = url.pathname;
    if (p === "/api/v1/wallet/accounts") return route.fulfill({ json: { accounts: [account("account-a"), account("account-b")] } });
    if (p.endsWith("/balance")) return route.fulfill({ json: account(p.includes("account-b") ? "account-b" : "account-a") });
    if (p.endsWith("/movements")) {
      if (p.includes("account-a") && url.searchParams.has("cursor")) { startedA(); await deferredA; return route.fulfill({ json: pageOf([movement("STALE_A_PAGE")], null) }); }
      if (p.includes("account-a")) return route.fulfill({ json: pageOf([movement("A_FIRST_PAGE")], "cursor-a") });
      return route.fulfill({ json: pageOf([movement("B_CURRENT_PAGE")], "cursor-b") });
    }
    if (p.endsWith("/journals") || p.endsWith("/transfers")) return route.fulfill({ json: pageOf() });
    return route.fulfill({ status: 404, json: { detail: "unhandled" } });
  });
  await page.goto(origin, { waitUntil: "networkidle" }); await page.getByText("A_FIRST_PAGE").waitFor();
  await page.getByRole("button", { name: "Ver más movimientos" }).click(); await aPageStarted;
  await page.getByLabel("Cuenta", { exact: true }).selectOption("account-b");
  await page.getByText("B_CURRENT_PAGE").waitFor();
  const responseA = page.waitForResponse((response) => response.url().includes("account-a/movements") && response.url().includes("cursor=cursor-a"));
  releaseA();
  await responseA;
  assert.equal(await page.getByText("STALE_A_PAGE").count(), 0, "late A page must not append to B");
  assert.equal(await page.getByText("B_CURRENT_PAGE").count(), 1, "B page must remain visible");
  assert.equal(await page.getByRole("button", { name: "Ver más movimientos" }).count(), 1, "A response must not replace B cursor");
}

async function testStrictModeCallback(page, origin) {
  let accountListCalls = 0;
  await page.route("**/api/**", async (route) => {
    const p = new URL(route.request().url()).pathname;
    if (p === "/api/v1/wallet/accounts") { accountListCalls++; return route.fulfill({ json: { accounts: [account("account-a")] } }); }
    if (p.endsWith("/balance")) return route.fulfill({ json: account("account-a") });
    if (p.endsWith("/movements") || p.endsWith("/journals") || p.endsWith("/transfers")) return route.fulfill({ json: pageOf() });
    return route.fulfill({ status: 404, json: { detail: "unhandled" } });
  });
  await page.goto(`${origin}/oidc/callback?code=synthetic-code&state=synthetic-state`, { waitUntil: "networkidle" });
  await page.locator(".balance-card").waitFor();
  assert.equal(await page.evaluate(() => globalThis.__syntheticOidcCallbackCount ?? 0), 1, "StrictMode must complete callback once");
  assert.ok(accountListCalls >= 1, "the live StrictMode effect must load accounts");
  assert.equal(new URL(page.url()).pathname, "/", "callback URL must be removed after completion");
}
