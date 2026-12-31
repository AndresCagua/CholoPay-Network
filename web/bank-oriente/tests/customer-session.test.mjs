import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
const app = await readFile(new URL("../src/App.tsx", import.meta.url), "utf8");
const session = await readFile(new URL("../src/customer-session.ts", import.meta.url), "utf8");
test("customer access uses in-memory OIDC code flow and the registered callback", () => {
  assert.match(session, /response_type:\s*"code"/);
  assert.match(session, /client_id:\s*"wallet-web"/);
  assert.match(session, /http:\/\/localhost:8180\/realms\/cholopay-local/);
  assert.match(session, /\$\{location\.origin\}\/oidc\/callback/);
  assert.match(session, /new MemoryStorage\(\)/);
  assert.doesNotMatch(session, /localStorage|sessionStorage/);
  assert.match(session, /user\.expired/);
  assert.match(session, /removeUser\(\)/);
  assert.doesNotMatch(session, /operator/i);
});
test("customer page has no manual credential field and clears customer state on logout", () => {
  assert.doesNotMatch(app, /customer-token|Token sintético del cliente|setCustomerToken/);
  assert.match(app, /signinRedirect\(\)/);
  assert.match(app, /removeUser\(\)/);
  assert.match(app, /setAccounts\(\[\]\)/);
  assert.match(app, /setInterval/);
  assert.match(app, /activeCustomerAccessToken/);
});
test("customer UI routes access through the wallet client, never the legacy-only clients", () => {
  assert.match(app, /createWalletClient/);
  assert.doesNotMatch(app, /createAccountClient|createTransferApi|createQrPaymentApi|\/v1\/accounts|\/v1\/qr\/payments|\/v1\/transfers/);
});
test("journal and transfer failures are isolated from balance and movements with stale-load protection", () => {
  assert.match(app, /const \[balance, movementPage\] = await Promise\.all/);
  assert.match(app, /Promise\.allSettled\(\[api\.getJournals/);
  assert.match(app, /if \(requestId !== loadGeneration\.current\) return;/);
  assert.match(app, /loadGeneration\.current\+\+/);
  assert.doesNotMatch(app, /Ingrese un token de cliente|Ingresa un token sintético/);
});

test("an unresolved QR attempt keeps its original key and blocks account or transfer changes", () => {
  assert.match(app, /disabled=\{[^}]*qrPaymentInput !== null/);
  assert.match(app, /pendingTransfer !== null \|\| qrPaymentInput !== null/);
  const accountLoader = app.match(/async function loadAccount[\s\S]*?\n  \}/)?.[0] ?? "";
  assert.doesNotMatch(accountLoader, /setQrPaymentInput\(null\)|setQrPaymentKey\(null\)/);
});

test("preview responses are applied only while their payload request remains current", () => {
  assert.match(app, /previewGeneration/);
  assert.match(app, /requestId === previewGeneration\.current && payload === qrPayload/);
  assert.match(app, /previewGeneration\.current\+\+/);
});

test("a confirmed QR result survives a later account-list refresh failure", () => {
  assert.match(app, /setQrPayment\(result\);[\s\S]*?try \{[\s\S]*?listAccounts\(\)[\s\S]*?catch/);
  assert.match(app, /catch \(reason\) \{\s*setAccountError\(reason instanceof Error/);
});

test("definitely rejected transfers release the pending form for correction", () => {
  assert.match(app, /WalletApiError/);
  assert.match(app, /reason\.status >= 400 && reason\.status < 500/);
  assert.match(app, /setPendingTransfer\(null\)/);
  assert.match(app, /setPendingTransferKey\(null\)/);
});

test("account changes clear all prior-account data and cursors before loading the new account", () => {
  const accountLoader = app.match(/async function loadAccount[\s\S]*?\n  \}/)?.[0] ?? "";
  const clearPriorAccountState = accountLoader.match(/const requestId = \+\+loadGeneration\.current;[\s\S]*?try \{/)?.[0] ?? "";
  assert.ok(clearPriorAccountState, "prior-account state must be cleared before requests start");
  for (const setter of [
    "setBalance(null)", "setMovements([])", "setNextCursor(null)",
    "setJournals([])", "setJournalCursor(null)", "setTransfers(null)", "setTransferNextCursor(null)",
  ]) assert.ok(clearPriorAccountState.includes(setter), `${setter} must not remain visible during the new account request`);
});

test("late pagination responses cannot append to another account or replace its cursor", () => {
  assert.match(app, /const pageRequestId = loadGeneration\.current/);
  assert.match(app, /if \(pageRequestId !== loadGeneration\.current\) return/);
  assert.match(app, /if \(pageRequestId === loadGeneration\.current\) setMoreLoading\(false\)/);
  assert.match(app, /if \(pageRequestId === loadGeneration\.current\) setTransferLoading\(false\)/);
});

test("StrictMode shares OIDC callback completion and lets the live effect load accounts", () => {
  assert.match(app, /customerCallbackPromise/);
  assert.match(app, /completeCustomerCallback/);
  assert.match(app, /if \(live\) await loadCustomerSession\(\)/);
});
