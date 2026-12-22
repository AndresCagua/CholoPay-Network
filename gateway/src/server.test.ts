import test from 'node:test';
import assert from 'node:assert/strict';
import type { AddressInfo } from 'node:net';
import { createServer as createMockServer } from 'node:http';
import { createServer } from './server.js';

async function withServer(run: (baseUrl: string) => Promise<void>, options: Parameters<typeof createServer>[0] = {}): Promise<void> {
  const server = createServer(options);
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const address = server.address() as AddressInfo;
  try {
    await run(`http://127.0.0.1:${address.port}`);
  } finally {
    await new Promise<void>((resolve, reject) => server.close((error) => error ? reject(error) : resolve()));
  }
}

async function withBiller(run: (baseUrl: string, setAvailable: () => void, setUnavailable: () => void) => Promise<void>): Promise<void> {
  let available = true;
  const intents = new Map<string, string>();
  const biller = createMockServer(async (request, response) => {
    const chunks: Buffer[] = [];
    for await (const chunk of request) chunks.push(Buffer.from(chunk));
    const body = chunks.length ? JSON.parse(Buffer.concat(chunks).toString()) : {};
    response.setHeader('content-type', 'application/json');
    if (!available) { response.writeHead(503); response.end(JSON.stringify({ error: 'unavailable' })); return; }
    if (request.method === 'GET' && request.url === '/v1/invoices') { response.writeHead(200); response.end(JSON.stringify({ invoices: [{ id: 'invoice-elec-2025-001', service: 'electricity', amount: '42.50', currency: 'USD', status: 'open' }] })); return; }
    if (request.method === 'GET' && request.url === '/v1/obligations') { response.writeHead(200); response.end(JSON.stringify({ items: [{ id: 'obligation-fine-001', type: 'fine', amount_minor: 2500, currency: 'SYN', status: 'unpaid' }] })); return; }
    if (request.url === '/api/v1/payment-intents' || request.url?.startsWith('/v1/obligations/') && request.url.endsWith('/payment-intents')) {
      const key = String(request.headers['idempotency-key']);
      const id = intents.get(key) ?? `pi_${intents.size + 1}`;
      intents.set(key, id);
      response.writeHead(201); response.end(JSON.stringify({ id })); return;
    }
    if (request.url === '/api/v1/internal/payment-events' || request.url === '/v1/internal/payment-events') { response.writeHead(200); response.end(JSON.stringify({ status: 'PAID', synthetic: true })); return; }
    response.writeHead(404); response.end('{}');
  });
  await new Promise<void>((resolve) => biller.listen(0, '127.0.0.1', resolve));
  const address = biller.address() as AddressInfo;
  try { await run(`http://127.0.0.1:${address.port}`, () => { available = true; }, () => { available = false; }); }
  finally { await new Promise<void>((resolve, reject) => biller.close((error) => error ? reject(error) : resolve())); }
}

test('la salud es pública e informa del esqueleto de la pasarela', async () => {
  await withServer(async (baseUrl) => {
    const response = await fetch(`${baseUrl}/health/live`);
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { status: 'ok', service: 'cholopay-gateway' });
  });
});

test('las rutas contractuales protegidas rechazan credenciales ausentes e insuficientes', async () => {
  await withServer(async (baseUrl) => {
    const missing = await fetch(`${baseUrl}/v1/payment-intents`, { method: 'POST' });
    assert.equal(missing.status, 401);

    const readOnly = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_ro' },
    });
    assert.equal(readOnly.status, 403);
  });
});

