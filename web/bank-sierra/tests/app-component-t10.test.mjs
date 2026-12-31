import test from "node:test";
import assert from "node:assert/strict";
import { build } from "esbuild";

const compiled = await build({
  stdin: { contents: 'import "@angular/compiler"; export { AppComponent } from "./src/app/app.component.ts";', resolveDir: new URL("../", import.meta.url).pathname, sourcefile: "component-test-entry.ts", loader: "ts" },
  bundle: true, platform: "node", format: "esm", write: false,
});
const { AppComponent } = await import(`data:text/javascript;base64,${Buffer.from(compiled.outputFiles[0].text).toString("base64")}`);

const makeComponent = () => new AppComponent({ markForCheck() {} });
const deferred = () => { let resolve; const promise = new Promise((done) => { resolve = done; }); return { promise, resolve }; };
const jsonResponse = (body, status = 200) => ({ ok: status >= 200 && status < 300, status, json: async () => body, text: async () => "" });
const preview = { ownerParticipantId: "owner", qrKeyId: "key", payloadHash: "a".repeat(64), owner: "Banco destino", recipient: "••••1234", kind: "STATIC", amountMinor: null, currency: null, reference: null };

test("a late QR preview cannot replace the preview state after the payload changes", async () => {
  const gate = deferred(); const oldFetch = globalThis.fetch;
  globalThis.fetch = async () => gate.promise;
  try {
    const component = makeComponent(); component.token = "access"; component.qrPayload = "payload-A";
    const pending = component.previewQr(); component.qrPayload = "payload-B"; component.onQrPayloadChange();
    gate.resolve(jsonResponse(preview)); await pending;
    assert.equal(component.qrPreview, null);
  } finally { globalThis.fetch = oldFetch; }
});

test("a definite 404 transfer rejection clears the attempt and unlocks correction", async () => {
  const oldFetch = globalThis.fetch;
  globalThis.fetch = async () => jsonResponse({ message: "destination not found" }, 404);
  try {
    const component = makeComponent(); component.token = "access"; component.accountId = "source";
    component.transferDestinationAccountId = "missing"; component.transferAmount = "1.00";
    await component.submitTransfer();
    assert.equal(component.pendingTransfer, null);
    assert.equal(component.pendingTransferKey, null);
    assert.equal(component.transferSending, false);
    assert.match(component.transferError, /destination not found/i);
  } finally { globalThis.fetch = oldFetch; }
});

test("CSV export failures are exposed as a component error", async () => {
  const oldFetch = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error("CSV offline"); };
  try {
    const component = makeComponent(); component.token = "access"; component.accountId = "source";
    await component.downloadCsv();
    assert.equal(component.csvError, "CSV offline");
  } finally { globalThis.fetch = oldFetch; }
});

test("logout clears QR state and ignores an in-flight old-session response", async () => {
  const gate = deferred(); const oldFetch = globalThis.fetch; const oldLocation = globalThis.location;
  globalThis.fetch = async () => gate.promise; globalThis.location = { origin: "http://localhost" };
  try {
    const component = makeComponent(); component.token = "access"; component.authenticated = true;
    component.qrSourceAccountId = "source"; component.qrPayload = "private-old-payload";
    component.qrPreview = preview; component.qrPending = { sourceAccountId: "source", payload: "private-old-payload", amountMinor: 125 };
    component.qrPendingKey = "old-key";
    const sending = component.retryQrPayment(); component.clearCustomer();
    gate.resolve(jsonResponse({ transfer_id: "old-transfer", journal_id: null, event_id: null, state: "COMPLETED", amount_minor: 125, currency: "USD", reference: null }));
    await sending;
    assert.equal(component.qrPayload, ""); assert.equal(component.qrPreview, null);
    assert.equal(component.qrPending, null); assert.equal(component.qrPendingKey, null);
    assert.equal(component.qrResult, null); assert.equal(component.qrState, null);
  } finally { globalThis.fetch = oldFetch; if (oldLocation === undefined) delete globalThis.location; else globalThis.location = oldLocation; }
});

test("a failed account-B history load never leaves account-A data or cursors visible", async () => {
  const oldFetch = globalThis.fetch;
  globalThis.fetch = async (input) => {
    const url = String(input);
    if (url.endsWith("/v1/wallet/accounts")) return jsonResponse({ accounts: [{ account_id: "account-B", currency: "USD", balance_minor: 200, available_balance_minor: 200 }] });
    if (url.endsWith("/account-B/balance")) throw new Error("history unavailable");
    return jsonResponse({ data: [{ journal_id: "stale-A" }], next_cursor: "stale-cursor" });
  };
  try {
    const component = makeComponent(); component.token = "access"; component.authenticated = true;
    component.accountId = "account-A"; component.balance = { account_id: "account-A", balance_minor: 100, available_balance_minor: 100, currency: "USD" };
    component.movements = [{ id: "movement-A" }]; component.nextMovementCursor = "cursor-A";
    component.journals = [{ journal_id: "journal-A" }]; component.transfers = [{ transaction_id: "transfer-A" }]; component.nextTransferCursor = "transfer-cursor-A";
    component.accountId = "account-B"; await component.loadReceiver();
    assert.equal(component.balance, null); assert.deepEqual(component.movements, []);
    assert.equal(component.nextMovementCursor, null); assert.deepEqual(component.journals, []);
    assert.deepEqual(component.transfers, []); assert.equal(component.nextTransferCursor, null);
    assert.equal(component.receiverError, "history unavailable");
  } finally { globalThis.fetch = oldFetch; }
});
