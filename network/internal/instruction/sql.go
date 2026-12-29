package instruction

import (
	"context"
	"database/sql"
	"fmt"
)

func Migrate(ctx context.Context, db *sql.DB) error {
	const schema = `CREATE TABLE IF NOT EXISTS transfer_instruction (
	  transfer_id UUID PRIMARY KEY,
	  idempotency_key VARCHAR(160) NOT NULL UNIQUE,
	  request_hash CHAR(64) NOT NULL,
	  source_participant_id UUID NOT NULL,
	  destination_participant_id UUID,
	  destination_account_id UUID,
	  clearing_account_id UUID,
	  amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
	  currency CHAR(3) NOT NULL CHECK (currency = 'USD'),
	  state VARCHAR(40) NOT NULL,
	  schema_version INTEGER NOT NULL CHECK (schema_version > 0),
	  correlation_id UUID NOT NULL,
	  causation_id UUID,
	  created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
	  updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
	)`
	if _, err := db.ExecContext(ctx, schema); err != nil {
		return fmt.Errorf("create transfer_instruction: %w", err)
	}
	for _, statement := range []string{
		`ALTER TABLE transfer_instruction ADD COLUMN IF NOT EXISTS destination_account_id UUID`,
		`ALTER TABLE transfer_instruction ADD COLUMN IF NOT EXISTS clearing_account_id UUID`,
		`UPDATE transfer_instruction SET destination_account_id=destination_participant_id WHERE destination_participant_id IS NOT NULL AND destination_account_id IS NULL`,
		`UPDATE transfer_instruction SET clearing_account_id=source_participant_id WHERE destination_participant_id IS NOT NULL AND clearing_account_id IS NULL`,
		`ALTER TABLE transfer_instruction DROP CONSTRAINT IF EXISTS transfer_instruction_delivery_accounts_check`,
	} {
		if _, err := db.ExecContext(ctx, statement); err != nil {
			return fmt.Errorf("upgrade transfer_instruction: %w", err)
		}
	}
	if _, err := db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS qr_transition_causation (
		transfer_id UUID NOT NULL REFERENCES transfer_instruction(transfer_id),
		state VARCHAR(40) NOT NULL,
		causation_id UUID NOT NULL,
		created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
		PRIMARY KEY (transfer_id, state)
	)`); err != nil {
		return fmt.Errorf("create QR transition causation: %w", err)
	}
	if _, err := db.ExecContext(ctx, `CREATE OR REPLACE FUNCTION reject_qr_transition_causation_mutation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'qr transition causation is append-only'; END $$`); err != nil {
		return fmt.Errorf("create QR transition causation immutability function: %w", err)
	}
	if _, err := db.ExecContext(ctx, `DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname='qr_transition_causation_immutable' AND tgrelid='qr_transition_causation'::regclass AND NOT tgisinternal) THEN EXECUTE 'CREATE TRIGGER qr_transition_causation_immutable BEFORE UPDATE OR DELETE ON qr_transition_causation FOR EACH ROW EXECUTE FUNCTION reject_qr_transition_causation_mutation()'; END IF; END $$`); err != nil {
		return fmt.Errorf("create QR transition causation immutability trigger: %w", err)
	}
	if _, err := db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS qr_source_binding (
		transfer_id UUID PRIMARY KEY,
		idempotency_key VARCHAR(160) NOT NULL UNIQUE,
		source_participant_id UUID NOT NULL,
		source_account_id UUID NOT NULL,
		request_digest CHAR(64) NOT NULL,
		request_payload JSONB NOT NULL,
		created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
	)`); err != nil {
		return fmt.Errorf("create qr_source_binding: %w", err)
	}
	if _, err := db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS qr_instruction_link (
		transfer_id UUID PRIMARY KEY REFERENCES transfer_instruction(transfer_id),
		protocol_version VARCHAR(32) NOT NULL CHECK (protocol_version = 'p22-qr-v1'),
		source_participant_id UUID NOT NULL,
		source_account_id UUID NOT NULL,
		payment_fingerprint VARCHAR(64) NOT NULL CHECK (payment_fingerprint ~ '^[0-9a-f]{64}$'),
		claim_digest VARCHAR(64) NOT NULL CHECK (claim_digest ~ '^[0-9a-f]{64}$'),
		created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
	)`); err != nil {
		return fmt.Errorf("create qr_instruction_link: %w", err)
	}
	if _, err := db.ExecContext(ctx, `CREATE TABLE IF NOT EXISTS qr_terminal_evidence (
		transfer_id UUID PRIMARY KEY REFERENCES transfer_instruction(transfer_id),
		protocol_version VARCHAR(32) NOT NULL CHECK (protocol_version = 'p22-qr-v1'),
		source_participant_id UUID NOT NULL,
		source_account_id UUID NOT NULL,
		payment_fingerprint CHAR(64) NOT NULL CHECK (payment_fingerprint ~ '^[0-9a-f]{64}$'),
		claim_digest CHAR(64) NOT NULL CHECK (claim_digest ~ '^[0-9a-f]{64}$'),
		instruction_request_hash CHAR(64) NOT NULL CHECK (instruction_request_hash ~ '^[0-9a-f]{64}$'),
		decision VARCHAR(16) NOT NULL CHECK (decision = 'REJECTED'),
		decision_source VARCHAR(32) NOT NULL DEFAULT 'NETWORK_ON_REQUEST' CHECK (decision_source IN ('NETWORK_ON_REQUEST','QR_OWNER_EXPIRY')),
		decision_id UUID NOT NULL UNIQUE,
		authorization_reference VARCHAR(256) NOT NULL,
		created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
	)`); err != nil {
		return fmt.Errorf("create qr_terminal_evidence: %w", err)
	}
	if _, err := db.ExecContext(ctx, `ALTER TABLE qr_terminal_evidence ADD COLUMN IF NOT EXISTS decision_source VARCHAR(32) NOT NULL DEFAULT 'NETWORK_ON_REQUEST'`); err != nil {
		return fmt.Errorf("upgrade qr terminal evidence decision source: %w", err)
	}
	if _, err := db.ExecContext(ctx, `ALTER TABLE qr_terminal_evidence DROP CONSTRAINT IF EXISTS qr_terminal_evidence_decision_check`); err != nil {
		return fmt.Errorf("drop QR terminal evidence decision constraint: %w", err)
	}
	if _, err := db.ExecContext(ctx, `ALTER TABLE qr_terminal_evidence ADD CONSTRAINT qr_terminal_evidence_decision_check CHECK (decision = 'REJECTED')`); err != nil {
		return fmt.Errorf("add QR terminal evidence decision constraint: %w", err)
	}
	if _, err := db.ExecContext(ctx, `ALTER TABLE qr_terminal_evidence DROP CONSTRAINT IF EXISTS qr_terminal_evidence_decision_source_check`); err != nil {
		return fmt.Errorf("drop QR terminal evidence source constraint: %w", err)
	}
	if _, err := db.ExecContext(ctx, `ALTER TABLE qr_terminal_evidence ADD CONSTRAINT qr_terminal_evidence_decision_source_check CHECK (decision_source IN ('NETWORK_ON_REQUEST','QR_OWNER_EXPIRY'))`); err != nil {
		return fmt.Errorf("add QR terminal evidence source constraint: %w", err)
	}
	if _, err := db.ExecContext(ctx, `CREATE OR REPLACE FUNCTION reject_qr_terminal_evidence_mutation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'qr terminal evidence is immutable'; END $$`); err != nil {
		return fmt.Errorf("create QR terminal evidence immutability function: %w", err)
	}
	if _, err := db.ExecContext(ctx, `DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname='qr_terminal_evidence_immutable' AND tgrelid='qr_terminal_evidence'::regclass AND NOT tgisinternal) THEN EXECUTE 'CREATE TRIGGER qr_terminal_evidence_immutable BEFORE UPDATE OR DELETE ON qr_terminal_evidence FOR EACH ROW EXECUTE FUNCTION reject_qr_terminal_evidence_mutation()'; END IF; END $$`); err != nil {
		return fmt.Errorf("create QR terminal evidence immutability trigger: %w", err)
	}
	if _, err := db.ExecContext(ctx, `CREATE OR REPLACE FUNCTION reject_qr_instruction_link_mutation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'qr instruction link is immutable'; END $$`); err != nil {
		return fmt.Errorf("create QR instruction link immutability function: %w", err)
	}
	if _, err := db.ExecContext(ctx, `DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname='qr_instruction_link_immutable' AND tgrelid='qr_instruction_link'::regclass AND NOT tgisinternal) THEN EXECUTE 'CREATE TRIGGER qr_instruction_link_immutable BEFORE UPDATE OR DELETE ON qr_instruction_link FOR EACH ROW EXECUTE FUNCTION reject_qr_instruction_link_mutation()'; END IF; END $$`); err != nil {
		return fmt.Errorf("create QR instruction link immutability trigger: %w", err)
	}
	_, err := db.ExecContext(ctx, "CREATE INDEX IF NOT EXISTS transfer_instruction_state ON transfer_instruction(state, updated_at)")
	return err
}
