import assert from "node:assert/strict";
import test from "node:test";
import { QrPaymentApiError, createQrPaymentApi, createQrPaymentIdempotencyKey } from "../src/app/qr-payment-client.mjs";

const jsonResponse = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const input = { sourceAccountId: "source-1", payload: "cholokey.qr.v1.synthetic", amountMinor: 125 };

test("posts the QR payload with the customer bearer and stable idempotency key", async () => {
  const calls = [];
  const result = { transfer_id: "transfer-1", journal_id: "journal-1", state: "COMPLETED", amount_minor: 125, currency: "USD", reference: null };
  const client = createQrPaymentApi("/api", "customer-token", async (url, init) => { calls.push([String(url), init]); return jsonResponse(result); });

  assert.deepEqual(await client.pay(input, "qr-key-1"), result);
  assert.deepEqual(await client.pay(input, "qr-key-1"), result);
  assert.equal(calls.length, 2);
  for (const [url, init] of calls) {
    assert.equal(url, "/api/v1/qr/payments");
    assert.equal(init.method, "POST");
    assert.equal(init.headers.Authorization, "Bearer customer-token");
    assert.equal(init.headers["Idempotency-Key"], "qr-key-1");
    assert.deepEqual(JSON.parse(init.body), { source_account_id: "source-1", payload: input.payload, amount_minor: 125 });
  }
});

test("keeps every accepted QR lifecycle state distinct and rejects invalid success payloads", async () => {
  for (const state of ["PENDING", "UNKNOWN_PENDING_RECONCILIATION", "REJECTED", "COMPLETED"]) {
    const client = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state, transfer_id: "transfer-1", amount_minor: 125, currency: "USD", ...(state === "COMPLETED" ? { journal_id: "journal-1" } : {}) }, state === "COMPLETED" ? 200 : 202));
    const result = await client.pay(input, "stable-key");
    assert.equal(result.state, state);
  }
  const malformed = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state: "COMPLETED", transfer_id: "transfer-1", amount_minor: 125, currency: "USD" }));
  await assert.rejects(malformed.pay(input, "stable-key"), /journal/i);

  const malformedRejected = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state: "REJECTED", transfer_id: "transfer-1" }, 202));
  await assert.rejects(malformedRejected.pay(input, "stable-key"), (error) => error instanceof QrPaymentApiError && error.kind !== "REJECTED");
});

test("keeps a problem response non-terminal and preserves the exact retry identity", async () => {
  const calls = [];
  let attempt = 0;
  const client = createQrPaymentApi("/api", "customer-token", async (url, init) => {
    calls.push([String(url), init]);
    attempt += 1;
    return attempt === 1 ? jsonResponse({ state: "REJECTED", detail: "el QR expiró", code: "payload_expired" }, 409) : jsonResponse({ transfer_id: "transfer-1", state: "PENDING", event_id: "event-1", amount_minor: 125, currency: "USD" }, 202);
  });
  await assert.rejects(client.pay(input, "same-key"), (error) => error instanceof QrPaymentApiError && error.kind === null && error.status === 409);
  assert.equal((await client.pay(input, "same-key")).state, "PENDING");
  assert.equal(calls[0][1].headers["Idempotency-Key"], calls[1][1].headers["Idempotency-Key"]);
  assert.equal(calls[0][1].body, calls[1][1].body);
});

test("accepts only a schema-valid successful rejection and ignores rejection in problem bodies", async () => {
  const rejected = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state: "REJECTED", transfer_id: "transfer-1", amount_minor: 125, currency: "USD", detail: "el banco informó un rechazo durable" }, 202));
  const result = await rejected.pay(input, "stable-key");
  assert.equal(result.state, "REJECTED");

  for (const status of [400, 409]) {
    const problem = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state: "REJECTED", detail: "el QR expiró", code: "payload_expired" }, status));
    await assert.rejects(problem.pay(input, "stable-key"), (error) => error instanceof QrPaymentApiError && error.kind === null && error.status === status);
  }

  const unavailable = createQrPaymentApi("/api", "customer-token", async () => { throw new TypeError("network down"); });
  await assert.rejects(unavailable.pay(input, "stable-key"), (error) => error instanceof QrPaymentApiError && error.kind === "UNKNOWN_PENDING_RECONCILIATION" && error.status === 0);
});

test("validates customer token, payload, amount, and idempotency before fetching", async () => {
  let calls = 0;
  const fetcher = async () => { calls += 1; return jsonResponse({}); };
  await assert.rejects(createQrPaymentApi("/api", "", fetcher).pay(input, "key"), /customer token/i);
  const client = createQrPaymentApi("/api", "customer-token", fetcher);
  await assert.rejects(client.pay({ sourceAccountId: "", payload: input.payload }, "key"), /cuenta/i);
  await assert.rejects(client.pay({ sourceAccountId: "source-1", payload: "" }, "key"), /QR/i);
  await assert.rejects(client.pay({ ...input, amountMinor: 0 }, "key"), /positivo/i);
  await assert.rejects(client.pay(input, ""), /idempotencia/i);
  assert.equal(calls, 0);
});

test("prefers Web Crypto randomUUID when available", () => {
  let fallbackCalls = 0;
  const key = createQrPaymentIdempotencyKey({
    randomUUID: () => "uuid-from-randomUUID",
    getRandomValues() { fallbackCalls += 1; throw new Error("fallback should not run"); },
  });
  assert.equal(key, "uuid-from-randomUUID");
  assert.equal(fallbackCalls, 0);
});

test("creates a secure UUID idempotency key when randomUUID is unavailable", () => {
  let randomValuesCalls = 0;
  const key = createQrPaymentIdempotencyKey({
    getRandomValues(bytes) {
      randomValuesCalls += 1;
      bytes.fill(0);
      return bytes;
    },
  });
  assert.equal(key, "00000000-0000-4000-8000-000000000000");
  assert.equal(randomValuesCalls, 1);
  assert.throws(() => createQrPaymentIdempotencyKey({}), /segura/i);
});
