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
