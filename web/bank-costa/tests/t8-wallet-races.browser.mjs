import assert from "node:assert/strict";
import { createHash, generateKeyPairSync, sign } from "node:crypto";
import { spawn } from "node:child_process";
import { cp, mkdtemp, rm, symlink } from "node:fs/promises";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, "..");
const temporary = await mkdtemp(path.join(os.tmpdir(), "costa-t8-"));
let server;
let browser;

async function freePort() {
  const listener = net.createServer();
  await new Promise((resolve, reject) => listener.once("error", reject).listen(0, "127.0.0.1", resolve));
  const { port } = listener.address();
  await new Promise((resolve, reject) => listener.close((error) => error ? reject(error) : resolve()));
  return port;
}

async function within(promise, label, milliseconds = 10_000) {
  let timer;
  try {
    return await Promise.race([promise, new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error(`Timed out: ${label}`)), milliseconds);
    })]);
  } finally {
    clearTimeout(timer);
  }
}

const port = await freePort();
await cp(path.join(root, "app"), path.join(temporary, "app"), { recursive: true });
await cp(path.join(root, "next.config.mjs"), path.join(temporary, "next.config.mjs"));
await cp(path.join(root, "package.json"), path.join(temporary, "package.json"));
await cp(path.join(root, "middleware.ts"), path.join(temporary, "middleware.ts"));
await symlink(path.join(root, "node_modules"), path.join(temporary, "node_modules"), "dir");
const nextBin = path.join(root, "node_modules", "next", "dist", "bin", "next");
server = spawn(process.execPath, [nextBin, "dev", "--hostname", "127.0.0.1", "--port", String(port)], {
  cwd: temporary,
  env: { ...process.env, BANK_API_ORIGIN: "http://127.0.0.1:9", NEXT_TELEMETRY_DISABLED: "1" },
  stdio: ["ignore", "pipe", "pipe"],
});
let serverOutput = "";
server.stdout.on("data", (chunk) => { serverOutput += chunk.toString(); });
server.stderr.on("data", (chunk) => { serverOutput += chunk.toString(); });

