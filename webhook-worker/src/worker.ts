import { randomUUID } from 'node:crypto';
import { Pool, type PoolClient } from 'pg';

const databaseUrl = process.env.DATABASE_URL ?? 'postgresql://cholopay:cholopay_local_only@webhook-db:5432/cholopay_webhooks';
const workerId = `webhook-worker-${randomUUID()}`;
const intervalo = Number.parseInt(process.env.WEBHOOK_WORKER_INTERVAL_MS ?? '500', 10);
const timeoutMs = Number.parseInt(process.env.WEBHOOK_DELIVERY_TIMEOUT_MS ?? '1000', 10);
const maxAttempts = Number.parseInt(process.env.WEBHOOK_MAX_ATTEMPTS ?? '3', 10);
const pool = new Pool({ connectionString: databaseUrl });

async function reclamar(client: PoolClient) {
  const result = await client.query(`
    WITH candidatos AS (
      SELECT id FROM webhook_outbox
      WHERE (status IN ('pending','failed') AND available_at <= now())
         OR (status='processing' AND locked_at < now() - ($2 || ' milliseconds')::interval)
      ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 10
    )
    UPDATE webhook_outbox o SET status='processing', locked_at=now(), locked_by=$1, lease_token=md5($1 || ':' || o.id::text || ':' || clock_timestamp()::text), attempts=attempts+1, available_at=now()
    FROM candidatos c WHERE o.id=c.id RETURNING o.id, o.delivery_id, o.lease_token`, [workerId, timeoutMs]);
  return result.rows as Array<{ id: number; delivery_id: number; lease_token: string }>;
}

async function procesar(id: number, deliveryId: number, leaseToken: string) {
  const client = await pool.connect();
  try {
    await client.query('BEGIN');
    const delivery = await client.query(`SELECT d.*, e.url FROM webhook_deliveries d JOIN webhook_endpoints e ON e.id=d.endpoint_id WHERE d.id=$1 FOR UPDATE`, [deliveryId]);
    if (!delivery.rowCount) { await client.query("UPDATE webhook_outbox SET status='published', lease_token=NULL WHERE id=$1 AND locked_by=$2 AND lease_token=$3", [id, workerId, leaseToken]); await client.query('COMMIT'); return; }
    const lease = await client.query("SELECT 1 FROM webhook_outbox WHERE id=$1 AND status='processing' AND locked_by=$2 AND lease_token=$3 FOR UPDATE", [id, workerId, leaseToken]);
    if (!lease.rowCount) { await client.query('ROLLBACK'); return; }
    const row = delivery.rows[0] as { attempt: number; max_attempts: number; outcome: string; url: string; status: string };
    const attempt = row.attempt + 1;
    await client.query('UPDATE webhook_deliveries SET attempt=$2, updated_at=now() WHERE id=$1', [deliveryId, attempt]);
    // Límite educativo: no se abre una conexión HTTP real. La URL y outcome controlan el simulador.
    const latencia = Number.parseInt(process.env.WEBHOOK_SIMULATED_LATENCY_MS ?? '0', 10);
    const entrega = new Promise<'success' | 'failure'>((resolve) => setTimeout(() => resolve(row.outcome === 'success' ? 'success' : 'failure'), Math.max(0, latencia)));
    const timeout = new Promise<'timeout'>((resolve) => setTimeout(() => resolve('timeout'), Math.max(1, timeoutMs)));
    const resultado = await Promise.race([entrega, timeout]);
    await client.query('INSERT INTO webhook_delivery_attempts(delivery_id,attempt,result) VALUES ($1,$2,$3)', [deliveryId, attempt, resultado]);
    const exitoso = resultado === 'success';
    if (exitoso) {
      await client.query("UPDATE webhook_deliveries SET status='delivered', updated_at=now() WHERE id=$1", [deliveryId]);
      await client.query("INSERT INTO webhook_delivery_audit(delivery_id,from_status,to_status,attempt,reason) VALUES ($1,$2,'delivered',$3,'entrega sintética')", [deliveryId, row.status, attempt]);
    } else if (attempt < Math.min(row.max_attempts, maxAttempts)) {
      const segundos = Math.min(60, 2 ** attempt);
      await client.query("UPDATE webhook_deliveries SET status='retry_scheduled', next_attempt_at=now()+($2 || ' seconds')::interval, updated_at=now() WHERE id=$1", [deliveryId, segundos]);
      await client.query("INSERT INTO webhook_delivery_audit(delivery_id,from_status,to_status,attempt,reason) VALUES ($1,$2,'retry_scheduled',$3,'fallo sintético con backoff')", [deliveryId, row.status, attempt]);
      await client.query("UPDATE webhook_outbox SET status='pending', available_at=now()+($2 || ' seconds')::interval, locked_at=NULL, locked_by=NULL, lease_token=NULL WHERE id=$1 AND locked_by=$3 AND lease_token=$4", [id, segundos, workerId, leaseToken]);
      await client.query('COMMIT'); return;
    } else {
      await client.query("UPDATE webhook_deliveries SET status='dead_lettered', updated_at=now(), last_error='agotamiento sintético de reintentos' WHERE id=$1", [deliveryId]);
      await client.query("INSERT INTO webhook_dlq(delivery_id,reason) VALUES ($1,'agotamiento sintético de reintentos') ON CONFLICT DO NOTHING", [deliveryId]);
      await client.query("INSERT INTO webhook_delivery_audit(delivery_id,from_status,to_status,attempt,reason) VALUES ($1,$2,'dead_lettered',$3,'agotamiento sintético')", [deliveryId, row.status, attempt]);
    }
    await client.query("UPDATE webhook_outbox SET status='published', locked_at=NULL, locked_by=NULL, lease_token=NULL WHERE id=$1 AND locked_by=$2 AND lease_token=$3", [id, workerId, leaseToken]);
    await client.query('COMMIT');
  } catch (error) {
    await client.query('ROLLBACK');
    await client.query("UPDATE webhook_outbox SET status='failed', available_at=now()+interval '2 seconds', locked_at=NULL, locked_by=NULL, lease_token=NULL WHERE id=$1 AND locked_by=$2 AND lease_token=$3", [id, workerId, leaseToken]).catch(() => undefined);
    console.error('fallo del worker', error instanceof Error ? error.message : error);
  } finally { client.release(); }
}

async function ciclo() {
  const client = await pool.connect();
  try { await client.query('BEGIN'); const trabajos = await reclamar(client); await client.query('COMMIT'); for (const trabajo of trabajos) await procesar(trabajo.id, trabajo.delivery_id, trabajo.lease_token); }
  catch (error) { await client.query('ROLLBACK').catch(() => undefined); console.error('fallo al reclamar', error); }
  finally { client.release(); }
}

async function iniciar() { await pool.query('SELECT 1'); console.log(`worker webhook durable activo (${workerId}, timeout=${timeoutMs}ms)`); setInterval(() => void ciclo(), intervalo); await ciclo(); }
void iniciar().catch((error) => { console.error('worker no disponible', error); process.exitCode = 1; });
