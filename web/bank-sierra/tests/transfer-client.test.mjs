import assert from "node:assert/strict";
import test from "node:test";
import { createTransferApi, TransferApiError } from "../src/app/transfer-client.mjs";

const jsonResponse = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

test("reads authenticated account-scoped transfer history and preserves opaque cursors", async () => {
  const calls = [];
  const page = { data: [], next_cursor: "next" };
  const client = createTransferApi("https://bank.test/api", "customer-token", async (url, init) => { calls.push([String(url), init]); return jsonResponse(page); });
  assert.deepEqual(await client.read("account/one", { limit: 1, cursor: "opaque/cursor==" }), page);
  assert.equal(calls[0][0], "https://bank.test/api/v1/accounts/account%2Fone/transfers?limit=1&cursor=opaque%2Fcursor%3D%3D");
  assert.equal(calls[0][1].headers.Authorization, "Bearer customer-token");
  assert.equal(calls[0][1].cache, "no-store");
});

test("submits identical retries with the same customer token and idempotency key", async () => {
  const calls = [];
  const result = { transaction_id: "tx-1", journal_id: "journal-1", state: "COMPLETED" };
  const client = createTransferApi("/api", "customer-token", async (url, init) => { calls.push([String(url), init]); return jsonResponse(result, 202); });
  const input = { sourceAccountId: "source-1", destinationAccountId: "destination-1", amountMinor: 125, currency: "USD" };
  assert.deepEqual(await client.create(input, "stable-key"), result);
  assert.deepEqual(await client.create(input, "stable-key"), result);
  assert.equal(calls.length, 2);
  for (const [url, init] of calls) {
    assert.equal(url, "/api/v1/transfers");
    assert.equal(init.method, "POST");
    assert.equal(init.headers.Authorization, "Bearer customer-token");
    assert.equal(init.headers["Idempotency-Key"], "stable-key");
    assert.deepEqual(JSON.parse(init.body), { source_account_id: "source-1", destination_account_id: "destination-1", amount_minor: 125, currency: "USD" });
  }
});

test("rejects missing customer tokens and invalid transfer input before fetching", async () => {
  let calls = 0;
  const noToken = createTransferApi("/api", "", async () => { calls += 1; return jsonResponse({}); });
  await assert.rejects(noToken.read("account-1"), /customer token/i);
  const client = createTransferApi("/api", "customer-token", async () => { calls += 1; return jsonResponse({}); });
  await assert.rejects(client.read("account-1", { limit: 101 }), /límite/i);
  await assert.rejects(client.create({ sourceAccountId: "source-1", destinationAccountId: "destination-1", amountMinor: 0 }, "key"), /positivo/i);
  await assert.rejects(client.create({ sourceAccountId: "source-1", destinationAccountId: "destination-1", amountMinor: Number.MAX_SAFE_INTEGER + 1 }, "key"), /positivo/i);
  await assert.rejects(client.create({ sourceAccountId: "source-1", destinationAccountId: "destination-1", amountMinor: 1 }, ""), /idempotencia/i);
  assert.equal(calls, 0);
});

test("surfaces malformed successful JSON instead of returning a false success", async () => {
  const client = createTransferApi("/api", "customer-token", async () => new Response("truncated", { status: 202 }));
  await assert.rejects(client.create({ sourceAccountId: "source-1", destinationAccountId: "destination-1", amountMinor: 125 }, "stable-key"), /Unexpected token|JSON/i);
});

test("surfaces the bank-provided transfer error and status", async () => {
  const client = createTransferApi("/api", "customer-token", async () => jsonResponse({ detail: "Fondos insuficientes" }, 422));
  await assert.rejects(client.create({ sourceAccountId: "source-1", destinationAccountId: "destination-1", amountMinor: 125 }, "stable-key"),
    (error) => error instanceof TransferApiError && error.status === 422 && /Fondos insuficientes/.test(error.message));
});
