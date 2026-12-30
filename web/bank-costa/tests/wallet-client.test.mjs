import test from "node:test";
import assert from "node:assert/strict";
import { createWalletClient } from "../app/wallet-client.mjs";

const response = (body, status = 200) => ({ ok: status < 400, status, json: async () => body, text: async () => "journal_id\\n" });
const account = { account_id: "acct-1", currency: "USD", balance_minor: 3200, available_balance_minor: 3000 };
const qrPayment = { transfer_id: "transfer-1", journal_id: null, event_id: null, state: "PENDING", amount_minor: 1250, currency: "USD", reference: "order-1" };
const preview = { ownerParticipantId: "owner-1", qrKeyId: "qr-1", payloadHash: "a".repeat(64), owner: "Banco destino", recipient: "••••1234", kind: "STATIC", amountMinor: null, currency: null, reference: null };

test("lists wallet accounts with the OIDC bearer and returns authoritative balances", async () => {
  const calls = [];
  const api = createWalletClient("/api", "oidc-access", async (...args) => { calls.push(args); return response({ accounts: [account] }); });
  assert.deepEqual(await api.listAccounts(), { accounts: [account] });
  assert.equal(calls[0][0], "/api/v1/wallet/accounts");
  assert.equal(calls[0][1].method, "GET");
  assert.equal(calls[0][1].headers.Authorization, "Bearer oidc-access");
  assert.equal((await api.listAccounts()).accounts[0].available_balance_minor, 3000);
});

test("requests an authoritative customer-scoped QR preview", async () => {
  const calls = [];
  const api = createWalletClient("/api", "oidc-access", async (...args) => { calls.push(args); return response(preview); });
  assert.deepEqual(await api.previewQr("signed-payload"), preview);
  assert.equal(calls[0][0], "/api/v1/wallet/qr/payment-previews");
  assert.equal(calls[0][1].method, "POST");
  assert.equal(calls[0][1].headers.Authorization, "Bearer oidc-access");
  assert.deepEqual(JSON.parse(calls[0][1].body), { payload: "signed-payload" });
});

test("sends QR payment only to the OIDC wallet endpoint with the API schema body", async () => {
  const calls = [];
  const api = createWalletClient("/api", "oidc-access", async (...args) => { calls.push(args); return response(qrPayment, 202); });
  assert.deepEqual(await api.payQr({ sourceAccountId: "acct-1", payload: "signed-payload", amountMinor: 1250 }, "stable-key"), qrPayment);
  assert.equal(calls[0][0], "/api/v1/wallet/qr/payments");
  assert.equal(calls[0][1].headers.Authorization, "Bearer oidc-access");
  assert.equal(calls[0][1].headers["Idempotency-Key"], "stable-key");
  assert.deepEqual(JSON.parse(calls[0][1].body), { source_account_id: "acct-1", payload: "signed-payload", amount_minor: 1250 });
});

test("uses only wallet-scoped paths for balance, movements, journals, export, and transfers", async () => {
  const calls = [];
  const api = createWalletClient("/api", "oidc-access", async (...args) => { calls.push(args); return response({ data: [], next_cursor: null }); });
  await api.getBalance("acct-1"); await api.getMovements("acct-1"); await api.getJournals("acct-1"); await api.exportJournals("acct-1"); await api.getTransfers("acct-1");
  assert.deepEqual(calls.map(([url]) => url), ["/api/v1/wallet/accounts/acct-1/balance", "/api/v1/wallet/accounts/acct-1/movements?limit=25", "/api/v1/wallet/accounts/acct-1/journals?limit=25", "/api/v1/wallet/accounts/acct-1/journals/export", "/api/v1/wallet/accounts/acct-1/transfers?limit=25"]);
  assert.ok(calls.every(([, options]) => options.headers.Authorization === "Bearer oidc-access"));
});

test("creates a transfer only on the wallet endpoint with legacy-compatible body and idempotency header", async () => {
  const calls = [];
  const result = { transaction_id: "tx-1", journal_id: "journal-1", state: "COMPLETED" };
  const api = createWalletClient("/api", "oidc-access", async (...args) => { calls.push(args); return response(result); });
  assert.deepEqual(await api.createTransfer({ sourceAccountId: "acct-1", destinationAccountId: "acct-2", amountMinor: 1200, currency: "USD" }, "idem-1"), result);
  assert.equal(calls[0][0], "/api/v1/wallet/transfers");
  assert.equal(calls[0][1].headers.Authorization, "Bearer oidc-access");
  assert.equal(calls[0][1].headers["Idempotency-Key"], "idem-1");
  assert.deepEqual(JSON.parse(calls[0][1].body), { source_account_id: "acct-1", destination_account_id: "acct-2", amount_minor: 1200, currency: "USD" });
});

test("does not fetch without a customer access token", async () => {
  let calls = 0;
  const api = createWalletClient("/api", "", async () => { calls++; return response({}); });
  await assert.rejects(api.listAccounts(), /access token/);
  await assert.rejects(api.previewQr("payload"), /access token/);
  await assert.rejects(api.payQr({ sourceAccountId: "acct-1", payload: "payload" }, "key"), /access token/);
  assert.equal(calls, 0);
});