test('limita por API key después de autorizar, sin contar rechazos previos, y permite avanzar la ventana', async () => {
  let now = 1_000_000;
  await withServer(async (baseUrl) => {
    const request = (apiKey: string, idempotencyKey: string, body: unknown = { amount_minor: 100, currency: 'USD', merchant_order_id: idempotencyKey }) => fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST',
      headers: { 'X-Api-Key': apiKey, 'Idempotency-Key': idempotencyKey, 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
    assert.equal((await request('sk_sandbox_merchant_rw', 'invalid', { amount_minor: 0 })).status, 400);
    assert.equal((await request('sk_sandbox_merchant_rw', 'rate-1')).status, 201);
    assert.equal((await request('sk_sandbox_merchant_rw', 'rate-2')).status, 429);
    const limited = await request('sk_sandbox_merchant_rw', 'rate-3');
    assert.equal(limited.status, 429);
    assert.match(limited.headers.get('retry-after') ?? '', /^[1-9][0-9]*$/);
    assert.deepEqual(await limited.json(), { error: 'rate_limited', message: 'Se excedió el límite local de solicitudes; inténtelo después' });
    assert.equal((await request('sk_sandbox_merchant_ro', 'read-only')).status, 403);
    assert.equal((await fetch(`${baseUrl}/health/live`)).status, 200);
    now += 60_000;
    assert.equal((await request('sk_sandbox_merchant_rw', 'rate-4')).status, 201);
  }, { rateLimitMaxRequests: 1, rateLimitWindowSeconds: 60, clock: () => now });
});

test('aplica el límite a confirmaciones, pagos de facturas y webhooks sin mutar al rechazar', async () => {
  let now = 1_000_000;
  await withServer(async (baseUrl) => {
    const create = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'mutation-limit-create', 'Content-Type': 'application/json' },
      body: JSON.stringify({ amount_minor: 100, currency: 'USD', merchant_order_id: 'MUTATION-LIMIT' }),
    });
    const intent = await create.json() as { id: string };
    const limitedConfirm = await fetch(`${baseUrl}/v1/payment-intents/${intent.id}/confirm`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'mutation-limit-confirm' },
    });
    assert.equal(limitedConfirm.status, 429);
    assert.equal((await (await fetch(`${baseUrl}/v1/payment-intents/${intent.id}`, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_ro' } })).json() as { status: string }).status, 'requires_confirmation');

    now += 60_000;
    const confirmed = await fetch(`${baseUrl}/v1/payment-intents/${intent.id}/confirm`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'mutation-limit-confirm-ok' },
    });
    assert.equal(confirmed.status, 200);
  }, { rateLimitMaxRequests: 1, rateLimitWindowSeconds: 60, clock: () => now });

  await withServer(async (baseUrl) => {
    const first = await fetch(`${baseUrl}/v1/webhook-endpoints`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: 'http://sandbox.local/webhooks/limit' }),
    });
    assert.equal(first.status, 201);
    const limited = await fetch(`${baseUrl}/v1/webhook-endpoints`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: 'http://sandbox.local/webhooks/limit-2' }),
    });
    assert.equal(limited.status, 429);
    assert.match(limited.headers.get('retry-after') ?? '', /^[1-9][0-9]*$/);
  }, { rateLimitMaxRequests: 1 });

  await withBiller(async (billerUrl) => {
    await withServer(async (baseUrl) => {
      const body = { participant_id: 'BANCO_COSTA', invoice_id: 'invoice-elec-2025-001', service: 'electricity', amount: '42.50', currency: 'USD' };
      const first = await fetch(`${baseUrl}/v1/bill-payments`, {
        method: 'POST',
        headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'mutation-limit-bill-1', 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      });
      assert.equal(first.status, 201);
      const limited = await fetch(`${baseUrl}/v1/bill-payments`, {
        method: 'POST',
        headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'mutation-limit-bill-2', 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      });
      assert.equal(limited.status, 429);
      assert.match(limited.headers.get('retry-after') ?? '', /^[1-9][0-9]*$/);
    }, { billerBaseUrl: billerUrl, rateLimitMaxRequests: 1 });
  });
});

test('crea y consulta una intención de pago sintética sin escribir diarios', async () => {
  await withServer(async (baseUrl) => {
    const headers = {
      'X-Api-Key': 'sk_sandbox_merchant_rw',
      'Idempotency-Key': 'order-1001-create',
      'Content-Type': 'application/json',
    };
    const response = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST',
      headers,
      body: JSON.stringify({
        amount_minor: 2500,
        currency: 'USD',
        merchant_order_id: 'ORDER-1001',
        description: 'Compra simulada',
      }),
    });
    assert.equal(response.status, 201);
    const created = await response.json() as Record<string, unknown>;
    assert.equal(created.object, 'payment_intent');
    assert.equal(created.status, 'requires_confirmation');
    assert.equal(created.amount_minor, 2500);
    assert.equal(created.currency, 'USD');
    assert.match(String(created.id), /^pi_sandbox_/);
    assert.match(String(created.ledger_boundary), /nunca escribe saldos ni diarios/);

    const queried = await fetch(`${baseUrl}/v1/payment-intents/${created.id}`, {
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_ro' },
    });
    assert.equal(queried.status, 200);
    assert.deepEqual(await queried.json(), created);
  });
});

