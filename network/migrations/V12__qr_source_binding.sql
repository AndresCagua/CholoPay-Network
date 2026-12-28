-- Staged participant claim only; this table does not create an instruction or authorize settlement.
ALTER TABLE settlement_journal ADD COLUMN IF NOT EXISTS qr_source_account_id UUID;
ALTER TABLE settlement_journal ADD COLUMN IF NOT EXISTS qr_payment_fingerprint CHAR(64);
CREATE TABLE IF NOT EXISTS qr_source_binding (
  transfer_id UUID PRIMARY KEY,
  idempotency_key VARCHAR(160) NOT NULL UNIQUE,
  source_participant_id UUID NOT NULL,
  source_account_id UUID NOT NULL,
  request_digest CHAR(64) NOT NULL,
  request_payload JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
UPDATE settlement_journal j
SET qr_source_account_id = b.source_account_id,
    qr_payment_fingerprint = b.request_payload->>'payment_fingerprint'
FROM qr_source_binding b
WHERE j.transfer_id = b.transfer_id
  AND j.qr_source_account_id IS NULL
  AND j.qr_payment_fingerprint IS NULL
  AND j.source_participant_id = b.source_participant_id
  AND b.request_payload->>'idempotency_key' = b.idempotency_key
  AND b.request_payload->>'source_account_id' = b.source_account_id::text
  AND b.request_payload->>'transfer_id' = b.transfer_id::text
  AND b.request_payload->>'source_participant_id' = b.source_participant_id::text
  AND j.destination_participant_id::text = b.request_payload->>'destination_participant_id'
  AND j.destination_account_id::text = b.request_payload->>'destination_account_id'
  AND j.clearing_account_id::text = b.request_payload->>'clearing_account_id'
  AND j.amount_minor::text = b.request_payload->>'amount_minor'
  AND j.currency::text = b.request_payload->>'currency'
  AND j.correlation_id::text = b.request_payload->>'correlation_id'
  AND b.request_payload->>'protocol_version' = 'p22-qr-v1'
  AND b.request_payload->>'payment_fingerprint' ~ '^[0-9a-f]{64}$';
