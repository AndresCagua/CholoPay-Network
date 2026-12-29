import assert from "node:assert/strict";
import test from "node:test";
import { createQrPaymentApi, createQrPaymentIdempotencyKey, QrPaymentApiError } from "../src/qr-payment-client.mjs";

const jsonResponse = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

const input = { sourceAccountId: "source-1", payload: "cholokey://qr/1", amountMinor: 125 };

test("verifies a QR and sends the customer bearer with the payment request", async () => {
  const calls = [];
  const client = createQrPaymentApi("/api", "customer-token", async (url, init) => {
    calls.push([String(url), init]);
    return jsonResponse({ accepted: true, destination_participant_id: "bank-oriente", amount_minor: 125, currency: "USD", reference: "Compra" });
  });
  const result = await client.verify(input.payload);
  assert.equal(result.accepted, true);
  assert.equal(calls[0][0], "/api/v1/qr/verify");
  assert.equal(calls[0][1].headers.Authorization, undefined);
  assert.deepEqual(JSON.parse(calls[0][1].body), { payload: input.payload });
});

test("preserves the exact payload and idempotency key on uncertain retries", async () => {
  const calls = [];
  const result = { transfer_id: "tx-1", state: "PENDING", event_id: "event-1", amount_minor: 125, currency: "USD" };
  const client = createQrPaymentApi("/api", "customer-token", async (url, init) => { calls.push([String(url), init]); return jsonResponse(result, 202); });
  assert.deepEqual(await client.pay(input, "stable-key"), result);
  assert.deepEqual(await client.pay(input, "stable-key"), result);
  assert.equal(calls.length, 2);
  for (const [, init] of calls) {
    assert.equal(init.headers.Authorization, "Bearer customer-token");
    assert.equal(init.headers["Idempotency-Key"], "stable-key");
    assert.deepEqual(JSON.parse(init.body), { source_account_id: "source-1", payload: "cholokey://qr/1", amount_minor: 125 });
  }
});

test("rejects invalid input before making a QR payment request", async () => {
  let calls = 0;
  const client = createQrPaymentApi("/api", "customer-token", async () => { calls += 1; return jsonResponse({}); });
  await assert.rejects(client.pay({ sourceAccountId: "source-1", payload: "" }, "key"), /QR/i);
  await assert.rejects(client.pay(input, ""), /idempotencia/i);
  await assert.rejects(client.pay({ ...input, amountMinor: 0 }, "key"), /positivo/i);
  assert.equal(calls, 0);
});

test("preserves a problem body without inventing a payment state or changing retry identity", async () => {
  const calls = [];
  const rejected = createQrPaymentApi("/api", "customer-token", async (url, init) => { calls.push([url, init]); return jsonResponse({ state: "REJECTED", detail: "QR ya utilizado", code: "qr_used" }, 409); });
  const check = (error) => error instanceof QrPaymentApiError && error.status === 409 && /utilizado/i.test(error.message) && error.body?.state === undefined && error.body?.code === "qr_used";
  await assert.rejects(rejected.pay(input, "key"), check);
  await assert.rejects(rejected.pay(input, "key"), check);
  assert.equal(calls.length, 2);
  assert.equal(calls[0][1].headers["Idempotency-Key"], "key");
  assert.equal(calls[1][1].headers["Idempotency-Key"], "key");
  assert.deepEqual(JSON.parse(calls[1][1].body), JSON.parse(calls[0][1].body));
});

test("accepts only schema-valid successful rejection states", async () => {
  const rejected = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state: "REJECTED", transfer_id: "tx-1", amount_minor: 125, currency: "USD" }, 202));
  assert.equal((await rejected.pay(input, "key")).state, "REJECTED");

  const malformed = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state: "REJECTED", transfer_id: "tx-1" }, 202));
  await assert.rejects(malformed.pay(input, "key"), (error) => error instanceof QrPaymentApiError && error.status === 202);

  const problem = createQrPaymentApi("/api", "customer-token", async () => jsonResponse({ state: "REJECTED", transfer_id: "forged", amount_minor: 125, currency: "USD", detail: "QR ya utilizado" }, 409));
  await assert.rejects(problem.pay(input, "key"), (error) => error instanceof QrPaymentApiError && error.status === 409 && error.body?.state === undefined);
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