test('reproduce una creación idempotente y rechaza una carga conflictiva', async () => {
  await withServer(async (baseUrl) => {
    const headers = {
      'X-Api-Key': 'sk_sandbox_merchant_rw',
      'Idempotency-Key': 'stable-create',
      'Content-Type': 'application/json',
    };
    const payload = { amount_minor: 100, currency: 'USD', merchant_order_id: 'ORDER-1' };
    const first = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST', headers, body: JSON.stringify(payload),
    });
    const firstBody = await first.json();
    const replay = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST', headers, body: JSON.stringify(payload),
    });
    assert.equal(replay.status, 201);
    assert.deepEqual(await replay.json(), firstBody);

    const conflict = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST', headers,
      body: JSON.stringify({ ...payload, amount_minor: 101 }),
    });
    assert.equal(conflict.status, 409);
    assert.deepEqual(await conflict.json(), {
      error: 'idempotency_key_conflict',
      message: 'Idempotency-Key ya se usó con una carga diferente',
    });
  });
});

test('confirma una intención mediante transiciones de estado sintéticas explícitas', async () => {
  await withServer(async (baseUrl) => {
    const create = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST',
      headers: {
        'X-Api-Key': 'sk_sandbox_merchant_rw',
        'Idempotency-Key': 'transition-create',
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({ amount_minor: 500, currency: 'USD', merchant_order_id: 'ORDER-2' }),
    });
    const intent = await create.json() as { id: string };
    const confirm = await fetch(`${baseUrl}/v1/payment-intents/${intent.id}/confirm`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'transition-confirm' },
    });
    assert.equal(confirm.status, 200);
    const confirmed = await confirm.json() as Record<string, unknown>;
    assert.equal(confirmed.status, 'succeeded');

    const replay = await fetch(`${baseUrl}/v1/payment-intents/${intent.id}/confirm`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'transition-confirm' },
    });
    assert.deepEqual(await replay.json(), confirmed);

    const queried = await fetch(`${baseUrl}/v1/payment-intents/${intent.id}`, {
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_ro' },
    });
    assert.equal((await queried.json() as { status: string }).status, 'succeeded');
  });
});

test('completa un pago eléctrico de Banco Costa mediante el facturador y conserva la semántica de repetición/conflicto', async () => {
  await withBiller(async (billerUrl) => {
    await withServer(async () => {
      const headers = { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'costa-elec-001', 'Content-Type': 'application/json' };
      const body = { participant_id: 'BANCO_COSTA', invoice_id: 'invoice-elec-2025-001', service: 'electricity', amount: '42.50', currency: 'USD' };
      const server = createServer({ billerBaseUrl: billerUrl });
      await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
      const address = server.address() as AddressInfo;
      try {
        const url = `http://127.0.0.1:${address.port}/v1/bill-payments`;
        const first = await fetch(url, { method: 'POST', headers, body: JSON.stringify(body) });
        assert.equal(first.status, 201);
        const payment = await first.json() as Record<string, unknown>;
        assert.equal(payment.status, 'APPLIED');
        assert.equal(payment.participant_id, 'BANCO_COSTA');
        const replay = await fetch(url, { method: 'POST', headers, body: JSON.stringify(body) });
        assert.equal(replay.status, 201);
        assert.deepEqual(await replay.json(), payment);
        const conflict = await fetch(url, { method: 'POST', headers, body: JSON.stringify({ ...body, amount: '1.00' }) });
        assert.equal(conflict.status, 409);
      } finally { await new Promise<void>((resolve, reject) => server.close((error) => error ? reject(error) : resolve())); }
    });
  });
});

