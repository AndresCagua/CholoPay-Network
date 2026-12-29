export class QrPaymentApiError extends Error {
  constructor(message, status) {
    super(message);
    this.name = "QrPaymentApiError";
    this.status = status;
  }
}

const toMessage = (body, status) => {
  if (body && typeof body.detail === "string" && body.detail.trim()) return body.detail;
  if (body && typeof body.message === "string" && body.message.trim()) return body.message;
  return `La API bancaria devolvió ${status}`;
};

export function createQrPaymentIdempotencyKey(cryptoApi = globalThis.crypto) {
  if (typeof cryptoApi?.randomUUID === "function") return cryptoApi.randomUUID();
  if (typeof cryptoApi?.getRandomValues !== "function") {
    throw new Error("El navegador no dispone de una fuente aleatoria segura para la clave de idempotencia");
  }
  const bytes = cryptoApi.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

const paymentStates = new Set([
  "CREATED", "VALIDATING", "FUNDS_RESERVED", "READY_FOR_SETTLEMENT", "SETTLED",
  "CREDIT_PENDING", "COMPLETED", "REJECTED", "UNKNOWN_PENDING_RECONCILIATION", "PENDING",
]);

export function classifyQrPaymentError(error) {
  if (error instanceof TypeError) return "UNKNOWN_PENDING_RECONCILIATION";
  if (error instanceof QrPaymentApiError && error.status >= 500) return "UNKNOWN_PENDING_RECONCILIATION";
  return null;
}

export function createQrPaymentApi(apiBaseUrl = "/api", customerToken, fetcher = globalThis.fetch) {
  const base = apiBaseUrl.replace(/\/+$/, "");
  return {
    async pay(input, idempotencyKey) {
      const token = customerToken?.trim();
      if (!token) throw new Error("Se requiere un customer token sintético");
      if (!input?.sourceAccountId || !input.payload?.trim()) throw new Error("Se requieren la cuenta de origen y el payload del QR");
      if (input.amountMinor !== undefined && (!Number.isSafeInteger(input.amountMinor) || input.amountMinor < 1)) {
        throw new Error("El importe debe ser positivo en centavos");
      }
      const key = idempotencyKey?.trim();
      if (!key) throw new Error("Se requiere una clave de idempotencia");
      const body = { source_account_id: input.sourceAccountId, payload: input.payload.trim() };
      if (input.amountMinor !== undefined) body.amount_minor = input.amountMinor;
      const response = await fetcher(`${base}/v1/qr/payments`, {
        method: "POST",
        headers: { Accept: "application/json", "Content-Type": "application/json", Authorization: `Bearer ${token}`, "Idempotency-Key": key },
        cache: "no-store",
        body: JSON.stringify(body),
      });
      let payload;
      try { payload = await response.json(); } catch (error) {
        if (response.ok) throw error;
        payload = null;
      }
      if (!response.ok) throw new QrPaymentApiError(toMessage(payload, response.status), response.status);
      if (!payload || typeof payload !== "object" || typeof payload.state !== "string" || !paymentStates.has(payload.state)) {
        throw new Error("La respuesta QR no incluye un estado de pago válido");
      }
      return payload;
    },
  };
}
