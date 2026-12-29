import test from "node:test";
import assert from "node:assert/strict";
import { createQrPaymentApi, createQrPaymentIdempotencyKey, QrPaymentApiError, classifyQrPaymentError } from "../app/qr-payment-client.mjs";

const jsonResponse = (body, status = 202) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

const payment = {
  transfer_id: "transfer-1",
  state: "PENDING",
  amount_minor: 1250,
  currency: "USD",
  event_id: "event-1",
};

test("sends QR payments with the customer bearer and replays the exact payload/key", async () => {
  const calls = [];
  const api = createQrPaymentApi("/api", "customer-token", async (url, init) => {
    calls.push({ url, init });
    return jsonResponse(payment);
  });
  const input = { sourceAccountId: "account-1", payload: "qr-payload", amountMinor: undefined };

  const first = await api.pay(input, "qr-key-1");
  const replay = await api.pay(input, "qr-key-1");

  assert.deepEqual(first, payment);
  assert.deepEqual(replay, payment);
  assert.equal(calls.length, 2);
  for (const call of calls) {
    assert.equal(call.url, "/api/v1/qr/payments");
    assert.equal(call.init.method, "POST");
    assert.equal(call.init.headers.Authorization, "Bearer customer-token");
    assert.equal(call.init.headers["Idempotency-Key"], "qr-key-1");
    assert.deepEqual(JSON.parse(call.init.body), { source_account_id: "account-1", payload: "qr-payload" });
  }
});

test("retries transport and 5xx uncertainty with the exact payload and idempotency key", async () => {
  const calls = [];
  let attempts = 0;
  const api = createQrPaymentApi("/api", "customer-token", async (url, init) => {
    calls.push({ url, init });
    attempts += 1;
    if (attempts === 1) throw new TypeError("network down");
    if (attempts === 2) return jsonResponse({ state: "REJECTED", detail: "backend unavailable" }, 503);
    return jsonResponse(payment);
  });
  const input = { sourceAccountId: "account-1", payload: "same", amountMinor: 1250 };

  await assert.rejects(api.pay(input, "stable-key"), (error) => error instanceof TypeError && classifyQrPaymentError(error) === "UNKNOWN_PENDING_RECONCILIATION");
  await assert.rejects(api.pay(input, "stable-key"), (error) => error instanceof QrPaymentApiError && error.status === 503 && classifyQrPaymentError(error) === "UNKNOWN_PENDING_RECONCILIATION");
  const result = await api.pay(input, "stable-key");

  assert.equal(result.state, "PENDING");
  assert.equal(calls.length, 3);
  for (const call of calls) {
    assert.equal(call.url, "/api/v1/qr/payments");
    assert.equal(call.init.headers["Idempotency-Key"], "stable-key");
    assert.deepEqual(JSON.parse(call.init.body), { source_account_id: input.sourceAccountId, payload: input.payload, amount_minor: input.amountMinor });
  }
  assert.equal(calls[0].init.body, calls[1].init.body);
  assert.equal(calls[1].init.body, calls[2].init.body);
});

test("rejects invalid amounts and missing idempotency keys before network calls", async () => {
  let calls = 0;
  const api = createQrPaymentApi("/api", "customer-token", async () => { calls += 1; return jsonResponse(payment); });
  await assert.rejects(api.pay({ sourceAccountId: "a", payload: "q", amountMinor: 0 }, "key"), /positivo/);
  await assert.rejects(api.pay({ sourceAccountId: "a", payload: "q" }, ""), /idempotencia/);
  assert.equal(calls, 0);
});

test("exposes HTTP errors without turning them into settlement claims", async () => {
  const api = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ detail: "QR inválido" }, 409));
  await assert.rejects(api.pay({ sourceAccountId: "a", payload: "q" }, "key"), (error) => {
    assert.ok(error instanceof QrPaymentApiError);
    assert.equal(error.status, 409);
    assert.equal(classifyQrPaymentError(error), null);
    return true;
  });
});

test("does not classify a problem response without an explicit payment state", async () => {
  const api = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ detail: "QR inválido" }, 400));
  await assert.rejects(api.pay({ sourceAccountId: "a", payload: "q" }, "key"), (error) => {
    assert.equal(classifyQrPaymentError(error), null);
    return true;
  });
});

test("classifies only a genuinely unconfirmed transport failure as retryable unknown", () => {
  assert.equal(classifyQrPaymentError(new TypeError("network down")), "UNKNOWN_PENDING_RECONCILIATION");
  assert.equal(classifyQrPaymentError(new Error("invalid successful response")), null);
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