try {
  const readyAt = Date.now() + 60_000;
  let ready = false;
  while (Date.now() < readyAt) {
    if (server.exitCode !== null) throw new Error(`Next dev exited early: ${serverOutput}`);
    try {
      const response = await fetch(`http://127.0.0.1:${port}`, { redirect: "manual", signal: AbortSignal.timeout(2000) });
      await response.body?.cancel();
      if (response.status < 500) { ready = true; break; }
    } catch {}
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  if (!ready) throw new Error(`Next dev did not become ready: ${serverOutput}`);
  browser = await chromium.launch({ executablePath: "/usr/bin/google-chrome", headless: true });
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwk = publicKey.export({ format: "jwk" });
  const issuer = "http://localhost:8180/realms/cholopay-local";
  const accountA = { account_id: "account-a", currency: "USD", balance_minor: 10000, available_balance_minor: 10000 };
  const accountB = { account_id: "account-b", currency: "USD", balance_minor: 20000, available_balance_minor: 20000 };

  async function openWallet(apiHandler, waitForAccount = true) {
    const page = await browser.newPage();
    const unexpectedRequests = [];
    await page.route("**/*", async (route) => {
      const url = new URL(route.request().url());
      const allowed = url.origin === `http://localhost:${port}` || url.origin === `http://127.0.0.1:${port}` || url.origin === "http://localhost:8180";
      if (!allowed) {
        unexpectedRequests.push(url.origin);
        return route.abort();
      }
      return route.fallback();
    });
    const authRequests = [];
    let challenge;
    await page.route("http://localhost:8180/**", async (route) => {
      const url = new URL(route.request().url());
      assert.equal(url.origin, "http://localhost:8180", "OIDC fixture must intercept provider traffic before network access");
      if (url.pathname.endsWith("/.well-known/openid-configuration")) return route.fulfill({ json: {
        issuer, authorization_endpoint: `${issuer}/protocol/openid-connect/auth`, token_endpoint: `${issuer}/protocol/openid-connect/token`, jwks_uri: `${issuer}/protocol/openid-connect/certs`, userinfo_endpoint: `${issuer}/protocol/openid-connect/userinfo`, end_session_endpoint: `${issuer}/protocol/openid-connect/logout`, response_types_supported: ["code"], subject_types_supported: ["public"], id_token_signing_alg_values_supported: ["RS256"], token_endpoint_auth_methods_supported: ["none"], code_challenge_methods_supported: ["S256"],
      } });
      if (url.pathname.endsWith("/protocol/openid-connect/certs")) return route.fulfill({ json: { keys: [{ ...jwk, kid: "t8-test-key", use: "sig", alg: "RS256" }] } });
      if (url.pathname.endsWith("/protocol/openid-connect/auth")) {
        challenge = url.searchParams.get("code_challenge");
        const state = url.searchParams.get("state");
        const nonce = url.searchParams.get("nonce");
        authRequests.push({ challenge, state, nonce });
        return route.fulfill({ status: 302, headers: { location: `${url.searchParams.get("redirect_uri")}?code=t8-code&state=${encodeURIComponent(state)}` } });
      }
      if (url.pathname.endsWith("/protocol/openid-connect/token")) {
        const form = new URLSearchParams(route.request().postData() ?? "");
        const verifier = form.get("code_verifier");
        assert.equal(createHash("sha256").update(verifier).digest("base64url"), challenge, "OIDC fixture verifies the real PKCE exchange");
        const now = Math.floor(Date.now() / 1000);
        const claims = { iss: issuer, sub: "t8-customer", aud: "wallet-web", iat: now, exp: now + 3600, nonce: authRequests.at(-1)?.nonce };
        const header = Buffer.from(JSON.stringify({ alg: "RS256", kid: "t8-test-key", typ: "JWT" })).toString("base64url");
        const payload = Buffer.from(JSON.stringify(claims)).toString("base64url");
        const data = `${header}.${payload}`;
        const idToken = `${data}.${sign("RSA-SHA256", Buffer.from(data), privateKey).toString("base64url")}`;
        return route.fulfill({ json: { access_token: "synthetic-t8-access", token_type: "Bearer", expires_in: 3600, id_token: idToken, scope: "openid profile" } });
      }
      return route.fulfill({ status: 404, body: "unexpected synthetic OIDC request" });
    });
    await page.route("**/api/**", async (route) => {
      if (route.request().headers().authorization !== "Bearer synthetic-t8-access") return route.fulfill({ status: 401, json: { detail: "missing fixture access token" } });
      return apiHandler(route);
    });
    await page.goto(`http://127.0.0.1:${port}/`);
    await page.waitForURL(`http://localhost:${port}/`);
    await page.getByRole("button", { name: "Iniciar sesión" }).click();
    if (waitForAccount) {
      try {
        await page.getByLabel("Cuenta de origen").waitFor({ timeout: 10_000 });
        await page.getByText("Saldo disponible").waitFor({ timeout: 10_000 });
        await page.getByText("Cargando saldo y movimientos…").waitFor({ state: "hidden", timeout: 10_000 });
      } catch (error) { throw new Error(`wallet session did not load: ${await page.locator("body").innerText()}\nOIDC authorizations: ${authRequests.length}\n${error}`); }
    } else {
      await page.getByRole("button", { name: "Cerrar sesión" }).waitFor();
    }
    assert.equal(authRequests.length, 1, "one synthetic OIDC authorization-code + PKCE exchange occurred");
    assert.deepEqual(unexpectedRequests, [], "browser requests must not escape to a real/shared provider or external network");
    return page;
  }

  // RED: each assertion below exercises the real browser UI and synthetic wallet/OIDC APIs.
  {
    let accountRefreshFailed = false;
    const page = await openWallet(async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith("/accounts")) {
        if (accountRefreshFailed) return route.fulfill({ status: 503, json: { detail: "refresh unavailable" } });
        return route.fulfill({ json: { accounts: [accountA] } });
      }
      if (url.pathname.endsWith("/balance")) return route.fulfill({ json: accountA });
      if (url.pathname.endsWith("/movements") || url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
      if (url.pathname.endsWith("/payment-previews")) return route.fulfill({ json: { ownerParticipantId: "owner", qrKeyId: "key", payloadHash: "hash", owner: "Banco", recipient: "Cliente", kind: "STATIC" } });
      if (url.pathname.endsWith("/qr/payments")) { accountRefreshFailed = true; return route.fulfill({ status: 202, json: { transfer_id: "tx-confirmed", journal_id: "journal-confirmed", event_id: null, state: "COMPLETED", amount_minor: 100, currency: "USD", reference: null } }); }
      return route.fulfill({ status: 404 });
    });
    await page.locator("#qr-payload").fill("qr-payload"); await page.locator("#qr-amount").fill("1.00"); await page.getByRole("button", { name: "Verificar QR" }).click(); await page.getByText("Vista previa verificada por el banco").waitFor(); await page.getByRole("button", { name: "Pagar QR" }).click();
    await page.getByRole("status").filter({ hasText: "Estado del pago QR" }).waitFor();
    assert.match(await page.getByRole("status").filter({ hasText: "Estado del pago QR" }).innerText(), /COMPLETED/, "confirmed QR result must survive a failed account refresh");
    await page.close();
  }

  {
    let releaseAccounts; let accountRequestStarted;
    const accountStarted = new Promise((resolve) => { accountRequestStarted = resolve; });
    const blocked = new Promise((resolve) => { releaseAccounts = resolve; });
    let accountCalls = 0;
    const page = await openWallet(async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith("/accounts")) { accountCalls++; if (accountCalls > 1) { accountRequestStarted(); await blocked; } return route.fulfill({ json: { accounts: [accountA] } }); }
      if (url.pathname.endsWith("/balance")) return route.fulfill({ json: accountA });
      if (url.pathname.endsWith("/movements") || url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
      return route.fulfill({ status: 404 });
    }, false);
    await within(accountStarted, "late account request"); await page.getByRole("button", { name: "Cerrar sesión" }).click(); releaseAccounts(); await page.waitForTimeout(100);
    assert.equal(await page.getByLabel("Cuenta de origen").count(), 0, "late account response after logout must not repopulate account UI");
    await page.close();
  }

  {
    let releaseA; let previewAStarted; const started = new Promise((resolve) => { previewAStarted = resolve; }); const blocked = new Promise((resolve) => { releaseA = resolve; });
    const page = await openWallet(async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith("/accounts")) return route.fulfill({ json: { accounts: [accountA] } });
      if (url.pathname.endsWith("/balance")) return route.fulfill({ json: accountA });
      if (url.pathname.endsWith("/movements") || url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
      if (url.pathname.endsWith("/payment-previews")) { const body = route.request().postDataJSON(); if (body.payload === "payload-A") { previewAStarted(); await blocked; } return route.fulfill({ json: { ownerParticipantId: "owner", qrKeyId: "key", payloadHash: body.payload, owner: body.payload, recipient: body.payload, kind: "STATIC" } }); }
      return route.fulfill({ status: 404 });
    });
    await page.locator("#qr-payload").fill("payload-A"); await page.getByRole("button", { name: "Verificar QR" }).click(); await within(started, "preview request A"); await page.locator("#qr-payload").fill("payload-B");
    const latePreview = page.waitForResponse((response) => response.url().endsWith("/payment-previews"));
    releaseA(); await latePreview; await page.waitForTimeout(100);
    assert.equal(await page.getByText("Vista previa verificada por el banco").count(), 0, "preview for changed payload must not apply after editing");
    assert.equal(await page.getByRole("button", { name: "Pagar QR" }).isEnabled(), false);
    await page.close();
  }

  {
    const page = await openWallet(async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith("/accounts")) return route.fulfill({ json: { accounts: [accountA] } });
      if (url.pathname.endsWith("/balance")) return route.fulfill({ json: accountA });
      if (url.pathname.endsWith("/movements") || url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
      if (url.pathname.endsWith("/payment-previews")) return route.fulfill({ json: { ownerParticipantId: "owner", qrKeyId: "key", payloadHash: "hash", owner: "Banco", recipient: "Cliente", kind: "STATIC" } });
      if (url.pathname.endsWith("/qr/payments")) return route.fulfill({ status: 400, json: { detail: "invalid_transfer" } });
      return route.fulfill({ status: 404 });
    });
    await page.locator("#qr-payload").fill("qr-payload"); await page.locator("#qr-amount").fill("1.00"); await page.getByRole("button", { name: "Verificar QR" }).click(); await page.getByText("Vista previa verificada por el banco").waitFor(); await page.getByRole("button", { name: "Pagar QR" }).click();
    await page.getByRole("alert").waitFor();
    assert.equal(await page.getByRole("button", { name: "Reintentar con la misma clave" }).count(), 0, "definitive 400 must not retain an invalid retry attempt");
    await page.close();
  }

  {
    const page = await openWallet(async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith("/accounts")) return route.fulfill({ json: { accounts: [accountA] } });
      if (url.pathname.endsWith("/balance")) return route.fulfill({ json: accountA });
      if (url.pathname.endsWith("/movements") || url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
      if (url.pathname.endsWith("/payment-previews")) return route.fulfill({ json: { ownerParticipantId: "owner", qrKeyId: "key", payloadHash: "hash", owner: "Banco", recipient: "Cliente", kind: "STATIC" } });
      if (url.pathname.endsWith("/qr/payments")) return route.fulfill({ status: 202, json: { transfer_id: "unknown", journal_id: null, event_id: null, state: "UNKNOWN_PENDING_RECONCILIATION", amount_minor: 100, currency: "USD", reference: null } });
      return route.fulfill({ status: 404 });
    });
    await page.locator("#qr-payload").fill("qr-payload"); await page.locator("#qr-amount").fill("1.00"); await page.getByRole("button", { name: "Verificar QR" }).click(); await page.getByText("Vista previa verificada por el banco").waitFor(); await page.getByRole("button", { name: "Pagar QR" }).click();
    await page.getByRole("button", { name: "Reintentar con la misma clave" }).waitFor();
    assert.equal(await page.getByRole("button", { name: "Reintentar con la misma clave" }).count(), 1, "uncertain reconciliation must expose same-key retry without an HTTP error");
    await page.close();
  }

  {
    let releaseHistory; let historyStarted; const started = new Promise((resolve) => { historyStarted = resolve; }); const blocked = new Promise((resolve) => { releaseHistory = resolve; });
    const page = await openWallet(async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith("/accounts")) return route.fulfill({ json: { accounts: [accountA, accountB] } });
      if (url.pathname.endsWith("/balance")) return route.fulfill({ json: url.pathname.includes("account-a") ? accountA : accountB });
      if (url.pathname.endsWith("/movements")) return route.fulfill({ json: { data: [], next_cursor: null } });
      if (url.pathname.endsWith("/transfers")) { if (url.pathname.includes("account-b")) { historyStarted(); await blocked; return route.fulfill({ status: 503, json: { detail: "history unavailable" } }); } return route.fulfill({ json: { data: [{ transaction_id: "transfer-a", journal_id: "journal-a", source_account_id: "account-a", destination_account_id: "account-b", amount_minor: 10, currency: "USD", direction: "DEBIT", state: "COMPLETED", created_at: "now" }], next_cursor: "a-next" } }); }
      return route.fulfill({ status: 404 });
    });
    await page.getByLabel("Cuenta de origen").selectOption("account-b"); await within(started, "account B history request"); releaseHistory(); await page.waitForTimeout(100);
    assert.equal(await page.getByText("transfer-a").count(), 0, "failed B history load must not leave A transfers visible under B");
    assert.equal(await page.getByRole("button", { name: "Ver más transferencias" }).count(), 0, "failed B history load must not preserve A cursor");
    await page.close();
  }

  for (const [ resource, buttonLabel ] of [
    ["movements", "Ver más movimientos"],
    ["transfers", "Ver más transferencias"],
  ]) {
    let releasePage; let pageStarted; const started = new Promise((resolve) => { pageStarted = resolve; }); const blocked = new Promise((resolve) => { releasePage = resolve; });
    let secondPageStarted; const secondPage = new Promise((resolve) => { secondPageStarted = resolve; });
    const paginatedRequests = [];
    const page = await openWallet(async (route) => {
      const url = new URL(route.request().url());
      if (url.pathname.endsWith("/accounts")) return route.fulfill({ json: { accounts: [accountA, accountB] } });
      if (url.pathname.endsWith("/balance")) return route.fulfill({ json: url.pathname.includes("account-a") ? accountA : accountB });
      if (url.pathname.endsWith(`/${resource}`)) { const cursor = url.searchParams.get("cursor"); paginatedRequests.push(`${url.pathname}?cursor=${cursor}`); if (url.pathname.includes("account-a") && cursor === "a-next") { pageStarted(); await blocked; return route.fulfill({ json: { data: [], next_cursor: "a-old-next" } }); } if (url.pathname.includes("account-b") && cursor !== null) { secondPageStarted(); return route.fulfill({ json: { data: [], next_cursor: null } }); } return route.fulfill({ json: { data: [], next_cursor: url.pathname.includes("account-a") ? "a-next" : "b-next" } }); }
      if (url.pathname.endsWith("/movements") || url.pathname.endsWith("/transfers")) return route.fulfill({ json: { data: [], next_cursor: null } });
      return route.fulfill({ status: 404 });
    });
    await page.getByRole("button", { name: buttonLabel }).click(); await within(started, `account A ${resource} pagination`); await page.getByLabel("Cuenta de origen").selectOption("account-b");
    await page.getByText("Cuenta account-b", { exact: true }).waitFor();
    await page.getByText("Cargando saldo y movimientos…").waitFor({ state: "hidden" });
    const latePage = page.waitForResponse((response) => new URL(response.url()).searchParams.get("cursor") === "a-next");
    releasePage(); await latePage; await page.waitForTimeout(100);
    await page.getByRole("button", { name: buttonLabel }).click(); await within(secondPage, `account B ${resource} pagination`);
    assert.equal(paginatedRequests.at(-1), `/api/v1/wallet/accounts/account-b/${resource}?cursor=b-next`, "late page from A must not replace B's pagination cursor");
    await page.close();
  }
} finally {
  if (browser) await browser.close();
  if (server && server.exitCode === null && server.signalCode === null) {
    const exited = new Promise((resolve) => server.once("exit", resolve));
    server.kill("SIGTERM");
    try { await within(exited, "Next dev shutdown", 3000); }
    catch { server.kill("SIGKILL"); await within(exited, "Next dev termination", 2000); }
  }
  await rm(temporary, { recursive: true, force: true });
}
