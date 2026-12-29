package settlement

import (
	"context"
	"database/sql"
	"fmt"
)

func Migrate(ctx context.Context, db *sql.DB) error {
	statements := []string{
		`CREATE TABLE IF NOT EXISTS settlement_account (participant_id UUID PRIMARY KEY, balance_minor BIGINT NOT NULL CHECK (balance_minor >= 0), currency CHAR(3) NOT NULL CHECK (currency = 'USD'), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`,
		`CREATE TABLE IF NOT EXISTS settlement_funding_operation (operation_id UUID PRIMARY KEY, participant_id UUID NOT NULL REFERENCES settlement_account(participant_id), idempotency_key VARCHAR(160) NOT NULL UNIQUE, request_hash CHAR(64) NOT NULL, amount_minor BIGINT NOT NULL CHECK (amount_minor >= 0), currency CHAR(3) NOT NULL CHECK (currency = 'USD'), reason VARCHAR(256) NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`,
		`CREATE TABLE IF NOT EXISTS settlement_funding_journal (journal_id UUID PRIMARY KEY, operation_id UUID NOT NULL UNIQUE REFERENCES settlement_funding_operation(operation_id), participant_id UUID NOT NULL REFERENCES settlement_account(participant_id), amount_minor BIGINT NOT NULL CHECK (amount_minor > 0), currency CHAR(3) NOT NULL CHECK (currency = 'USD'), reason VARCHAR(256) NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`,
		`CREATE TABLE IF NOT EXISTS settlement_funding_entry (entry_id UUID PRIMARY KEY, journal_id UUID NOT NULL REFERENCES settlement_funding_journal(journal_id), account_ref VARCHAR(128) NOT NULL, participant_id UUID REFERENCES settlement_account(participant_id), amount_minor BIGINT NOT NULL CHECK (amount_minor > 0), direction VARCHAR(6) NOT NULL CHECK (direction IN ('DEBIT','CREDIT')), currency CHAR(3) NOT NULL CHECK (currency = 'USD'), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`,
		`CREATE TABLE IF NOT EXISTS settlement_journal (journal_id UUID PRIMARY KEY, transfer_id UUID NOT NULL UNIQUE, idempotency_key VARCHAR(160) NOT NULL UNIQUE, request_hash CHAR(64) NOT NULL, source_participant_id UUID NOT NULL REFERENCES settlement_account(participant_id), destination_participant_id UUID NOT NULL REFERENCES settlement_account(participant_id), destination_account_id UUID NOT NULL, clearing_account_id UUID NOT NULL, amount_minor BIGINT NOT NULL CHECK (amount_minor > 0), currency CHAR(3) NOT NULL CHECK (currency = 'USD'), correlation_id UUID NOT NULL, qr_source_account_id UUID, qr_payment_fingerprint CHAR(64), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CHECK (source_participant_id <> destination_participant_id), CHECK (destination_account_id <> clearing_account_id))`,
		`CREATE TABLE IF NOT EXISTS settlement_entry (entry_id UUID PRIMARY KEY, journal_id UUID NOT NULL REFERENCES settlement_journal(journal_id), participant_id UUID NOT NULL REFERENCES settlement_account(participant_id), amount_minor BIGINT NOT NULL CHECK (amount_minor > 0), direction VARCHAR(6) NOT NULL CHECK (direction IN ('DEBIT','CREDIT')), currency CHAR(3) NOT NULL CHECK (currency = 'USD'), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`,
		`CREATE INDEX IF NOT EXISTS settlement_entry_journal ON settlement_entry(journal_id)`,
		`CREATE TABLE IF NOT EXISTS settlement_delivery (delivery_id UUID PRIMARY KEY, transfer_id UUID NOT NULL UNIQUE REFERENCES settlement_journal(transfer_id), receiver_participant_id UUID NOT NULL REFERENCES settlement_account(participant_id), destination_account_id UUID NOT NULL, clearing_account_id UUID NOT NULL, amount_minor BIGINT NOT NULL CHECK (amount_minor > 0), event_id UUID NOT NULL UNIQUE, state VARCHAR(16) NOT NULL CHECK (state IN ('PENDING','APPLIED','FAILED')), attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0), last_event_id UUID, next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, lease_owner UUID, lease_until TIMESTAMPTZ, failure_code VARCHAR(64), failure_detail TEXT, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, applied_at TIMESTAMPTZ, CHECK (destination_account_id <> clearing_account_id))`,
		`CREATE TABLE IF NOT EXISTS qr_capture_evidence (transfer_id UUID PRIMARY KEY REFERENCES transfer_instruction(transfer_id), protocol_version VARCHAR(32) NOT NULL CHECK (protocol_version = 'p22-qr-v1'), source_participant_id UUID NOT NULL, source_account_id UUID NOT NULL, destination_participant_id UUID NOT NULL, destination_account_id UUID NOT NULL, clearing_account_id UUID NOT NULL, amount_minor BIGINT NOT NULL CHECK (amount_minor > 0), currency CHAR(3) NOT NULL CHECK (currency = 'USD'), payment_fingerprint CHAR(64) NOT NULL CHECK (payment_fingerprint ~ '^[0-9a-f]{64}$'), claim_digest CHAR(64) NOT NULL CHECK (claim_digest ~ '^[0-9a-f]{64}$'), instruction_request_hash CHAR(64) NOT NULL CHECK (instruction_request_hash ~ '^[0-9a-f]{64}$'), correlation_id UUID NOT NULL, reservation_id UUID NOT NULL, payer_bank_journal_id UUID NOT NULL, capture_id UUID NOT NULL UNIQUE, state VARCHAR(32) NOT NULL CHECK (state = 'CAPTURE_COMMITTED'), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CHECK (destination_account_id <> clearing_account_id))`,
		`CREATE TABLE IF NOT EXISTS settlement_operator_action (action_id UUID PRIMARY KEY, action_type VARCHAR(64) NOT NULL, delivery_id UUID NOT NULL REFERENCES settlement_delivery(delivery_id), transfer_id UUID NOT NULL, event_id UUID NOT NULL, previous_state VARCHAR(16) NOT NULL, previous_failure_code VARCHAR(64), resulting_state VARCHAR(16) NOT NULL, occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`,
		`CREATE INDEX IF NOT EXISTS settlement_operator_action_delivery ON settlement_operator_action(delivery_id, occurred_at, action_id)`,
		`CREATE UNIQUE INDEX IF NOT EXISTS settlement_delivery_event ON settlement_delivery(last_event_id) WHERE last_event_id IS NOT NULL`,
		`CREATE TABLE IF NOT EXISTS reconciliation_run (run_id UUID PRIMARY KEY, started_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, completed_at TIMESTAMPTZ, difference_count INTEGER NOT NULL DEFAULT 0 CHECK (difference_count >= 0))`,
		`CREATE TABLE IF NOT EXISTS reconciliation_difference (difference_id UUID PRIMARY KEY, run_id UUID NOT NULL REFERENCES reconciliation_run(run_id), transfer_id UUID, delivery_id UUID, code VARCHAR(64) NOT NULL, detail TEXT NOT NULL, observed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`,
		`CREATE INDEX IF NOT EXISTS reconciliation_difference_run ON reconciliation_difference(run_id)`,
		`CREATE INDEX IF NOT EXISTS reconciliation_run_started_order ON reconciliation_run(started_at DESC, run_id DESC)`,
		`CREATE INDEX IF NOT EXISTS reconciliation_difference_run_order ON reconciliation_difference(run_id, observed_at, difference_id)`,
	}
	for _, q := range statements {
		if _, err := db.ExecContext(ctx, q); err != nil {
			return fmt.Errorf("settlement migration: %w", err)
		}
	}
	// Keep upgrades from the preceding delivery slice non-destructive.
	for _, q := range []string{
		`ALTER TABLE settlement_account ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`,
		`ALTER TABLE settlement_journal ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`,
		`ALTER TABLE settlement_account ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`,
		`ALTER TABLE settlement_journal ADD COLUMN IF NOT EXISTS destination_account_id UUID`,
		`ALTER TABLE settlement_journal ADD COLUMN IF NOT EXISTS clearing_account_id UUID`,
		`ALTER TABLE settlement_journal ADD COLUMN IF NOT EXISTS qr_source_account_id UUID`,
		`ALTER TABLE settlement_journal ADD COLUMN IF NOT EXISTS qr_payment_fingerprint CHAR(64)`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS destination_account_id UUID`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS clearing_account_id UUID`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS amount_minor BIGINT`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS event_id UUID`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS lease_owner UUID`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS lease_until TIMESTAMPTZ`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS failure_code VARCHAR(64)`,
		`ALTER TABLE settlement_delivery ADD COLUMN IF NOT EXISTS failure_detail TEXT`,
		`UPDATE settlement_journal SET destination_account_id=destination_participant_id WHERE destination_account_id IS NULL`,
		`UPDATE settlement_journal SET clearing_account_id=source_participant_id WHERE clearing_account_id IS NULL`,
		`UPDATE settlement_journal j SET qr_source_account_id=b.source_account_id,qr_payment_fingerprint=b.request_payload->>'payment_fingerprint' FROM qr_source_binding b WHERE j.transfer_id=b.transfer_id AND j.qr_source_account_id IS NULL AND j.qr_payment_fingerprint IS NULL AND j.source_participant_id=b.source_participant_id AND b.request_payload->>'idempotency_key'=b.idempotency_key AND b.request_payload->>'source_account_id'=b.source_account_id::text AND b.request_payload->>'transfer_id'=b.transfer_id::text AND b.request_payload->>'source_participant_id'=b.source_participant_id::text AND j.destination_participant_id::text=b.request_payload->>'destination_participant_id' AND j.destination_account_id::text=b.request_payload->>'destination_account_id' AND j.clearing_account_id::text=b.request_payload->>'clearing_account_id' AND j.amount_minor::text=b.request_payload->>'amount_minor' AND j.currency::text=b.request_payload->>'currency' AND j.correlation_id::text=b.request_payload->>'correlation_id' AND b.request_payload->>'protocol_version'='p22-qr-v1' AND b.request_payload->>'payment_fingerprint' ~ '^[0-9a-f]{64}$'`,
		`UPDATE settlement_delivery d SET destination_account_id=j.destination_account_id,clearing_account_id=j.clearing_account_id,amount_minor=j.amount_minor FROM settlement_journal j WHERE d.transfer_id=j.transfer_id AND (d.destination_account_id IS NULL OR d.clearing_account_id IS NULL OR d.amount_minor IS NULL)`,
		`UPDATE settlement_delivery SET event_id=md5(delivery_id::text)::uuid WHERE event_id IS NULL`,
		`ALTER TABLE settlement_journal ALTER COLUMN destination_account_id SET NOT NULL`,
		`ALTER TABLE settlement_journal ALTER COLUMN clearing_account_id SET NOT NULL`,
		`ALTER TABLE settlement_delivery ALTER COLUMN destination_account_id SET NOT NULL`,
		`ALTER TABLE settlement_delivery ALTER COLUMN clearing_account_id SET NOT NULL`,
		`ALTER TABLE settlement_delivery ALTER COLUMN amount_minor SET NOT NULL`,
		`ALTER TABLE settlement_delivery ALTER COLUMN event_id SET NOT NULL`,
		`ALTER TABLE settlement_journal DROP CONSTRAINT IF EXISTS settlement_journal_delivery_accounts_check`,
		`ALTER TABLE settlement_journal ADD CONSTRAINT settlement_journal_delivery_accounts_check CHECK (destination_account_id <> clearing_account_id)`,
		`ALTER TABLE settlement_delivery DROP CONSTRAINT IF EXISTS settlement_delivery_accounts_check`,
		`ALTER TABLE settlement_delivery ADD CONSTRAINT settlement_delivery_accounts_check CHECK (destination_account_id <> clearing_account_id)`,
		`ALTER TABLE settlement_delivery DROP CONSTRAINT IF EXISTS settlement_delivery_state_check`,
		`ALTER TABLE settlement_delivery ADD CONSTRAINT settlement_delivery_state_check CHECK (state IN ('PENDING','APPLIED','FAILED'))`,
		`CREATE UNIQUE INDEX IF NOT EXISTS settlement_delivery_event_id ON settlement_delivery(event_id)`,
		`CREATE OR REPLACE FUNCTION reject_qr_capture_evidence_mutation() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'qr capture evidence is immutable'; END $$`,
		`DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname='qr_capture_evidence_immutable' AND tgrelid='qr_capture_evidence'::regclass AND NOT tgisinternal) THEN EXECUTE 'CREATE TRIGGER qr_capture_evidence_immutable BEFORE UPDATE OR DELETE ON qr_capture_evidence FOR EACH ROW EXECUTE FUNCTION reject_qr_capture_evidence_mutation()'; END IF; END $$`,
	} {
		if _, err := db.ExecContext(ctx, q); err != nil {
			return fmt.Errorf("settlement upgrade: %w", err)
		}
	}
	return nil
}
