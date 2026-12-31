import assert from "node:assert/strict";
import { createServer } from "node:http";
import { once } from "node:events";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";
import react from "@vitejs/plugin-react";
import { createServer as createViteServer } from "vite";

const testDir = fileURLToPath(new URL(".", import.meta.url));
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
try {
  await vite.listen();
  const address = vite.httpServer.address();
  assert.ok(address && typeof address === "object");
  const origin = `http://127.0.0.1:${address.port}`;
  browser = await chromium.launch({ headless: true, executablePath: "/usr/bin/google-chrome" });
  const page = await browser.newPage();
  const unexpectedRequests = [];
  page.on("request", (request) => {
    const url = new URL(request.url());
    if (url.origin !== origin && url.origin !== "http://fake-issuer.test") unexpectedRequests.push(request.url());
  });
  // The browser-session module is the synthetic OIDC session fixture; any issuer traffic is intercepted locally.
  await page.route("http://fake-issuer.test/**", (route) => route.fulfill({ status: 404, body: "synthetic issuer only" }));

  let releaseBalanceB;
  let balanceBStarted;
  const balanceBRequest = new Promise((resolve) => { balanceBStarted = resolve; });
  const deferredBalanceB = new Promise((resolve) => { releaseBalanceB = resolve; });
  let releaseMovementsB;
  const deferredMovementsB = new Promise((resolve) => { releaseMovementsB = resolve; });
  let accountBLoadCount = 0;
  let releaseLatePreview;
  let latePreviewStarted;
  const latePreviewRequest = new Promise((resolve) => { latePreviewStarted = resolve; });
  const deferredLatePreview = new Promise((resolve) => { releaseLatePreview = resolve; });
  await page.route("**/api/**", async (route) => {
    const url = new URL(route.request().url());
    const path = url.pathname;
    if (path === "/api/v1/wallet/accounts") return route.fulfill({ json: { accounts: [
      { account_id: "account-a", currency: "USD", balance_minor: 123456, available_balance_minor: 123456 },
      { account_id: "account-b", currency: "USD", balance_minor: 765432, available_balance_minor: 765432 },
    ] } });
    if (path.endsWith("/payment-previews")) {
      const { payload } = JSON.parse(route.request().postData() ?? "{}");
      if (payload === "QR-ACCOUNT-A-LATE") { latePreviewStarted(); await deferredLatePreview; }
      return route.fulfill({ json: { ownerParticipantId: "owner-1", qrKeyId: "key-1", payloadHash: `hash-${payload}`, owner: "Banco sintético", recipient: `Destino ${payload}`, kind: "STATIC", amountMinor: null, currency: "USD" } });
    }
    if (path.endsWith("/account-a/balance")) return route.fulfill({ json: { account_id: "account-a", currency: "USD", balance_minor: 123456, available_balance_minor: 123456 } });
    if (path.endsWith("/account-a/movements")) return route.fulfill({ json: { data: [{ id: "movement-a", direction: "DEBIT", created_at: "ACCOUNT_A_MOVEMENT", amount_minor: 1200, currency: "USD" }], next_cursor: "account-a-next" } });
    if (path.endsWith("/account-a/journals") || path.endsWith("/account-a/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
    if (path.endsWith("/account-b/balance")) {
      accountBLoadCount++;
      if (accountBLoadCount === 1) {
        balanceBStarted();
        await deferredBalanceB;
        return route.fulfill({ status: 503, json: { detail: "synthetic account B balance failure" } });
      }
      return route.fulfill({ json: { account_id: "account-b", currency: "USD", balance_minor: 765432, available_balance_minor: 765432 } });
    }
    if (path.endsWith("/account-b/movements")) {
      if (accountBLoadCount === 1) {
        await deferredMovementsB;
        return route.fulfill({ status: 503, json: { detail: "synthetic account B movements failure" } });
      }
      return route.fulfill({ json: { data: [], next_cursor: null } });
    }
    if (path.endsWith("/account-b/journals") || path.endsWith("/account-b/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
    return route.fulfill({ status: 404, json: { detail: "unhandled synthetic wallet request" } });
  });

  await page.goto(origin, { waitUntil: "networkidle" });
  await page.locator(".balance-card").waitFor();
  await page.getByText("ACCOUNT_A_MOVEMENT").waitFor();
  await page.getByRole("button", { name: "Ver más movimientos" }).waitFor();
  await page.getByLabel("Payload del QR").fill("QR-ACCOUNT-A");
  await page.getByLabel("Importe USD (solo QR estático)").fill("12.50");
  await page.getByRole("button", { name: "Verificar QR con el banco" }).click();
  await page.getByText("Destino QR-ACCOUNT-A").waitFor();
  await page.getByLabel("Cuenta", { exact: true }).selectOption("account-b");
  await balanceBRequest;
  await page.getByRole("status").filter({ hasText: "Cargando saldo y movimientos" }).waitFor();
  assert.equal(await page.getByText("Destino QR-ACCOUNT-A").count(), 0, "A's preview must be invalidated as soon as B starts loading");
  assert.equal(await page.getByRole("button", { name: "Pagar QR" }).isDisabled(), true, "a stale A preview must not authorize payment during B loading");
  assert.equal(await page.locator(".balance-card").count(), 0, "A balance must disappear while B is unresolved");
  assert.equal(await page.getByText("ACCOUNT_A_MOVEMENT").count(), 0, "A movements must disappear while B is unresolved");
  assert.equal(await page.getByRole("button", { name: "Ver más movimientos" }).count(), 0, "A cursor must not remain available while B is unresolved");

  releaseBalanceB();
  releaseMovementsB();
  await page.getByRole("alert").filter({ hasText: "synthetic account B balance failure" }).waitFor();
  assert.equal(await page.getByText("Destino QR-ACCOUNT-A").count(), 0, "A's preview must remain invalidated after B fails");
  assert.equal(await page.getByRole("button", { name: "Pagar QR" }).isDisabled(), true, "a stale A preview must not authorize payment after B fails");
  assert.equal(await page.locator(".balance-card").count(), 0, "A balance must remain hidden after B fails");
  assert.equal(await page.getByText("ACCOUNT_A_MOVEMENT").count(), 0, "A movements must remain hidden after B fails");
  assert.equal(await page.getByRole("button", { name: "Ver más movimientos" }).count(), 0, "A cursor must remain cleared after B fails");

  await page.getByLabel("Payload del QR").fill("QR-ACCOUNT-A-LATE");
  await page.getByLabel("Importe USD (solo QR estático)").fill("12.50");
  await page.getByRole("button", { name: "Verificar QR con el banco" }).click();
  await latePreviewRequest;
  const stalePreviewResponse = page.waitForResponse((response) => response.url().includes("payment-previews") && response.request().postData()?.includes("QR-ACCOUNT-A-LATE"));
  await page.getByLabel("Cuenta", { exact: true }).selectOption("account-b");
  await page.getByText("Cuenta account-b").waitFor();
  releaseLatePreview();
  await stalePreviewResponse;
  assert.equal(await page.getByText("Destino QR-ACCOUNT-A-LATE").count(), 0, "a late preview from A must not apply after switching to B");
  assert.equal(await page.getByRole("button", { name: "Pagar QR" }).isDisabled(), true, "late A preview must not authorize payment after account B loads");
  assert.deepEqual(unexpectedRequests, [], "the harness must not send requests outside the local app or fake issuer");
  console.log("PASS: account switch clears prior balance, movements and cursor during a deferred B request and after B fails");
} finally {
  await browser?.close();
  await vite.close();
}
