CREATE TABLE qr_interbank_work (
    transfer_id UUID PRIMARY KEY REFERENCES balance_reservation(transfer_id) ON DELETE CASCADE,
    event_id UUID NOT NULL UNIQUE,
    idempotency_key VARCHAR(160) NOT NULL UNIQUE CHECK (length(trim(idempotency_key)) > 0),
    source_participant_id UUID NOT NULL,
    source_account_id UUID NOT NULL REFERENCES ledger_account(id),
    destination_participant_id UUID NOT NULL,
    destination_account_id UUID NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) NOT NULL CHECK (currency = 'USD'),
    protocol_version VARCHAR(32) NOT NULL CHECK (protocol_version = 'p22-qr-v1'),
    payment_fingerprint CHAR(64) NOT NULL CHECK (payment_fingerprint ~ '^[0-9a-f]{64}$'),
    correlation_id UUID NOT NULL,
    reference VARCHAR(160),
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'RECONCILIATION_REQUIRED', 'CAPTURED', 'RELEASED')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    last_error VARCHAR(240),
    central_status VARCHAR(48),
    evidence_reference UUID,
    central_journal_id UUID,
    evidence_hash CHAR(64),
    bank_operation_id UUID,
    bank_journal_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((lease_token IS NULL) = (lease_until IS NULL)),
    CHECK (evidence_hash IS NULL OR evidence_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX qr_interbank_work_due
    ON qr_interbank_work(next_attempt_at, created_at)
    WHERE status = 'PENDING';
CREATE INDEX qr_interbank_work_expired_lease
    ON qr_interbank_work(lease_until)
    WHERE status = 'PENDING' AND lease_token IS NOT NULL;

-- Synthetic local ledger fixtures only; real banks must provision and configure their own clearing account.
DO $$
BEGIN
    IF '${participant_id}' = 'BANCO_COSTA' THEN
        INSERT INTO ledger_account (id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id)
        VALUES ('00000000-0000-4000-8000-000000000004', 'synthetic-qr-interbank-clearing-costa', 'USD', 0, 0, 'BANCO_COSTA')
        ON CONFLICT (id) DO NOTHING;
    ELSIF '${participant_id}' = 'BANCO_SIERRA' THEN
        INSERT INTO ledger_account (id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id)
        VALUES ('00000000-0000-4000-8000-000000000014', 'synthetic-qr-interbank-clearing-sierra', 'USD', 0, 0, 'BANCO_SIERRA')
        ON CONFLICT (id) DO NOTHING;
    ELSIF '${participant_id}' = 'BANCO_ORIENTE' THEN
        INSERT INTO ledger_account (id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id)
        VALUES ('00000000-0000-4000-8000-000000000024', 'synthetic-qr-interbank-clearing-oriente', 'USD', 0, 0, 'BANCO_ORIENTE')
        ON CONFLICT (id) DO NOTHING;
    END IF;
END $$;