test('agrega obligaciones participant-scoped de utilities y tránsito', async () => {
  await withBiller(async (billerUrl) => {
    await withServer(async (baseUrl) => {
      const response = await fetch(`${baseUrl}/v1/participants/BANCO_COSTA/obligations`, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_ro' } });
      assert.equal(response.status, 200);
      const body = await response.json() as { obligations: Array<{ kind: string }> };
      assert.deepEqual(body.obligations.map((item) => item.kind), ['electricity', 'fine']);
    }, { billerBaseUrl: billerUrl, transitBaseUrl: billerUrl });
  });
});

test('generaliza el pago sintético de una obligación de tránsito', async () => {
  await withBiller(async (billerUrl) => {
    await withServer(async () => {
      const server = createServer({ transitBaseUrl: billerUrl });
      await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
      const address = server.address() as AddressInfo;
      try {
        const response = await fetch(`http://127.0.0.1:${address.port}/v1/bill-payments`, {
          method: 'POST',
          headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'transit-fine-001', 'Content-Type': 'application/json' },
          body: JSON.stringify({ participant_id: 'BANCO_SIERRA', biller: 'transit', obligation_id: 'obligation-fine-001', service: 'traffic_fine', amount: '25.00', currency: 'SYN' }),
        });
        assert.equal(response.status, 201);
        const payment = await response.json() as Record<string, unknown>;
        assert.equal(payment.status, 'APPLIED');
        assert.equal(payment.biller, 'transit');
        assert.equal(payment.obligation_id, 'obligation-fine-001');
      } finally { await new Promise<void>((resolve, reject) => server.close((error) => error ? reject(error) : resolve())); }
    });
  });
});

test('mantiene pendiente el pago de factura mientras el facturador no está disponible y lo aplica al reintentar', async () => {
  await withBiller(async (billerUrl, setAvailable, setUnavailable) => {
    await withServer(async () => {
      setUnavailable();
      const server = createServer({ billerBaseUrl: billerUrl });
      await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
      const address = server.address() as AddressInfo;
      try {
        const headers = { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'costa-elec-eventual', 'Content-Type': 'application/json' };
        const body = { participant_id: 'BANCO_COSTA', invoice_id: 'invoice-elec-2025-001', service: 'electricity', amount: '42.50', currency: 'USD' };
        const first = await fetch(`http://127.0.0.1:${address.port}/v1/bill-payments`, { method: 'POST', headers, body: JSON.stringify(body) });
        assert.equal(first.status, 202);
        const pending = await first.json() as { id: string; status: string };
        assert.equal(pending.status, 'PENDING_BILLER');
        setAvailable();
        const apply = await fetch(`http://127.0.0.1:${address.port}/v1/bill-payments/${pending.id}/apply`, { method: 'POST', headers, body: '{}' });
        assert.equal(apply.status, 201);
        assert.equal((await apply.json() as { status: string }).status, 'APPLIED');
      } finally { await new Promise<void>((resolve, reject) => server.close((error) => error ? reject(error) : resolve())); }
    });
  });
});

test('reembolsa solo intenciones exitosas y rechaza la reutilización conflictiva de idempotencia', async () => {
  await withServer(async (baseUrl) => {
    const create = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'refund-create', 'Content-Type': 'application/json' },
      body: JSON.stringify({ amount_minor: 900, currency: 'USD', merchant_order_id: 'ORDER-REFUND' }),
    });
    const intent = await create.json() as { id: string };
    const beforeConfirmation = await fetch(`${baseUrl}/v1/refunds`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'refund-before-confirm', 'Content-Type': 'application/json' },
      body: JSON.stringify({ payment_intent_id: intent.id, amount_minor: 900, currency: 'USD' }),
    });
    assert.equal(beforeConfirmation.status, 409);

    await fetch(`${baseUrl}/v1/payment-intents/${intent.id}/confirm`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'refund-confirm' },
    });
    const headers = { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'refund-1', 'Content-Type': 'application/json' };
    const body = { payment_intent_id: intent.id, amount_minor: 900, currency: 'USD' };
    const first = await fetch(`${baseUrl}/v1/refunds`, { method: 'POST', headers, body: JSON.stringify(body) });
    assert.equal(first.status, 201);
    const refund = await first.json() as Record<string, unknown>;
    assert.equal(refund.status, 'succeeded');
    assert.equal(refund.payment_intent_id, intent.id);
    assert.match(String(refund.ledger_boundary), /nunca escribe saldos ni diarios/);
    const replay = await fetch(`${baseUrl}/v1/refunds`, { method: 'POST', headers, body: JSON.stringify(body) });
    assert.equal(replay.status, 201);
    assert.deepEqual(await replay.json(), refund);
    const conflict = await fetch(`${baseUrl}/v1/refunds`, { method: 'POST', headers, body: JSON.stringify({ ...body, amount_minor: 800 }) });
    assert.equal(conflict.status, 409);
  }, { rateLimitMaxRequests: 10 });
});

