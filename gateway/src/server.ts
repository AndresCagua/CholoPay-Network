import { createHmac, randomUUID, timingSafeEqual } from 'node:crypto';
import { createServer as createHttpServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import { createDurableWebhookStore } from './webhook-store.js';

export type Scope = 'payment:read' | 'payment:write' | 'webhook:read' | 'webhook:write';
type PaymentIntentStatus = 'requires_confirmation' | 'succeeded';
type BillPayment = {
  id: string;
  object: 'bill_payment';
  participant_id: string;
  biller: 'utilities' | 'transit';
  invoice_id?: string;
  obligation_id?: string;
  amount: string;
  currency: string;
  status: 'APPLIED' | 'PENDING_BILLER' | 'PENDING_APPLICATION';
  payment_intent_id?: string;
  ledger_boundary: string;
};
type PaymentIntent = {
  id: string;
  object: 'payment_intent';
  amount_minor: number;
  currency: string;
  merchant_order_id: string;
  description?: string;
  status: PaymentIntentStatus;
  ledger_boundary: string;
};
type Refund = {
  id: string;
  object: 'refund';
  payment_intent_id: string;
  amount_minor: number;
  currency: string;
  status: 'succeeded';
  ledger_boundary: string;
};
type IdempotentResponse = { payload: string; status: number; body: Record<string, unknown> };
type WebhookEndpoint = { id: string; url: string; secret: string; replayedSignatures: Set<string> };
type WebhookDeliveryStatus = 'pending' | 'retry_scheduled' | 'delivered' | 'dead_lettered' | 'recovered';
type WebhookDeliveryAudit = { from_status: WebhookDeliveryStatus | null; to_status: WebhookDeliveryStatus; attempt: number; sequence: number; at: number };
type WebhookDelivery = { endpointId: string; eventId: string; attempt: number; event: Record<string, unknown>; status: WebhookDeliveryStatus; audit: WebhookDeliveryAudit[] };
const MAX_DELIVERY_AUDIT_ENTRIES = 20;
const MAX_WEBHOOK_ATTEMPTS = 3;
const MAX_DLQ_ENTRIES = 100;
const MAX_WEBHOOK_DELIVERIES = 1000;
const WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS = 300;

const syntheticApiKeys = new Map<string, ReadonlySet<Scope>>([
  ['sk_sandbox_merchant_rw', new Set<Scope>(['payment:read', 'payment:write', 'webhook:read', 'webhook:write'])],
  ['sk_sandbox_merchant_ro', new Set<Scope>(['payment:read', 'webhook:read'])],
]);

const placeholderRoutes: Array<{ method: string; pattern: RegExp; scope: Scope; route: string; authRequired?: boolean }> = [
  { method: 'GET', pattern: /^\/v1\/participants\/[^/]+\/obligations$/, scope: 'payment:read', route: 'GET /v1/participants/{participantId}/obligations' },
  { method: 'POST', pattern: /^\/v1\/bill-payments$/, scope: 'payment:write', route: 'POST /v1/bill-payments' },
  { method: 'GET', pattern: /^\/v1\/bill-payments\/[^/]+$/, scope: 'payment:read', route: 'GET /v1/bill-payments/{id}' },
  { method: 'POST', pattern: /^\/v1\/bill-payments\/[^/]+\/apply$/, scope: 'payment:write', route: 'POST /v1/bill-payments/{id}/apply' },
  { method: 'POST', pattern: /^\/v1\/payment-intents$/, scope: 'payment:write', route: 'POST /v1/payment-intents' },
  { method: 'GET', pattern: /^\/v1\/payment-intents\/[^/]+$/, scope: 'payment:read', route: 'GET /v1/payment-intents/{id}' },
  { method: 'POST', pattern: /^\/v1\/payment-intents\/[^/]+\/confirm$/, scope: 'payment:write', route: 'POST /v1/payment-intents/{id}/confirm' },
  { method: 'POST', pattern: /^\/v1\/refunds$/, scope: 'payment:write', route: 'POST /v1/refunds' },
  { method: 'POST', pattern: /^\/v1\/webhook-endpoints$/, scope: 'webhook:write', route: 'POST /v1/webhook-endpoints' },
  { method: 'POST', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/events$/, scope: 'webhook:write', route: 'POST /v1/webhook-endpoints/{id}/events', authRequired: false },
  { method: 'GET', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/deliveries$/, scope: 'webhook:read', route: 'GET /v1/webhook-endpoints/{id}/deliveries' },
  { method: 'GET', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/deliveries\/dlq-summary$/, scope: 'webhook:read', route: 'GET /v1/webhook-endpoints/{id}/deliveries/dlq-summary' },
  { method: 'GET', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/deliveries\/metrics$/, scope: 'webhook:read', route: 'GET /v1/webhook-endpoints/{id}/deliveries/metrics' },
  { method: 'GET', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/deliveries\/[^/]+$/, scope: 'webhook:read', route: 'GET /v1/webhook-endpoints/{id}/deliveries/{eventId}' },
  { method: 'POST', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/deliveries\/[^/]+\/retry$/, scope: 'webhook:write', route: 'POST /v1/webhook-endpoints/{id}/deliveries/{eventId}/retry' },
  { method: 'POST', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/deliveries\/[^/]+\/recover$/, scope: 'webhook:write', route: 'POST /v1/webhook-endpoints/{id}/deliveries/{eventId}/recover' },
  { method: 'POST', pattern: /^\/v1\/webhook-endpoints\/[^/]+\/deliveries$/, scope: 'webhook:write', route: 'POST /v1/webhook-endpoints/{id}/deliveries' },
];

function decodePathSegment(value: string): string | undefined {
  try { return decodeURIComponent(value); } catch { return undefined; }
}

function sendJson(response: ServerResponse, status: number, body: Record<string, unknown>): void {
  response.writeHead(status, { 'content-type': 'application/json; charset=utf-8' });
  response.end(JSON.stringify(body));
}

function errorBody(error: string, message: string): Record<string, unknown> {
  return { error, message };
}

function apiKeyFrom(request: IncomingMessage): string | undefined {
  const value = request.headers['x-api-key'];
  return Array.isArray(value) ? value[0] : value;
}

function idempotencyKeyFrom(request: IncomingMessage): string | undefined {
  const value = request.headers['idempotency-key'];
  return Array.isArray(value) ? value[0] : value;
}

function authorize(request: IncomingMessage, requiredScope: Scope): 'missing' | 'forbidden' | 'ok' {
  const key = apiKeyFrom(request);
  if (!key || !syntheticApiKeys.has(key)) return 'missing';
  return syntheticApiKeys.get(key)?.has(requiredScope) ? 'ok' : 'forbidden';
}

function canonicalize(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(canonicalize).join(',')}]`;
  if (value !== null && typeof value === 'object') {
    return `{${Object.entries(value as Record<string, unknown>).sort(([a], [b]) => a.localeCompare(b)).map(([key, item]) => `${JSON.stringify(key)}:${canonicalize(item)}`).join(',')}}`;
  }
  return JSON.stringify(value);
}

function readRawBody(request: IncomingMessage): Promise<string> {
  return new Promise((resolve, reject) => {
    let content = '';
    request.setEncoding('utf8');
    request.on('data', (chunk: string) => { content += chunk; });
    request.on('end', () => resolve(content));
    request.on('error', reject);
  });
}

async function readJsonBody(request: IncomingMessage): Promise<unknown> {
  const content = await readRawBody(request);
  if (!content.trim()) return {};
  try { return JSON.parse(content); } catch { throw new Error('invalid_json'); }
}

function webhookSignatureFrom(request: IncomingMessage): string | undefined {
  const value = request.headers['webhook-signature'];
  return Array.isArray(value) ? value[0] : value;
}

function verifyWebhookSignature(header: string | undefined, secret: string, rawBody: string): { timestamp: number; signature: string } | undefined {
  const match = header?.match(/^t=(\d+),v1=([a-f0-9]{64})$/);
  if (!match) return undefined;
  const timestamp = Number(match[1]);
  const signature = match[2];
  if (!signature || !Number.isSafeInteger(timestamp) || Math.abs(Math.floor(Date.now() / 1000) - timestamp) > WEBHOOK_TIMESTAMP_TOLERANCE_SECONDS) return undefined;
  const expected = createHmac('sha256', secret).update(`${timestamp}.${rawBody}`).digest('hex');
  const supplied = Buffer.from(signature, 'hex');
  const expectedBytes = Buffer.from(expected, 'hex');
  if (supplied.length !== expectedBytes.length || !timingSafeEqual(supplied, expectedBytes)) return undefined;
  return { timestamp, signature };
}

export type GatewayOptions = {
  billerBaseUrl?: string;
  utilitiesBaseUrl?: string;
  transitBaseUrl?: string;
  billerEventSecret?: string;
  rateLimitMaxRequests?: number;
  rateLimitWindowSeconds?: number;
  clock?: () => number;
};

function positiveInteger(value: number | undefined, fallback: number): number {
  return Number.isSafeInteger(value) && (value as number) > 0 ? value as number : fallback;
}

function environmentPositiveInteger(name: string, fallback: number): number {
  const value = Number.parseInt(process.env[name] ?? '', 10);
  return Number.isSafeInteger(value) && value > 0 ? value : fallback;
}

export function createServer(options: GatewayOptions = {}): Server {
  const intents = new Map<string, PaymentIntent>();
  const refunds = new Map<string, Refund>();
  const refundByIntent = new Map<string, Refund>();
  const billPayments = new Map<string, BillPayment>();
  const billPaymentRequests = new Map<string, { payload: string; payment: BillPayment; request: Record<string, unknown> }>();
  const idempotency = new Map<string, IdempotentResponse>();
  let nextIntentId = 1;
  let nextRefundId = 1;
  let nextBillPaymentId = 1;
  const utilitiesBaseUrl = options.utilitiesBaseUrl ?? options.billerBaseUrl ?? process.env.UTILITIES_URL ?? process.env.BILLER_URL ?? 'http://utilities:8080';
  const transitBaseUrl = options.transitBaseUrl ?? process.env.TRANSIT_URL ?? 'http://transit:8082';
  const billerEventSecret = options.billerEventSecret ?? process.env.INTERNAL_EVENT_SECRET ?? 'local-test-only';
  const webhookEndpoints = new Map<string, WebhookEndpoint>();
  const webhookDeliveries = new Map<string, WebhookDelivery>();
  const deadLetterQueue: WebhookDelivery[] = [];
  const webhookOperationIdempotency = new Map<string, IdempotentResponse>();
  const durableWebhookStore = createDurableWebhookStore();
  const ledgerBoundary = 'Esta pasarela nunca escribe saldos ni diarios.';
  const rateLimitMaxRequests = positiveInteger(options.rateLimitMaxRequests, environmentPositiveInteger('RATE_LIMIT_MAX_REQUESTS', 2));
  const rateLimitWindowSeconds = positiveInteger(options.rateLimitWindowSeconds, environmentPositiveInteger('RATE_LIMIT_WINDOW_SECONDS', 60));
  const clock = options.clock ?? (() => Date.now());
  const rateLimitBuckets = new Map<string, number[]>();
  const transition = (delivery: WebhookDelivery, next: WebhookDeliveryStatus): void => {
    if (delivery.status === next && delivery.attempt === (delivery.audit.at(-1)?.attempt ?? -1)) return;
    delivery.audit.push({ from_status: delivery.status, to_status: next, attempt: delivery.attempt, sequence: (delivery.audit.at(-1)?.sequence ?? 0) + 1, at: clock() });
    if (delivery.audit.length > MAX_DELIVERY_AUDIT_ENTRIES) delivery.audit.splice(0, delivery.audit.length - MAX_DELIVERY_AUDIT_ENTRIES);
    delivery.status = next;
  };
  const deliveryView = (delivery: WebhookDelivery): Record<string, unknown> => ({
    object: 'webhook_delivery', endpoint_id: delivery.endpointId, event_id: delivery.eventId,
    status: delivery.status, attempt: delivery.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS,
    event: delivery.event, audit: delivery.audit.map((entry) => ({ ...entry })), ledger_boundary: ledgerBoundary,
  });
  const allowMutationRequest = (apiKey: string): { allowed: true } | { allowed: false; retryAfter: number } => {
    const now = clock();
    const windowMilliseconds = rateLimitWindowSeconds * 1000;
    const recent = (rateLimitBuckets.get(apiKey) ?? []).filter((timestamp) => now - timestamp < windowMilliseconds);
    if (recent.length >= rateLimitMaxRequests) {
      const retryAfter = Math.max(1, Math.ceil(((recent[0] ?? now) + windowMilliseconds - now) / 1000));
      rateLimitBuckets.set(apiKey, recent);
      return { allowed: false, retryAfter };
    }
    recent.push(now);
    rateLimitBuckets.set(apiKey, recent);
    return { allowed: true };
  };

  return createHttpServer(async (request, response) => {
    const method = request.method ?? 'GET';
    const pathname = new URL(request.url ?? '/', 'http://gateway.local').pathname;

    if (method === 'GET' && pathname === '/health/live') {
      sendJson(response, 200, { status: 'ok', service: 'cholopay-gateway' });
      return;
    }
    if (method === 'GET' && pathname === '/health/ready') {
      sendJson(response, 200, { status: 'ok', service: 'cholopay-gateway' });
      return;
    }

    const route = placeholderRoutes.find((candidate) => candidate.method === method && candidate.pattern.test(pathname));
    if (!route) {
      sendJson(response, 404, errorBody('not_found', 'Ruta no encontrada'));
      return;
    }

    if (route.authRequired !== false) {
      const authorization = authorize(request, route.scope);
      if (authorization === 'missing') {
        sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
        return;
      }
      if (authorization === 'forbidden') {
        sendJson(response, 403, errorBody('forbidden', `La clave API no tiene el alcance ${route.scope}`));
        return;
      }
    }

    const segments = pathname.split('/');
    const endpointId = segments[3] ?? '';
    if (route.route === 'GET /v1/participants/{participantId}/obligations') {
      const participantId = decodeURIComponent(segments[3] ?? '');
      try {
        const [utilitiesResponse, transitResponse] = await Promise.all([
          fetch(`${utilitiesBaseUrl}/v1/invoices`, { signal: AbortSignal.timeout(1000) }),
          fetch(`${transitBaseUrl}/v1/obligations`, { signal: AbortSignal.timeout(1000) }),
        ]);
        if (!utilitiesResponse.ok || !transitResponse.ok) return sendJson(response, 502, errorBody('biller_unavailable', 'No se pudieron consultar las obligaciones sintéticas'));
        const utilities = await utilitiesResponse.json() as { invoices?: Array<Record<string, unknown>> };
        const transit = await transitResponse.json() as { items?: Array<Record<string, unknown>> };
        const obligations = [
          ...(utilities.invoices ?? []).map((item) => ({ id: item.id, participantId, kind: item.service, service: item.service, invoiceId: item.id, biller: 'utilities', description: `Factura sintética de ${item.service}`, amountMinor: Math.round(Number(item.amount) * 100), currency: item.currency, status: String(item.status ?? '').toUpperCase() })),
          ...(transit.items ?? []).map((item) => ({ id: item.id, participantId, kind: item.type, service: item.type, biller: 'transit', description: `Obligación sintética ${item.type}`, amountMinor: item.amount_minor, currency: item.currency, status: String(item.status ?? '').toUpperCase() })),
        ];
        sendJson(response, 200, { participantId, obligations });
      } catch { sendJson(response, 502, errorBody('biller_unavailable', 'No se pudieron consultar las obligaciones sintéticas')); }
      return;
    }
    const endpoint = webhookEndpoints.get(endpointId) ?? await durableWebhookStore.findEndpoint(endpointId);
    if (route.route === 'GET /v1/bill-payments/{id}') {
      const payment = billPayments.get(segments[3] ?? '');
      if (!payment) return sendJson(response, 404, errorBody('not_found', 'Pago de factura no encontrado'));
      sendJson(response, 200, payment);
      return;
    }

    if (route.route === 'POST /v1/bill-payments' || route.route === 'POST /v1/bill-payments/{id}/apply') {
      const isApply = route.route.endsWith('/apply');
      const key = idempotencyKeyFrom(request);
      if (!key) return sendJson(response, 400, errorBody('invalid_request', 'Se requiere la cabecera Idempotency-Key'));
      let body: unknown;
      try { body = await readJsonBody(request); } catch { return sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser JSON válido')); }
      let payment: BillPayment;
      let input: Record<string, unknown>;
      if (isApply) {
        const existing = billPayments.get(segments[3] ?? '');
        const saved = existing && [...billPaymentRequests.values()].find((entry) => entry.payment.id === existing.id);
        if (!existing || !saved) return sendJson(response, 404, errorBody('not_found', 'Pago de factura no encontrado'));
        payment = existing;
        input = saved.request;
        const apiKey = apiKeyFrom(request);
        if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
        const limit = allowMutationRequest(apiKey);
        if (!limit.allowed) {
          response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
          response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
          return;
        }
      } else {
        if (!body || typeof body !== 'object' || Array.isArray(body)) return sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser un objeto'));
        input = body as Record<string, unknown>;
        const biller = input.biller === 'transit' ? 'transit' : 'utilities';
        const validUtilities = biller === 'utilities'
          && typeof input.invoice_id === 'string'
          && ['electricity', 'water', 'internet', 'mobile'].includes(String(input.service))
          && input.currency === 'USD';
        const validTransit = biller === 'transit'
          && typeof input.obligation_id === 'string'
          && input.currency === 'SYN';
        if (typeof input.participant_id !== 'string' || (!validUtilities && !validTransit) || typeof input.amount !== 'string') {
          return sendJson(response, 422, errorBody('invalid_request', 'La obligación sintética no es compatible con el facturador seleccionado'));
        }
        const payload = canonicalize(input);
        const previous = billPaymentRequests.get(key);
        if (previous) {
          if (previous.payload !== payload) return sendJson(response, 409, errorBody('idempotency_key_conflict', 'Idempotency-Key ya se usó con una carga diferente'));
          return sendJson(response, previous.payment.status === 'APPLIED' ? 201 : 202, previous.payment);
        }
        const apiKey = apiKeyFrom(request);
        if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
        const limit = allowMutationRequest(apiKey);
        if (!limit.allowed) {
          response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
          response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
          return;
        }
        payment = { id: `bp_sandbox_${String(nextBillPaymentId++).padStart(8, '0')}`, object: 'bill_payment', participant_id: input.participant_id as string, biller, invoice_id: validUtilities ? input.invoice_id as string : undefined, obligation_id: validTransit ? input.obligation_id as string : undefined, amount: input.amount as string, currency: input.currency as string, status: 'PENDING_BILLER', ledger_boundary: ledgerBoundary };
        billPayments.set(payment.id, payment);
        billPaymentRequests.set(key, { payload, payment, request: input });
      }
      const billerKey = `bill-payment:${key}`;
      const billerBaseUrl = payment.biller === 'transit' ? transitBaseUrl : utilitiesBaseUrl;
      try {
        const intentPath = payment.biller === 'transit'
          ? `/v1/obligations/${encodeURIComponent(payment.obligation_id ?? '')}/payment-intents`
          : '/api/v1/payment-intents';
        const intentResponse = await fetch(`${billerBaseUrl}${intentPath}`, { method: 'POST', headers: { 'content-type': 'application/json', 'idempotency-key': billerKey }, body: JSON.stringify(payment.biller === 'transit' ? { amount_minor: Math.round(Number(payment.amount) * 100), currency: payment.currency } : { invoice_id: payment.invoice_id, amount: payment.amount, currency: payment.currency }), signal: AbortSignal.timeout(1000) });
        if (!intentResponse.ok) { payment.status = 'PENDING_BILLER'; return sendJson(response, 202, payment); }
        const intent = await intentResponse.json() as { id?: string };
        if (!intent.id) { payment.status = 'PENDING_APPLICATION'; return sendJson(response, 202, payment); }
        const event = payment.biller === 'transit'
          ? { event_type: 'payment.settled', obligation_id: payment.obligation_id, payment_intent_id: intent.id }
          : { event_type: 'payment.settled', invoice_id: payment.invoice_id, payment_intent_id: intent.id };
        const timestamp = String(Math.floor(Date.now() / 1000));
        const canonical = canonicalize(event);
        const signature = createHmac('sha256', billerEventSecret).update(`${timestamp}.${canonical}`).digest('hex');
        const eventPath = payment.biller === 'transit' ? '/v1/internal/payment-events' : '/api/v1/internal/payment-events';
        const eventResponse = await fetch(`${billerBaseUrl}${eventPath}`, { method: 'POST', headers: { 'content-type': 'application/json', 'x-cholopay-event-id': payment.id, 'x-cholopay-timestamp': timestamp, 'x-cholopay-signature': signature }, body: JSON.stringify(event), signal: AbortSignal.timeout(1000) });
        payment.payment_intent_id = intent.id;
        payment.status = eventResponse.ok ? 'APPLIED' : 'PENDING_APPLICATION';
      } catch { payment.status = 'PENDING_BILLER'; }
      sendJson(response, payment.status === 'APPLIED' ? 201 : 202, payment);
      return;
    }

    if (route.route === 'GET /v1/payment-intents/{id}') {
      const intent = intents.get(segments[3] ?? '');
      if (!intent) {
        sendJson(response, 404, errorBody('not_found', 'Intención de pago no encontrada'));
        return;
      }
      sendJson(response, 200, intent);
      return;
    }

    if (route.route === 'POST /v1/webhook-endpoints') {
      let body: unknown;
      try { body = await readJsonBody(request); } catch {
        sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser JSON válido'));
        return;
      }
      const input = body as Record<string, unknown>;
      if (!body || typeof body !== 'object' || Array.isArray(body) || typeof input.url !== 'string' || !/^https?:\/\/[^\s]+$/.test(input.url)) {
        sendJson(response, 400, errorBody('invalid_request', 'url debe ser un endpoint HTTP(S) sintético válido'));
        return;
      }
      const apiKey = apiKeyFrom(request);
      if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
      const limit = allowMutationRequest(apiKey);
      if (!limit.allowed) {
        response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
        response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
        return;
      }
      const id = `we_sandbox_${randomUUID()}`;
      const secret = `whsec_sandbox_${randomUUID().replaceAll('-', '')}`;
      webhookEndpoints.set(id, { id, url: input.url, secret, replayedSignatures: new Set() });
      if (durableWebhookStore.enabled) await durableWebhookStore.register(id, input.url, secret);
      sendJson(response, 201, { id, object: 'webhook_endpoint', url: input.url, status: 'enabled', secret, ledger_boundary: ledgerBoundary });
      return;
    }

    if (route.route === 'POST /v1/webhook-endpoints/{id}/events') {
      if (!endpoint) {
        sendJson(response, 404, errorBody('not_found', 'Endpoint de webhook no encontrado'));
        return;
      }
      const rawBody = await readRawBody(request);
      const verified = verifyWebhookSignature(webhookSignatureFrom(request), endpoint.secret, rawBody);
      if (!verified) {
        sendJson(response, 401, errorBody('invalid_signature', 'La firma del webhook no es válida o ha caducado'));
        return;
      }
      const replayKey = `${verified.timestamp}:${verified.signature}`;
      if (endpoint.replayedSignatures.has(replayKey)) {
        sendJson(response, 409, errorBody('replay_detected', 'La firma del webhook ya fue aceptada'));
        return;
      }
      let body: unknown;
      try { body = rawBody.trim() ? JSON.parse(rawBody) : {}; } catch {
        sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser JSON válido'));
        return;
      }
      const eventId = body && typeof body === 'object' && !Array.isArray(body) && typeof (body as Record<string, unknown>).id === 'string' ? (body as Record<string, unknown>).id as string : undefined;
      if (!eventId) {
        sendJson(response, 400, errorBody('invalid_request', 'Se requiere el identificador del evento del webhook'));
        return;
      }
      if (durableWebhookStore.enabled) {
        try {
          if (!(await durableWebhookStore.rememberReplay(endpoint.id, replayKey))) {
            sendJson(response, 409, errorBody('replay_detected', 'La firma del webhook ya fue aceptada'));
            return;
          }
        } catch (error) {
          console.error('fallo al persistir replay de webhook', error instanceof Error ? error.message : error);
          sendJson(response, 503, errorBody('database_unavailable', 'No se pudo confirmar la firma del webhook'));
          return;
        }
      }
      endpoint.replayedSignatures.add(replayKey);
      sendJson(response, 202, { accepted: true, event_id: eventId, attempt: 1 });
      return;
    }

    if (route.route === 'GET /v1/webhook-endpoints/{id}/deliveries') {
      if (!endpoint) return sendJson(response, 404, errorBody('not_found', 'Endpoint de webhook no encontrado'));
      if (durableWebhookStore.enabled) {
        const query = new URL(request.url ?? '/', 'http://gateway.local').searchParams;
        const limit = Number(query.get('limit') ?? '20'); const cursorText = query.get('cursor'); const cursor = cursorText === null ? 0 : Number(cursorText);
        const status = query.get('status') ?? undefined; const eventIdFilter = query.get('event_id') ?? undefined; const eventTypeFilter = query.get('event_type') ?? undefined;
        const validStatuses: WebhookDeliveryStatus[] = ['pending','retry_scheduled','delivered','dead_lettered','recovered'];
        if (!Number.isSafeInteger(limit) || limit < 1 || limit > 100 || (status && !validStatuses.includes(status as WebhookDeliveryStatus)) || !Number.isSafeInteger(cursor) || cursor < 0 || (cursorText !== null && !/^[0-9]+$/.test(cursorText))) return sendJson(response, 400, errorBody('invalid_request', 'Los filtros y la paginación no son válidos'));
        const page = await durableWebhookStore.list(endpoint.id, { status, eventId: eventIdFilter, eventType: eventTypeFilter, limit, cursor });
        sendJson(response, 200, { object: 'list', ...page, endpoint_id: endpoint.id, ledger_boundary: ledgerBoundary }); return;
      }
      const query = new URL(request.url ?? '/', 'http://gateway.local').searchParams;
      const status = query.get('status');
      const eventIdFilter = query.get('event_id');
      const eventTypeFilter = query.get('event_type');
      const limitText = query.get('limit') ?? '20';
      const cursorText = query.get('cursor');
      const limit = Number(limitText);
      const cursor = cursorText === null ? 0 : Number(cursorText);
      const validCursor = cursorText === null || /^[0-9]+$/.test(cursorText);
      const validStatuses: WebhookDeliveryStatus[] = ['pending', 'retry_scheduled', 'delivered', 'dead_lettered', 'recovered'];
      if (!Number.isSafeInteger(limit) || limit < 1 || limit > 100 || (status !== null && !validStatuses.includes(status as WebhookDeliveryStatus)) || (eventIdFilter !== null && !eventIdFilter) || (eventTypeFilter !== null && !eventTypeFilter) || !validCursor || !Number.isSafeInteger(cursor) || cursor < 0) {
        return sendJson(response, 400, errorBody('invalid_request', 'Los filtros y la paginación no son válidos'));
      }
      const filtered = [...webhookDeliveries.values()].filter((delivery) => delivery.endpointId === endpoint.id)
        .filter((delivery) => status === null || delivery.status === status)
        .filter((delivery) => eventIdFilter === null || delivery.eventId === eventIdFilter)
        .filter((delivery) => eventTypeFilter === null || delivery.event.type === eventTypeFilter);
      if (cursor > filtered.length) return sendJson(response, 400, errorBody('invalid_request', 'El cursor está fuera de rango'));
      const page = filtered.slice(cursor, cursor + limit);
      const next = cursor + page.length < filtered.length ? String(cursor + page.length) : null;
      sendJson(response, 200, { object: 'list', data: page.map(deliveryView), has_more: next !== null, next_cursor: next, endpoint_id: endpoint.id, ledger_boundary: ledgerBoundary });
      return;
    }

    if (route.route === 'GET /v1/webhook-endpoints/{id}/deliveries/dlq-summary') {
      if (!endpoint) return sendJson(response, 404, errorBody('not_found', 'Endpoint de webhook no encontrado'));
      if (durableWebhookStore.enabled) { sendJson(response, 200, await durableWebhookStore.dlq(endpoint.id)); return; }
      const entries = deadLetterQueue.filter((delivery) => delivery.endpointId === endpoint.id);
      sendJson(response, 200, { object: 'webhook_dlq_summary', endpoint_id: endpoint.id, size: entries.length, max_size: MAX_DLQ_ENTRIES, event_ids: entries.map((entry) => entry.eventId), ledger_boundary: ledgerBoundary });
      return;
    }

    if (route.route === 'GET /v1/webhook-endpoints/{id}/deliveries/metrics') {
      if (!endpoint) return sendJson(response, 404, errorBody('not_found', 'Endpoint de webhook no encontrado'));
      if (durableWebhookStore.enabled) { sendJson(response, 200, await durableWebhookStore.metrics(endpoint.id)); return; }
      const entries = [...webhookDeliveries.values()].filter((delivery) => delivery.endpointId === endpoint.id);
      const byStatus = Object.fromEntries((['pending', 'retry_scheduled', 'delivered', 'dead_lettered', 'recovered'] as WebhookDeliveryStatus[]).map((state) => [state, entries.filter((entry) => entry.status === state).length]));
      sendJson(response, 200, { object: 'webhook_delivery_metrics', endpoint_id: endpoint.id, total: entries.length, by_status: byStatus, dlq_size: deadLetterQueue.filter((entry) => entry.endpointId === endpoint.id).length, synthetic: true, ledger_boundary: ledgerBoundary });
      return;
    }

    if (route.route === 'GET /v1/webhook-endpoints/{id}/deliveries/{eventId}') {
      if (!endpoint) return sendJson(response, 404, errorBody('not_found', 'Endpoint de webhook no encontrado'));
      if (durableWebhookStore.enabled) { const durable = await durableWebhookStore.getDelivery(endpoint.id, decodePathSegment(segments[5] ?? '') ?? ''); if (!durable) return sendJson(response, 404, errorBody('not_found', 'Entrega de webhook no encontrada')); sendJson(response, 200, durable); return; }
      const eventId = decodePathSegment(segments[5] ?? '');
      if (!eventId) return sendJson(response, 400, errorBody('invalid_request', 'El identificador de evento no está codificado correctamente'));
      const delivery = webhookDeliveries.get(`${endpoint.id}:${eventId}`);
      if (!delivery) return sendJson(response, 404, errorBody('not_found', 'Entrega de webhook no encontrada'));
      sendJson(response, 200, deliveryView(delivery));
      return;
    }

    if (route.route === 'POST /v1/webhook-endpoints/{id}/deliveries/{eventId}/retry' || route.route === 'POST /v1/webhook-endpoints/{id}/deliveries/{eventId}/recover') {
      if (!endpoint) return sendJson(response, 404, errorBody('not_found', 'Endpoint de webhook no encontrado'));
      const eventId = decodePathSegment(segments[5] ?? '');
      if (!eventId) return sendJson(response, 400, errorBody('invalid_request', 'El identificador de evento no está codificado correctamente'));
      const deliveryKey = `${endpoint.id}:${eventId}`;
      if (durableWebhookStore.enabled) {
        const idempotencyKey = idempotencyKeyFrom(request);
        if (!idempotencyKey) return sendJson(response, 400, errorBody('invalid_request', 'Se requiere la cabecera Idempotency-Key'));
        const apiKey = apiKeyFrom(request); if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
        const limit = allowMutationRequest(apiKey); if (!limit.allowed) { response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) }); response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después'))); return; }
        const result = await durableWebhookStore.operation(endpoint.id, eventId, route.route.endsWith('/retry') ? 'retry' : 'recover', idempotencyKey); sendJson(response, result.status, result.body); return;
      }
      const delivery = webhookDeliveries.get(deliveryKey);
      if (!delivery) return sendJson(response, 404, errorBody('not_found', 'Entrega de webhook no encontrada'));
      const operation = route.route.endsWith('/retry') ? 'retry' : 'recover';
      const idempotencyKey = idempotencyKeyFrom(request);
      if (!idempotencyKey) return sendJson(response, 400, errorBody('invalid_request', 'Se requiere la cabecera Idempotency-Key'));
      const operationId = `webhook:${operation}:${deliveryKey}:${idempotencyKey}`;
      const payload = canonicalize({ event_id: eventId, operation });
      const previous = webhookOperationIdempotency.get(operationId);
      if (previous) {
        if (previous.payload !== payload) return sendJson(response, 409, errorBody('idempotency_key_conflict', 'Idempotency-Key ya se usó con una carga diferente'));
        return sendJson(response, previous.status, previous.body);
      }
      if (operation === 'retry' && delivery.status !== 'pending' && delivery.status !== 'retry_scheduled') {
        return sendJson(response, 409, errorBody('invalid_state', 'Solo se pueden reintentar entregas pendientes'));
      }
      if (operation === 'recover' && delivery.status !== 'dead_lettered') {
        return sendJson(response, 409, errorBody('invalid_state', 'Solo se pueden recuperar entregas en mensajes muertos'));
      }
      const apiKey = apiKeyFrom(request);
      if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
      const limit = allowMutationRequest(apiKey);
      if (!limit.allowed) {
        response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
        response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
        return;
      }
      let resultBody: Record<string, unknown>;
      if (operation === 'recover') {
        const queued = deadLetterQueue.findIndex((entry) => entry === delivery);
        if (queued < 0) return sendJson(response, 409, errorBody('invalid_state', 'La entrega no está presente en la cola de mensajes muertos'));
        deadLetterQueue.splice(queued, 1);
        transition(delivery, 'recovered');
        resultBody = { status: 'recovered', attempt: delivery.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS, dlq_size: deadLetterQueue.length };
      } else {
        if (delivery.attempt >= MAX_WEBHOOK_ATTEMPTS) {
          if (deadLetterQueue.length >= MAX_DLQ_ENTRIES) return sendJson(response, 503, errorBody('dlq_full', 'La cola de mensajes muertos del webhook está llena'));
          transition(delivery, 'dead_lettered');
          if (!deadLetterQueue.includes(delivery)) deadLetterQueue.push(delivery);
          resultBody = { status: 'dead_lettered', attempt: delivery.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS, dlq_size: deadLetterQueue.length };
        } else {
          delivery.attempt += 1;
          transition(delivery, 'retry_scheduled');
          resultBody = { status: 'retry_scheduled', attempt: delivery.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS };
        }
      }
      const result = { status: 202, body: resultBody, payload };
      webhookOperationIdempotency.set(operationId, result);
      sendJson(response, result.status, result.body);
      return;
    }

    if (route.route === 'POST /v1/webhook-endpoints/{id}/deliveries') {
      if (!endpoint) {
        sendJson(response, 404, errorBody('not_found', 'Endpoint de webhook no encontrado'));
        return;
      }
      let body: unknown;
      try { body = await readJsonBody(request); } catch {
        sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser JSON válido'));
        return;
      }
      const input = body as Record<string, unknown>;
      const event = input.event as Record<string, unknown> | undefined;
      const eventId = event && typeof event.id === 'string' ? event.id : undefined;
      if (!event || Array.isArray(event) || !eventId || (input.outcome !== 'success' && input.outcome !== 'fail')) {
        sendJson(response, 400, errorBody('invalid_request', 'Se requieren event.id y outcome (success|fail)'));
        return;
      }
      if (durableWebhookStore.enabled) {
        const apiKey = apiKeyFrom(request);
        if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
        const limit = allowMutationRequest(apiKey);
        if (!limit.allowed) { response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) }); response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después'))); return; }
        const durable = await durableWebhookStore.createDelivery(endpoint.id, eventId, event, input.outcome as 'success' | 'fail');
        if (durable.status === 'capacity_reached') { sendJson(response, 503, errorBody('delivery_capacity_reached', 'Se alcanzó el límite local de entregas webhook en memoria para este endpoint')); return; }
        sendJson(response, 202, durable.status === 'pending' ? { status: 'pending', attempt: durable.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS } : { status: durable.status, attempt: durable.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS, ...(durable.status === 'dead_lettered' ? { dlq_size: durable.dlqSize } : {}) });
        return;
      }
      const deliveryKey = `${endpoint.id}:${eventId}`;
      const endpointDeliveryCount = [...webhookDeliveries.values()].filter((entry) => entry.endpointId === endpoint.id).length;
      if (!webhookDeliveries.has(deliveryKey) && endpointDeliveryCount >= MAX_WEBHOOK_DELIVERIES) {
        sendJson(response, 503, errorBody('delivery_capacity_reached', 'Se alcanzó el límite local de entregas webhook en memoria para este endpoint'));
        return;
      }
      const delivery = webhookDeliveries.get(deliveryKey) ?? { endpointId: endpoint.id, eventId, attempt: 0, event, status: 'pending' as WebhookDeliveryStatus, audit: [] as WebhookDeliveryAudit[] };
      if (delivery.status === 'dead_lettered') {
        sendJson(response, 202, { status: 'dead_lettered', attempt: delivery.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS, dlq_size: deadLetterQueue.length });
        return;
      }
      const apiKey = apiKeyFrom(request);
      if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
      const limit = allowMutationRequest(apiKey);
      if (!limit.allowed) {
        response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
        response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
        return;
      }
      if (delivery.status === 'recovered') {
        sendJson(response, 409, errorBody('invalid_state', 'La entrega fue recuperada como evidencia y no puede continuar sin una nueva entrega'));
        return;
      }
      delivery.attempt += 1;
      webhookDeliveries.set(deliveryKey, delivery);
      if (input.outcome === 'success') {
        transition(delivery, 'delivered');
        sendJson(response, 202, { status: 'delivered', attempt: delivery.attempt });
        return;
      }
      if (delivery.attempt < MAX_WEBHOOK_ATTEMPTS) {
        transition(delivery, 'retry_scheduled');
        sendJson(response, 202, { status: 'retry_scheduled', attempt: delivery.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS });
        return;
      }
      if (deadLetterQueue.length >= MAX_DLQ_ENTRIES) {
        sendJson(response, 503, errorBody('dlq_full', 'La cola de mensajes muertos del webhook está llena'));
        return;
      }
      transition(delivery, 'dead_lettered');
      deadLetterQueue.push(delivery);
      sendJson(response, 202, { status: 'dead_lettered', attempt: delivery.attempt, max_attempts: MAX_WEBHOOK_ATTEMPTS, dlq_size: deadLetterQueue.length });
      return;
    }

    if (route.route === 'POST /v1/refunds') {
      const key = idempotencyKeyFrom(request);
      if (!key) return sendJson(response, 400, errorBody('invalid_request', 'Se requiere la cabecera Idempotency-Key'));
      let body: unknown;
      try { body = await readJsonBody(request); } catch {
        return sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser JSON válido'));
      }
      const payload = canonicalize(body);
      const idempotencyId = `refund:${key}`;
      const previous = idempotency.get(idempotencyId);
      if (previous) {
        if (previous.payload !== payload) return sendJson(response, 409, errorBody('idempotency_key_conflict', 'Idempotency-Key ya se usó con una carga diferente'));
        return sendJson(response, previous.status, previous.body);
      }
      const input = body as Record<string, unknown>;
      if (!body || typeof body !== 'object' || Array.isArray(body) || typeof input.payment_intent_id !== 'string' || !Number.isSafeInteger(input.amount_minor) || (input.amount_minor as number) <= 0 || typeof input.currency !== 'string') {
        return sendJson(response, 400, errorBody('invalid_request', 'Se requieren payment_intent_id, amount_minor y currency'));
      }
      const intent = intents.get(input.payment_intent_id);
      if (!intent) return sendJson(response, 404, errorBody('not_found', 'Intención de pago no encontrada'));
      if (intent.status !== 'succeeded') return sendJson(response, 409, errorBody('invalid_state', 'Solo se pueden reembolsar intenciones de pago con estado succeeded'));
      if (input.currency !== intent.currency || input.amount_minor !== intent.amount_minor) {
        return sendJson(response, 422, errorBody('invalid_request', 'Solo se admite un reembolso completo en la moneda de la intención de pago'));
      }
      if (refundByIntent.has(intent.id)) return sendJson(response, 409, errorBody('refund_conflict', 'La intención de pago ya tiene un reembolso'));
      const apiKey = apiKeyFrom(request);
      if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
      const limit = allowMutationRequest(apiKey);
      if (!limit.allowed) {
        response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
        response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
        return;
      }
      const refund: Refund = {
        id: `re_sandbox_${String(nextRefundId++).padStart(8, '0')}`,
        object: 'refund', payment_intent_id: intent.id, amount_minor: intent.amount_minor,
        currency: intent.currency, status: 'succeeded', ledger_boundary: ledgerBoundary,
      };
      refunds.set(refund.id, refund);
      refundByIntent.set(intent.id, refund);
      const result = { status: 201, body: refund as unknown as Record<string, unknown>, payload };
      idempotency.set(idempotencyId, result);
      sendJson(response, result.status, result.body);
      return;
    }

    if (route.route === 'POST /v1/payment-intents') {
      const key = idempotencyKeyFrom(request);
      if (!key) {
        sendJson(response, 400, errorBody('invalid_request', 'Se requiere la cabecera Idempotency-Key'));
        return;
      }
      let body: unknown;
      try { body = await readJsonBody(request); } catch {
        sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser JSON válido'));
        return;
      }
      const payload = canonicalize(body);
      const idempotencyId = `create:${key}`;
      const previous = idempotency.get(idempotencyId);
      if (previous) {
        if (previous.payload !== payload) sendJson(response, 409, errorBody('idempotency_key_conflict', 'Idempotency-Key ya se usó con una carga diferente'));
        else sendJson(response, previous.status, previous.body);
        return;
      }
      const input = body as Record<string, unknown>;
      if (!body || typeof body !== 'object' || Array.isArray(body) || !Number.isSafeInteger(input.amount_minor) || (input.amount_minor as number) <= 0 || typeof input.currency !== 'string' || !/^[A-Z]{3}$/.test(input.currency) || typeof input.merchant_order_id !== 'string' || input.merchant_order_id.length === 0 || (input.description !== undefined && typeof input.description !== 'string')) {
        sendJson(response, 400, errorBody('invalid_request', 'Se requieren amount_minor, currency y merchant_order_id'));
        return;
      }
      const apiKey = apiKeyFrom(request);
      if (!apiKey) {
        sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
        return;
      }
      const limit = allowMutationRequest(apiKey);
      if (!limit.allowed) {
        response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
        response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
        return;
      }
      const intent: PaymentIntent = {
        id: `pi_sandbox_${String(nextIntentId++).padStart(8, '0')}`,
        object: 'payment_intent',
        amount_minor: input.amount_minor as number,
        currency: input.currency,
        merchant_order_id: input.merchant_order_id,
        ...(input.description === undefined ? {} : { description: input.description as string }),
        status: 'requires_confirmation',
        ledger_boundary: ledgerBoundary,
      };
      intents.set(intent.id, intent);
      const result = { status: 201, body: intent as unknown as Record<string, unknown>, payload };
      idempotency.set(idempotencyId, result);
      sendJson(response, result.status, result.body);
      return;
    }

    if (route.route === 'POST /v1/payment-intents/{id}/confirm') {
      const key = idempotencyKeyFrom(request);
      if (!key) {
        sendJson(response, 400, errorBody('invalid_request', 'Se requiere la cabecera Idempotency-Key'));
        return;
      }
      const intent = intents.get(segments[3] ?? '');
      if (!intent) {
        sendJson(response, 404, errorBody('not_found', 'Intención de pago no encontrada'));
        return;
      }
      let body: unknown;
      try { body = await readJsonBody(request); } catch {
        sendJson(response, 400, errorBody('invalid_request', 'El cuerpo de la solicitud debe ser JSON válido'));
        return;
      }
      const payload = canonicalize(body);
      const idempotencyId = `confirm:${intent.id}:${key}`;
      const previous = idempotency.get(idempotencyId);
      if (previous) {
        if (previous.payload !== payload) sendJson(response, 409, errorBody('idempotency_key_conflict', 'Idempotency-Key ya se usó con una carga diferente'));
        else sendJson(response, previous.status, previous.body);
        return;
      }
      if (intent.status !== 'requires_confirmation') {
        sendJson(response, 409, errorBody('invalid_state', 'La intención de pago no se puede confirmar desde su estado actual'));
        return;
      }
      const apiKey = apiKeyFrom(request);
      if (!apiKey) return sendJson(response, 401, errorBody('unauthorized', 'Se requiere una clave API válida del entorno aislado'));
      const limit = allowMutationRequest(apiKey);
      if (!limit.allowed) {
        response.writeHead(429, { 'content-type': 'application/json; charset=utf-8', 'retry-after': String(limit.retryAfter) });
        response.end(JSON.stringify(errorBody('rate_limited', 'Se excedió el límite local de solicitudes; inténtelo después')));
        return;
      }
      intent.status = 'succeeded';
      const result = { status: 200, body: intent as unknown as Record<string, unknown>, payload };
      idempotency.set(idempotencyId, result);
      sendJson(response, result.status, result.body);
      return;
    }

    sendJson(response, 501, {
      error: 'not_implemented',
      message: `${route.route} está reservada para una tarea posterior de la Fase 5`,
      route: route.route,
      ledger_boundary: ledgerBoundary,
    });
  });
}

if (process.argv[1] && new URL(import.meta.url).pathname === process.argv[1]) {
  const port = Number.parseInt(process.env.PORT ?? '8090', 10);
  createServer().listen(port, '0.0.0.0', () => {
    console.log(`cholopay-gateway escuchando en :${port}`);
  });
}
