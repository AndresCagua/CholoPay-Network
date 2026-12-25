import assert from "node:assert/strict";
import test from "node:test";
import { createReceiverApi, DEFAULT_RECEIVER_TOKEN, SIERRA_RECEIVER_ACCOUNT_ID, normalizeReceiverJournals } from "../src/app/receiver-read-model.ts";

test("retains the existing synthetic receiver fixture by default", async () => {
  const api = createReceiverApi();
  const balance = await api.readBalance();
  const journals = await api.readAllJournals();
  assert.equal(balance.account_id, SIERRA_RECEIVER_ACCOUNT_ID);
  assert.equal(balance.balance_minor, 325);
  assert.equal(journals.length, 2);
  assert.equal(DEFAULT_RECEIVER_TOKEN, "phase20-public-receiver-token");
});

test("normalizes PublicJournal id to the journal_id consumed by the UI and CSV", () => {
  const [journal] = normalizeReceiverJournals([{ id: "public-journal-1", transaction_id: "tx-1", idempotency_key: "idem-1", correlation_id: "cor-1", entries: [], created_at: "2025-01-01T00:00:00Z" }]);
  assert.equal(journal.journal_id, "public-journal-1");
});

test("normalizes receiver tokens before sending them through the public client", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url, init) => { calls.push([String(url), init]); return new Response(JSON.stringify({ account_id: SIERRA_RECEIVER_ACCOUNT_ID, currency: "USD", balance_minor: 1, available_balance_minor: 1 }), { status: 200 }); };
  try {
    await createReceiverApi(SIERRA_RECEIVER_ACCOUNT_ID, `  ${DEFAULT_RECEIVER_TOKEN}  `, "/api").readBalance();
    assert.equal(calls[0][1].headers.Authorization, `Bearer ${DEFAULT_RECEIVER_TOKEN}`);
  } finally { globalThis.fetch = originalFetch; }
});

test("uses the same-origin proxy when an explicit API base is provided", async () => {
  const originalFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push([String(url), init]);
    return new Response(JSON.stringify({ account_id: SIERRA_RECEIVER_ACCOUNT_ID, currency: "USD", balance_minor: 325, available_balance_minor: 325 }), { status: 200, headers: { "Content-Type": "application/json" } });
  };
  try {
    const api = createReceiverApi(SIERRA_RECEIVER_ACCOUNT_ID, DEFAULT_RECEIVER_TOKEN, "/api");
    const balance = await api.readBalance();
    assert.equal(balance.balance_minor, 325);
    assert.equal(calls[0][0], `/api/v1/accounts/${SIERRA_RECEIVER_ACCOUNT_ID}/balance`);
    assert.equal(calls[0][1].headers.Authorization, `Bearer ${DEFAULT_RECEIVER_TOKEN}`);
  } finally {
    globalThis.fetch = originalFetch;
  }
});
