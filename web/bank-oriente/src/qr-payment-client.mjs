export class QrPaymentApiError extends Error {
  constructor(message, status, body = null) { super(message); this.name = "QrPaymentApiError"; this.status = status; this.body = body; }
}

const QR_PAYMENT_STATES = ["COMPLETED", "PENDING", "UNKNOWN_PENDING_RECONCILIATION", "REJECTED"];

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

function problemDetails(body) {
  if (!body || typeof body !== "object" || Array.isArray(body)) return null;
  const safe = {};
  for (const field of ["detail", "message", "code"]) if (typeof body[field] === "string") safe[field] = body[field];
  return Object.keys(safe).length > 0 ? safe : null;
}

function validateQrPaymentResult(payload, status) {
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
  const request = async (path, { method = "GET", body, auth = true, extraHeaders = {}, validate } = {}) => {
    const token = customerToken?.trim();
    if (auth && !token) throw new Error("Se requiere un customer token sintético");
    const headers = { Accept: "application/json", ...(auth ? { Authorization: `Bearer ${token}` } : {}), ...extraHeaders };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const response = await fetcher(`${base}${path}`, { method, headers, cache: "no-store", ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
    let payload;
    try { payload = await response.json(); } catch (error) {
      if (response.ok) throw error;
      payload = null;
    }
    if (!response.ok) throw new QrPaymentApiError(toMessage(payload, response.status), response.status, problemDetails(payload));
    return validate ? validate(payload, response.status) : payload;
  };
  return {
    async verify(payload) {
      if (typeof payload !== "string" || !payload.trim()) throw new Error("Ingresa un payload QR");
      return await request("/v1/qr/verify", { method: "POST", auth: false, body: { payload } });
    },
    async pay(input, idempotencyKey) {
      if (!input?.sourceAccountId || typeof input.payload !== "string" || !input.payload.trim()) throw new Error("Se requieren la cuenta de origen y el payload QR");
      if (input.amountMinor !== undefined && (!Number.isSafeInteger(input.amountMinor) || input.amountMinor < 1)) throw new Error("El importe debe ser positivo en centavos");
      const key = idempotencyKey?.trim();
      if (!key) throw new Error("Se requiere una clave de idempotencia");
      const body = { source_account_id: input.sourceAccountId, payload: input.payload };
      if (input.amountMinor !== undefined) body.amount_minor = input.amountMinor;
      return await request("/v1/qr/payments", { method: "POST", extraHeaders: { "Idempotency-Key": key }, body, validate: validateQrPaymentResult });
    },
  };
}
