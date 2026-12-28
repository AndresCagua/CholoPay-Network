export class TransferApiError extends Error {
  constructor(message, status) {
    super(message);
    this.name = "TransferApiError";
    this.status = status;
  }
}

const toMessage = (body, status) => {
  if (body && typeof body.detail === "string" && body.detail.trim()) return body.detail;
  if (body && typeof body.message === "string" && body.message.trim()) return body.message;
  return `La API bancaria devolvió ${status}`;
};

export function createTransferApi(apiBaseUrl = "/api", customerToken, fetcher = globalThis.fetch) {
  const base = apiBaseUrl.replace(/\/+$/, "");
  const request = async (path, { method = "GET", body, extraHeaders = {} } = {}) => {
    const token = customerToken?.trim();
    if (!token) throw new Error("Se requiere un customer token sintético");
    const headers = { Accept: "application/json", Authorization: `Bearer ${token}`, ...extraHeaders };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const response = await fetcher(`${base}${path}`, {
      method, headers, cache: "no-store",
      ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    });
    let payload;
    try { payload = await response.json(); } catch (error) {
      if (response.ok) throw error;
      payload = null;
    }
    if (!response.ok) throw new TransferApiError(toMessage(payload, response.status), response.status);
    return payload;
  };

  return {
    async read(accountId, { limit = 25, cursor = null } = {}) {
      if (!accountId) throw new Error("Se requiere accountId");
      if (!Number.isInteger(limit) || limit < 1 || limit > 100) throw new Error("El límite de transferencias debe estar entre 1 y 100");
      const query = new URLSearchParams({ limit: String(limit) });
      if (cursor !== null) query.set("cursor", cursor);
      return await request(`/v1/accounts/${encodeURIComponent(accountId)}/transfers?${query.toString()}`);
    },
    async create(input, idempotencyKey) {
      if (!input?.sourceAccountId || !input?.destinationAccountId) throw new Error("Se requieren las cuentas de origen y destino");
      if (!Number.isSafeInteger(input.amountMinor) || input.amountMinor < 1) throw new Error("El importe debe ser positivo en centavos");
      const key = idempotencyKey?.trim();
      if (!key) throw new Error("Se requiere una clave de idempotencia");
      const payload = {
        source_account_id: input.sourceAccountId,
        destination_account_id: input.destinationAccountId,
        amount_minor: input.amountMinor,
        currency: input.currency ?? "USD",
      };
      if (input.correlationId) payload.correlation_id = input.correlationId;
      return await request("/v1/transfers", { method: "POST", extraHeaders: { "Idempotency-Key": key }, body: payload });
    },
  };
}
