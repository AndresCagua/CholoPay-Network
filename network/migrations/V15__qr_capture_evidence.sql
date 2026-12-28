CREATE TABLE IF NOT EXISTS qr_capture_evidence (
  transfer_id UUID PRIMARY KEY REFERENCES transfer_instruction(transfer_id),
  protocol_version VARCHAR(32) NOT NULL CHECK (protocol_version = 'p22-qr-v1'),
  source_participant_id UUID NOT NULL,
  source_account_id UUID NOT NULL,
  destination_participant_id UUID NOT NULL,
  destination_account_id UUID NOT NULL,
  clearing_account_id UUID NOT NULL,
  amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
  currency CHAR(3) NOT NULL CHECK (currency = 'USD'),
  payment_fingerprint CHAR(64) NOT NULL CHECK (payment_fingerprint ~ '^[0-9a-f]{64}$'),
  claim_digest CHAR(64) NOT NULL CHECK (claim_digest ~ '^[0-9a-f]{64}$'),
  instruction_request_hash CHAR(64) NOT NULL CHECK (instruction_request_hash ~ '^[0-9a-f]{64}$'),
  correlation_id UUID NOT NULL,
  reservation_id UUID NOT NULL,
  payer_bank_journal_id UUID NOT NULL,
  capture_id UUID NOT NULL UNIQUE,
  state VARCHAR(32) NOT NULL CHECK (state = 'CAPTURE_COMMITTED'),
  created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CHECK (destination_account_id <> clearing_account_id)
);

CREATE OR REPLACE FUNCTION reject_qr_capture_evidence_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'qr capture evidence is immutable';
END $$;

DO $$ BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM pg_trigger
    WHERE tgname = 'qr_capture_evidence_immutable'
      AND tgrelid = 'qr_capture_evidence'::regclass
      AND NOT tgisinternal
  ) THEN
    EXECUTE 'CREATE TRIGGER qr_capture_evidence_immutable BEFORE UPDATE OR DELETE ON qr_capture_evidence FOR EACH ROW EXECUTE FUNCTION reject_qr_capture_evidence_mutation()';
  END IF;
END $$;