test('valida la entrada de la intención de pago y mantiene sin cambios el alcance de lectura', async () => {
  await withServer(async (baseUrl) => {
    const invalid = await fetch(`${baseUrl}/v1/payment-intents`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Idempotency-Key': 'invalid' },
      body: JSON.stringify({ amount_minor: 0, currency: 'usd' }),
    });
    assert.equal(invalid.status, 400);
    assert.equal((await invalid.json() as { error: string }).error, 'invalid_request');

    const forbidden = await fetch(`${baseUrl}/v1/payment-intents/nope/confirm`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_ro', 'Idempotency-Key': 'confirm' },
    });
    assert.equal(forbidden.status, 403);
  }, { rateLimitMaxRequests: 10 });
});

test('registra un webhook sintético y acepta una vez una firma HMAC válida con marca de tiempo', async () => {
  await withServer(async (baseUrl) => {
    const registration = await fetch(`${baseUrl}/v1/webhook-endpoints`, {
      method: 'POST',
      headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: 'http://sandbox.local/webhooks/orders' }),
    });
    assert.equal(registration.status, 201);
    const endpoint = await registration.json() as { id: string; secret: string };
    const payload = JSON.stringify({ id: 'evt_001', type: 'payment.succeeded' });
    const timestamp = Math.floor(Date.now() / 1000);
    const signature = await import('node:crypto').then(({ createHmac }) => createHmac('sha256', endpoint.secret).update(`${timestamp}.${payload}`).digest('hex'));
    const delivered = await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/events`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Webhook-Signature': `t=${timestamp},v1=${signature}` },
      body: payload,
    });
    assert.equal(delivered.status, 202);
    assert.deepEqual(await delivered.json(), { accepted: true, event_id: 'evt_001', attempt: 1 });
  });
});

test('rechaza una firma de webhook repetida', async () => {
  await withServer(async (baseUrl) => {
    const registration = await fetch(`${baseUrl}/v1/webhook-endpoints`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: 'http://sandbox.local/webhooks/replay' }),
    });
    const endpoint = await registration.json() as { id: string; secret: string };
    const payload = JSON.stringify({ id: 'evt_replay', type: 'test' });
    const timestamp = Math.floor(Date.now() / 1000);
    const { createHmac } = await import('node:crypto');
    const signature = createHmac('sha256', endpoint.secret).update(`${timestamp}.${payload}`).digest('hex');
    const headers = { 'Content-Type': 'application/json', 'Webhook-Signature': `t=${timestamp},v1=${signature}` };
    const first = await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/events`, { method: 'POST', headers, body: payload });
    assert.equal(first.status, 202);
    const replay = await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/events`, { method: 'POST', headers, body: payload });
    assert.equal(replay.status, 409);
    assert.deepEqual(await replay.json(), { error: 'replay_detected', message: 'La firma del webhook ya fue aceptada' });
  });
});

test('expone consulta, reintento explícito y recuperación de entregas sin duplicar identidad ni intentos', async () => {
  await withServer(async (baseUrl) => {
    const registration = await fetch(`${baseUrl}/v1/webhook-endpoints`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: 'http://sandbox.local/webhooks/lifecycle' }),
    });
    const endpoint = await registration.json() as { id: string };
    const headers = { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' };
    const deliver = (outcome: string) => fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries`, {
      method: 'POST', headers, body: JSON.stringify({ event: { id: 'evt_lifecycle', type: 'test' }, outcome }),
    });
    await deliver('fail');
    const statusUrl = `${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries/evt_lifecycle`;
    const queried = await fetch(statusUrl, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw' } });
    assert.equal(queried.status, 200);
    const pending = await queried.json() as Record<string, unknown>;
    assert.equal(pending.status, 'retry_scheduled');
    assert.equal(pending.attempt, 1);
    assert.equal(pending.endpoint_id, endpoint.id);
    assert.equal(pending.event_id, 'evt_lifecycle');

    const retryHeaders = { ...headers, 'Idempotency-Key': 'lifecycle-retry-1' };
    const retried = await fetch(`${statusUrl}/retry`, { method: 'POST', headers: retryHeaders, body: '{}' });
    assert.equal(retried.status, 202);
    assert.deepEqual(await retried.json(), { status: 'retry_scheduled', attempt: 2, max_attempts: 3 });
    const retryReplay = await fetch(`${statusUrl}/retry`, { method: 'POST', headers: retryHeaders, body: '{}' });
    assert.deepEqual(await retryReplay.json(), { status: 'retry_scheduled', attempt: 2, max_attempts: 3 });
    const afterRetry = await (await fetch(statusUrl, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw' } })).json() as { attempt: number };
    assert.equal(afterRetry.attempt, 2);

    await deliver('fail');
    const dead = await deliver('fail');
    assert.equal(dead.status, 202);
    const deadStatus = await (await fetch(statusUrl, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw' } })).json() as { status: string; attempt: number };
    assert.equal(deadStatus.status, 'dead_lettered');
    assert.equal(deadStatus.attempt, 3);

    const recoverHeaders = { ...headers, 'Idempotency-Key': 'lifecycle-recover-1' };
    const recovered = await fetch(`${statusUrl}/recover`, { method: 'POST', headers: recoverHeaders, body: '{}' });
    assert.equal(recovered.status, 202);
    assert.deepEqual(await recovered.json(), { status: 'recovered', attempt: 3, max_attempts: 3, dlq_size: 0 });
    const recoveredStatus = await (await fetch(statusUrl, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw' } })).json() as { status: string; attempt: number };
    assert.equal(recoveredStatus.status, 'recovered');
    assert.equal(recoveredStatus.attempt, 3);
    const recoverReplay = await fetch(`${statusUrl}/recover`, { method: 'POST', headers: recoverHeaders, body: '{}' });
    assert.equal(recoverReplay.status, 202);
    assert.deepEqual(await recoverReplay.json(), { status: 'recovered', attempt: 3, max_attempts: 3, dlq_size: 0 });
    const invalidRecovery = await fetch(`${statusUrl}/recover`, { method: 'POST', headers: { ...headers, 'Idempotency-Key': 'lifecycle-recover-invalid' }, body: '{}' });
    assert.equal(invalidRecovery.status, 409);
    assert.deepEqual(await invalidRecovery.json(), { error: 'invalid_state', message: 'Solo se pueden recuperar entregas en mensajes muertos' });

    const invalidRetry = await fetch(`${statusUrl}/retry`, { method: 'POST', headers: { ...headers, 'Idempotency-Key': 'lifecycle-retry-2' }, body: '{}' });
    assert.equal(invalidRetry.status, 409);
    assert.deepEqual(await invalidRetry.json(), { error: 'invalid_state', message: 'Solo se pueden reintentar entregas pendientes' });
    const invalidDelivery = await deliver('success');
    assert.equal(invalidDelivery.status, 409);
    assert.deepEqual(await invalidDelivery.json(), { error: 'invalid_state', message: 'La entrega fue recuperada como evidencia y no puede continuar sin una nueva entrega' });
    const noMutation = await (await fetch(statusUrl, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw' } })).json() as { status: string; attempt: number };
    assert.equal(noMutation.status, 'recovered');
    assert.equal(noMutation.attempt, 3);
  }, { rateLimitMaxRequests: 20 });
});

test('lista entregas con alcance de lectura, filtros deterministas, cursor, métricas, DLQ y auditoría acotada sin mutar ante entradas inválidas', async () => {
  let now = 10_000;
  await withServer(async (baseUrl) => {
    const registration = await fetch(`${baseUrl}/v1/webhook-endpoints`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: 'http://sandbox.local/webhooks/operations' }),
    });
    const endpoint = await registration.json() as { id: string };
    const writeHeaders = { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' };
    const readHeaders = { 'X-Api-Key': 'sk_sandbox_merchant_ro' };
    const deliver = (eventId: string, type: string, outcome: string) => fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries`, {
      method: 'POST', headers: writeHeaders, body: JSON.stringify({ event: { id: eventId, type }, outcome }),
    });
    await deliver('evt_audit', 'order.created', 'fail');
    await deliver('evt_audit', 'order.created', 'fail');
    await deliver('evt_audit', 'order.created', 'fail');
    await deliver('evt_ok', 'payment.succeeded', 'success');

    assert.equal((await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries`, { headers: {} })).status, 401);
    assert.equal((await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries`, { headers: { 'X-Api-Key': 'sk_sandbox_merchant_ro' } })).status, 200);
    const firstPage = await (await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries?limit=1`, { headers: readHeaders })).json() as { data: Array<Record<string, unknown>>; next_cursor: string | null; has_more: boolean };
    assert.equal(firstPage.data.length, 1);
    assert.equal(firstPage.data[0]?.event_id, 'evt_audit');
    assert.equal(firstPage.has_more, true);
    const secondPage = await (await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries?limit=1&cursor=${firstPage.next_cursor}`, { headers: readHeaders })).json() as { data: Array<Record<string, unknown>>; has_more: boolean };
    assert.deepEqual(secondPage.data.map((item) => item.event_id), ['evt_ok']);
    assert.equal(secondPage.has_more, false);
    const eventPage = await (await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries?event_type=payment.succeeded&limit=1`, { headers: readHeaders })).json() as { data: Array<Record<string, unknown>> };
    assert.deepEqual(eventPage.data.map((item) => item.event_id), ['evt_ok']);
    const invalid = await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries?status=desconocido&limit=0`, { headers: readHeaders });
    assert.equal(invalid.status, 400);
    assert.deepEqual(await invalid.json(), { error: 'invalid_request', message: 'Los filtros y la paginación no son válidos' });
    const invalidCursor = await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries?cursor=1e2`, { headers: readHeaders });
    assert.equal(invalidCursor.status, 400);
    const afterInvalid = await (await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries?status=dead_lettered`, { headers: readHeaders })).json() as { data: Array<Record<string, unknown>> };
    assert.equal(afterInvalid.data.length, 1);

    const audit = (await (await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries/evt_audit`, { headers: readHeaders })).json()) as { audit: Array<{ from_status: string | null; to_status: string }> };
    assert.deepEqual(audit.audit.map((entry) => [entry.from_status, entry.to_status]), [
      ['pending', 'retry_scheduled'], ['retry_scheduled', 'retry_scheduled'], ['retry_scheduled', 'dead_lettered'],
    ]);
    const metrics = await (await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries/metrics`, { headers: readHeaders })).json() as { total: number; dlq_size: number; by_status: Record<string, number>; synthetic: boolean };
    assert.equal(metrics.total, 2);
    assert.equal(metrics.dlq_size, 1);
    assert.equal(metrics.by_status.dead_lettered, 1);
    assert.equal(metrics.by_status.delivered, 1);
    assert.equal(metrics.synthetic, true);
    const summary = await (await fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries/dlq-summary`, { headers: readHeaders })).json() as { size: number; event_ids: string[]; max_size: number };
    assert.deepEqual(summary, { object: 'webhook_dlq_summary', endpoint_id: endpoint.id, size: 1, max_size: 100, event_ids: ['evt_audit'], ledger_boundary: 'Esta pasarela nunca escribe saldos ni diarios.' });
  }, { rateLimitMaxRequests: 20 });
});

