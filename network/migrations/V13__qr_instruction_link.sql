-- Materialize an authenticated source claim as a distinct QR instruction link.
-- The link is append-only and does not change legacy transfer hashes or envelopes.
CREATE TABLE IF NOT EXISTS qr_instruction_link (
  transfer_id UUID PRIMARY KEY REFERENCES transfer_instruction(transfer_id),
  protocol_version VARCHAR(32) NOT NULL CHECK (protocol_version = 'p22-qr-v1'),
  source_participant_id UUID NOT NULL,
  source_account_id UUID NOT NULL,
  payment_fingerprint VARCHAR(64) NOT NULL CHECK (payment_fingerprint ~ '^[0-9a-f]{64}$'),
  claim_digest VARCHAR(64) NOT NULL CHECK (claim_digest ~ '^[0-9a-f]{64}$'),
  created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE OR REPLACE FUNCTION reject_qr_instruction_link_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'qr instruction link is immutable';
END;
$$;
DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM pg_trigger
    WHERE tgname = 'qr_instruction_link_immutable'
      AND tgrelid = 'qr_instruction_link'::regclass
      AND NOT tgisinternal
  ) THEN
    EXECUTE 'CREATE TRIGGER qr_instruction_link_immutable BEFORE UPDATE OR DELETE ON qr_instruction_link FOR EACH ROW EXECUTE FUNCTION reject_qr_instruction_link_mutation()';
  END IF;
END;
$$;
