-- Endurecimiento repetible para instalaciones P9 existentes; nunca elimina datos.
CREATE TABLE IF NOT EXISTS webhook_replayed_signatures (
  endpoint_id text NOT NULL REFERENCES webhook_endpoints(id) ON DELETE CASCADE,
  replay_key text NOT NULL,
  accepted_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (endpoint_id, replay_key)
);
CREATE INDEX IF NOT EXISTS webhook_replay_endpoint_idx ON webhook_replayed_signatures(endpoint_id, accepted_at);
ALTER TABLE webhook_outbox ADD COLUMN IF NOT EXISTS lease_token text;
CREATE INDEX IF NOT EXISTS webhook_outbox_lease_idx ON webhook_outbox(status, locked_at, locked_by, lease_token);

-- Repara auditoría ausente sin duplicar eventos históricos.
INSERT INTO webhook_delivery_audit(delivery_id, from_status, to_status, attempt, reason)
SELECT d.id, NULL, d.status, d.attempt, 'reconciliación de migración P10'
FROM webhook_deliveries d
WHERE NOT EXISTS (SELECT 1 FROM webhook_delivery_audit a WHERE a.delivery_id = d.id);
