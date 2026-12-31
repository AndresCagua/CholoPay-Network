export class WalletApiError extends Error { constructor(message, status) { super(message); this.name = "WalletApiError"; this.status = status; } }
const message = (body, status) => typeof body?.detail === "string" ? body.detail : typeof body?.message === "string" ? body.message : `La API bancaria devolvió ${status}`;
const accountList = (v) => v && Array.isArray(v.accounts) && v.accounts.every((a) => a && typeof a.account_id === "string" && a.currency === "USD" && Number.isSafeInteger(a.balance_minor) && Number.isSafeInteger(a.available_balance_minor));
const previewResult = (v) => v && typeof v.ownerParticipantId === "string" && typeof v.qrKeyId === "string" && typeof v.payloadHash === "string" && typeof v.owner === "string" && typeof v.recipient === "string" && ["STATIC", "DYNAMIC"].includes(v.kind);
const paymentResult = (v) => v && typeof v.transfer_id === "string" && ["COMPLETED", "PENDING", "REJECTED", "UNKNOWN_PENDING_RECONCILIATION"].includes(v.state) && Number.isSafeInteger(v.amount_minor) && v.amount_minor > 0 && v.currency === "USD";
const pageResult = (v) => v && Array.isArray(v.data) && (typeof v.next_cursor === "string" || v.next_cursor === null);
export function createWalletClient(apiBaseUrl = "/api", accessToken, fetcher = globalThis.fetch) {
  const base = apiBaseUrl.replace(/\/+$/, ""); const token = accessToken?.trim();
  const request = async (path, { method = "GET", body, headers = {}, validate, text = false } = {}) => {
    if (!token) throw new Error("Se requiere un access token de cliente");
    const response = await fetcher(`${base}${path}`, { method, headers: { Accept: text ? "text/csv" : "application/json", Authorization: `Bearer ${token}`, ...(body === undefined ? {} : { "Content-Type": "application/json" }), ...headers }, cache: "no-store", ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
    let payload; try { payload = text ? await response.text() : await response.json(); } catch (error) { if (response.ok) throw error; payload = null; }
    if (!response.ok) throw new WalletApiError(text ? `La API bancaria devolvió ${response.status}` : message(payload, response.status), response.status);
    if (validate && !validate(payload)) throw new WalletApiError("La respuesta de la API wallet no cumple el contrato", response.status);
    return payload;
  };
  const accountPath = (id, operation) => `/v1/wallet/accounts/${encodeURIComponent(id)}/${operation}`;
  const pagePath = (id, operation, { limit = 25, cursor = null } = {}) => { if (!Number.isInteger(limit) || limit < 1 || limit > 100) throw new Error("El límite debe estar entre 1 y 100"); const q = new URLSearchParams({ limit: String(limit) }); if (cursor !== null) q.set("cursor", cursor); return `${accountPath(id, operation)}?${q}`; };
  return {
    async listAccounts() { return request("/v1/wallet/accounts", { validate: accountList }); },
    async getBalance(id) { if (!id) throw new Error("Se requiere accountId"); return request(accountPath(id, "balance")); },
    async getMovements(id, options) { if (!id) throw new Error("Se requiere accountId"); return request(pagePath(id, "movements", options), { validate: pageResult }); },
    async getJournals(id, options) { if (!id) throw new Error("Se requiere accountId"); const page = await request(pagePath(id, "journals", options), { validate: pageResult }); return { ...page, data: page.data.map((journal) => ({ ...journal, journal_id: journal.journal_id ?? journal.id })) }; },
    async exportJournals(id) { if (!id) throw new Error("Se requiere accountId"); return request(accountPath(id, "journals/export"), { text: true }); },
    async getTransfers(id, options) { if (!id) throw new Error("Se requiere accountId"); return request(pagePath(id, "transfers", options), { validate: pageResult }); },
    async previewQr(payload) { if (typeof payload !== "string" || !payload.trim()) throw new Error("Ingresa un payload QR"); return request("/v1/wallet/qr/payment-previews", { method: "POST", body: { payload: payload.trim() }, validate: previewResult }); },
    async payQr(input, idempotencyKey) { if (!input?.sourceAccountId || typeof input.payload !== "string" || !input.payload.trim()) throw new Error("Se requieren la cuenta de origen y el payload QR"); if (input.amountMinor !== undefined && (!Number.isSafeInteger(input.amountMinor) || input.amountMinor < 1)) throw new Error("El importe debe ser positivo en centavos"); const key = idempotencyKey?.trim(); if (!key) throw new Error("Se requiere una clave de idempotencia"); return request("/v1/wallet/qr/payments", { method: "POST", headers: { "Idempotency-Key": key }, body: { source_account_id: input.sourceAccountId, payload: input.payload.trim(), ...(input.amountMinor === undefined ? {} : { amount_minor: input.amountMinor }) }, validate: paymentResult }); },
    async createTransfer(input, idempotencyKey) { if (!input?.sourceAccountId || !input?.destinationAccountId) throw new Error("Se requieren las cuentas de origen y destino"); if (!Number.isSafeInteger(input.amountMinor) || input.amountMinor < 1) throw new Error("El importe debe ser positivo en centavos"); const key = idempotencyKey?.trim(); if (!key) throw new Error("Se requiere una clave de idempotencia"); return request("/v1/wallet/transfers", { method: "POST", headers: { "Idempotency-Key": key }, body: { source_account_id: input.sourceAccountId, destination_account_id: input.destinationAccountId, amount_minor: input.amountMinor, currency: input.currency ?? "USD", ...(input.correlationId ? { correlation_id: input.correlationId } : {}) } }); },
  };
}
