import assert from "node:assert/strict";
import test from "node:test";
import { createAccountClient } from "../app/account-client.mjs";

const jsonResponse = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

test("reads customer-scoped accounts with the supplied bearer token", async () => {
  const calls = [];
  const client = createAccountClient("https://bank.test/api", "synthetic-customer", async (url, init) => { calls.push([String(url), init]); return jsonResponse({ accounts: [{ account_id: "account-1", balance_minor: 4200, available_balance_minor: 4200, currency: "USD" }] }); });
  const result = await client.listAccounts();
  assert.equal(result.accounts[0].account_id, "account-1");
  assert.equal(calls[0][0], "https://bank.test/api/v1/accounts");
  assert.equal(calls[0][1].headers.Authorization, "Bearer synthetic-customer");
});

test("reads balance for the selected account", async () => {
  const client = createAccountClient("https://bank.test/api", "synthetic-customer", async () => jsonResponse({ account_id: "account/one", balance_minor: 4200, available_balance_minor: 4000, currency: "USD" }));
  const result = await client.getBalance("account/one");
  assert.equal(result.account_id, "account/one");
  assert.equal(result.available_balance_minor, 4000);
});

test("preserves an opaque movements cursor as an encoded query value", async () => {
  const urls = [];
  const client = createAccountClient("https://bank.test/api", "synthetic-customer", async (url) => { urls.push(String(url)); return jsonResponse({ data: [], next_cursor: null }); });
  await client.getMovements("account-1", { limit: 25, cursor: "opaque/cursor==" });
  assert.match(urls[0], /\/v1\/accounts\/account-1\/movements\?/);
  assert.match(urls[0], /cursor=opaque%2Fcursor%3D%3D/);
});

test("does not call the bank API without a customer token", async () => {
  let calls = 0;
  const client = createAccountClient("/api", "", async () => { calls += 1; return jsonResponse({ accounts: [] }); });
  await assert.rejects(client.listAccounts(), /customer token/i);
  assert.equal(calls, 0);
});

test("surfaces malformed successful JSON instead of returning a false success", async () => {
  const client = createAccountClient("/api", "customer-token", async () => new Response("truncated", { status: 200 }));
  await assert.rejects(client.getBalance("account-1"), /Unexpected token|JSON/i);
});

test("surfaces the bank-provided authorization error", async () => {
  const client = createAccountClient("/api", "wrong-token", async () => jsonResponse({ detail: "Customer token is invalid", code: "unauthorized" }, 401));
  await assert.rejects(client.listAccounts(), /Customer token is invalid/);
});