test('avanza reintentos sintéticos acotados y admite un fallo final en la DLQ en memoria', async () => {
  await withServer(async (baseUrl) => {
    const registration = await fetch(`${baseUrl}/v1/webhook-endpoints`, {
      method: 'POST', headers: { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: 'http://sandbox.local/webhooks/retries' }),
    });
    const endpoint = await registration.json() as { id: string };
    const headers = { 'X-Api-Key': 'sk_sandbox_merchant_rw', 'Content-Type': 'application/json' };
    const request = () => fetch(`${baseUrl}/v1/webhook-endpoints/${endpoint.id}/deliveries`, {
      method: 'POST', headers, body: JSON.stringify({ event: { id: 'evt_retry', type: 'test' }, outcome: 'fail' }),
    });
    assert.deepEqual(await (await request()).json(), { status: 'retry_scheduled', attempt: 1, max_attempts: 3 });
    assert.deepEqual(await (await request()).json(), { status: 'retry_scheduled', attempt: 2, max_attempts: 3 });
    const dead = await request();
    assert.equal(dead.status, 202);
    assert.deepEqual(await dead.json(), { status: 'dead_lettered', attempt: 3, max_attempts: 3, dlq_size: 1 });
    const replayedDeadLetter = await request();
    assert.equal(replayedDeadLetter.status, 202);
    assert.deepEqual(await replayedDeadLetter.json(), { status: 'dead_lettered', attempt: 3, max_attempts: 3, dlq_size: 1 });
  }, { rateLimitMaxRequests: 10 });
});
