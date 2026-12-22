-- Esquema durable de webhooks sintéticos; no representa dinero ni un ledger.
CREATE TABLE IF NOT EXISTS webhook_endpoints (
  id text PRIMARY KEY,
  url text NOT NULL CHECK (url ~ '^https?://'),
  secret text NOT NULL,
  status text NOT NULL DEFAULT 'enabled' CHECK (status IN ('enabled','disabled')),
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS webhook_replayed_signatures (
  endpoint_id text NOT NULL REFERENCES webhook_endpoints(id) ON DELETE CASCADE,
  replay_key text NOT NULL,
  accepted_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(endpoint_id, replay_key)
);
CREATE TABLE IF NOT EXISTS webhook_deliveries (
  id bigserial PRIMARY KEY,
  endpoint_id text NOT NULL REFERENCES webhook_endpoints(id),
  event_id text NOT NULL,
  event jsonb NOT NULL,
  outcome text NOT NULL CHECK (outcome IN ('success','fail')),
  status text NOT NULL CHECK (status IN ('pending','retry_scheduled','delivered','dead_lettered','recovered')),
  attempt integer NOT NULL DEFAULT 0 CHECK (attempt >= 0),
  max_attempts integer NOT NULL DEFAULT 3,
  next_attempt_at timestamptz NOT NULL DEFAULT now(),
  last_error text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(endpoint_id, event_id)
);
CREATE TABLE IF NOT EXISTS webhook_delivery_attempts (
  id bigserial PRIMARY KEY,
  delivery_id bigint NOT NULL REFERENCES webhook_deliveries(id),
  attempt integer NOT NULL,
  started_at timestamptz NOT NULL DEFAULT now(),
  finished_at timestamptz,
  result text NOT NULL CHECK (result IN ('success','failure','timeout')),
  status_code integer,
  error_message text,
  UNIQUE(delivery_id, attempt)
);
CREATE TABLE IF NOT EXISTS webhook_delivery_audit (
  id bigserial PRIMARY KEY,
  delivery_id bigint NOT NULL REFERENCES webhook_deliveries(id),
  from_status text,
  to_status text NOT NULL,
  attempt integer NOT NULL,
  reason text,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS webhook_idempotency (
  scope text NOT NULL,
  idempotency_key text NOT NULL,
  request_hash text NOT NULL,
  response_status integer NOT NULL,
  response_body jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(scope, idempotency_key)
);
CREATE TABLE IF NOT EXISTS webhook_outbox (
  id bigserial PRIMARY KEY,
  delivery_id bigint NOT NULL REFERENCES webhook_deliveries(id),
  kind text NOT NULL DEFAULT 'webhook.delivery',
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','processing','published','failed')),
  available_at timestamptz NOT NULL DEFAULT now(),
  locked_at timestamptz,
  locked_by text,
  attempts integer NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(delivery_id, kind)
);
CREATE TABLE IF NOT EXISTS webhook_dlq (
  delivery_id bigint PRIMARY KEY REFERENCES webhook_deliveries(id),
  reason text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS webhook_outbox_pending_idx ON webhook_outbox(status, available_at);
CREATE INDEX IF NOT EXISTS webhook_deliveries_endpoint_idx ON webhook_deliveries(endpoint_id, id);
CREATE INDEX IF NOT EXISTS webhook_audit_delivery_idx ON webhook_delivery_audit(delivery_id, id);

-- Compatibilidad explícita con ejecuciones repetidas de migración.
INSERT INTO webhook_delivery_audit(delivery_id, from_status, to_status, attempt, reason)
SELECT d.id, NULL, d.status, d.attempt, 'estado inicial'
FROM webhook_deliveries d
WHERE NOT EXISTS (SELECT 1 FROM webhook_delivery_audit a WHERE a.delivery_id = d.id);
