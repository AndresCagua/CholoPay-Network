export const QR_PAYMENT_STATES = ["PENDING", "UNKNOWN_PENDING_RECONCILIATION", "REJECTED", "COMPLETED"];

export class QrPaymentApiError extends Error {
  constructor(message, status, kind = null, code = null) {
    super(message);
    this.name = "QrPaymentApiError";
    this.status = status;
    this.kind = kind;
    this.code = code;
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

function validateResult(payload, status) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload) || !QR_PAYMENT_STATES.includes(payload.state)) {
    throw new QrPaymentApiError("La respuesta del pago QR no tiene un estado válido", status);
  }
  if (typeof payload.transfer_id !== "string" || !payload.transfer_id.trim()) {
    throw new QrPaymentApiError("La respuesta del pago QR no tiene un identificador durable", status);
  }
  if (!Number.isSafeInteger(payload.amount_minor) || payload.amount_minor < 1 || payload.currency !== "USD") {
    throw new QrPaymentApiError("La respuesta del pago QR no tiene un importe y moneda válidos", status);
  }
  if (payload.state === "COMPLETED" && (typeof payload.journal_id !== "string" || !payload.journal_id.trim())) {
    throw new QrPaymentApiError("La respuesta local COMPLETED no tiene journal", status);
  }
  return payload;
}

export function createQrPaymentApi(apiBaseUrl = "/api", customerToken, fetcher = globalThis.fetch) {
  const base = apiBaseUrl.replace(/\/+$/, "");
  return {
    async pay(input, idempotencyKey) {
      const token = customerToken?.trim();
      if (!token) throw new Error("Se requiere un customer token sintético");
      if (!input?.sourceAccountId) throw new Error("Se requiere la cuenta de origen");
      if (!input?.payload?.trim()) throw new Error("Se requiere el payload del QR");
      if (input.amountMinor !== undefined && (!Number.isSafeInteger(input.amountMinor) || input.amountMinor < 1)) throw new Error("El importe debe ser positivo en centavos");
      const key = idempotencyKey?.trim();
      if (!key) throw new Error("Se requiere una clave de idempotencia");
      const body = { source_account_id: input.sourceAccountId, payload: input.payload.trim() };
      if (input.amountMinor !== undefined) body.amount_minor = input.amountMinor;
      let response;
      try {
        response = await fetcher(`${base}/v1/qr/payments`, {
          method: "POST",
          headers: { Accept: "application/json", "Content-Type": "application/json", Authorization: `Bearer ${token}`, "Idempotency-Key": key },
          cache: "no-store",
          body: JSON.stringify(body),
        });
      } catch (error) {
        throw new QrPaymentApiError(error instanceof Error ? error.message : "No se pudo contactar al banco", 0, "UNKNOWN_PENDING_RECONCILIATION");
      }
      let payload;
      try { payload = await response.json(); } catch (error) {
        if (response.ok) throw new QrPaymentApiError("La respuesta del pago QR no es válida", response.status);
        payload = null;
      }
      if (!response.ok) {
        // Problem bodies cannot establish a payment state, even if they contain a `state` field.
        const kind = response.status >= 500 ? "UNKNOWN_PENDING_RECONCILIATION" : null;
        throw new QrPaymentApiError(toMessage(payload, response.status), response.status, kind, typeof payload?.code === "string" ? payload.code : null);
      }
      return validateResult(payload, response.status);
    },
  };
}
