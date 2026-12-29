CREATE TABLE IF NOT EXISTS qr_terminal_evidence (
  transfer_id UUID PRIMARY KEY REFERENCES transfer_instruction(transfer_id),
  protocol_version VARCHAR(32) NOT NULL CHECK (protocol_version = 'p22-qr-v1'),
  source_participant_id UUID NOT NULL,
  source_account_id UUID NOT NULL,
  payment_fingerprint CHAR(64) NOT NULL CHECK (payment_fingerprint ~ '^[0-9a-f]{64}$'),
  claim_digest CHAR(64) NOT NULL CHECK (claim_digest ~ '^[0-9a-f]{64}$'),
  instruction_request_hash CHAR(64) NOT NULL CHECK (instruction_request_hash ~ '^[0-9a-f]{64}$'),
  decision VARCHAR(16) NOT NULL CHECK (decision = 'REJECTED'),
  decision_source VARCHAR(32) NOT NULL DEFAULT 'NETWORK_ON_REQUEST' CHECK (decision_source = 'NETWORK_ON_REQUEST'),
  decision_id UUID NOT NULL,
  authorization_reference VARCHAR(256) NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE (decision_id)
);

CREATE OR REPLACE FUNCTION reject_qr_terminal_evidence_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'qr terminal evidence is immutable';
END $$;

DO $$ BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM pg_trigger
    WHERE tgname = 'qr_terminal_evidence_immutable'
      AND tgrelid = 'qr_terminal_evidence'::regclass
      AND NOT tgisinternal
  ) THEN
    EXECUTE 'CREATE TRIGGER qr_terminal_evidence_immutable BEFORE UPDATE OR DELETE ON qr_terminal_evidence FOR EACH ROW EXECUTE FUNCTION reject_qr_terminal_evidence_mutation()';
  END IF;
END $$;
