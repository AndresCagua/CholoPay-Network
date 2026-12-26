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
