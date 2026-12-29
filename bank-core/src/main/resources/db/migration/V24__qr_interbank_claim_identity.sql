-- Durable QR identity fields for the payer-owned interbank work item.
-- V23 is applied history and remains untouched; nullable columns preserve legacy
-- recovery rows while every new QR payment supplies the complete payload identity.
ALTER TABLE qr_interbank_work
    ADD COLUMN qr_kind VARCHAR(16),
    ADD COLUMN qr_payload_hash CHAR(64),
    ADD COLUMN qr_key_id UUID,
    ADD COLUMN qr_payload_id UUID,
    ADD COLUMN qr_expires_at TIMESTAMPTZ,
    ADD COLUMN qr_reference VARCHAR(160);

ALTER TABLE qr_interbank_work
    ADD CONSTRAINT qr_interbank_work_qr_kind_check
        CHECK (qr_kind IS NULL OR qr_kind IN ('STATIC', 'DYNAMIC')),
    ADD CONSTRAINT qr_interbank_work_qr_payload_hash_check
        CHECK (qr_payload_hash IS NULL OR qr_payload_hash ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT qr_interbank_work_qr_identity_check
        CHECK (qr_kind IS NULL OR (qr_payload_hash IS NOT NULL AND
            (qr_kind = 'STATIC' OR (qr_kind = 'DYNAMIC' AND qr_payload_id IS NOT NULL AND qr_expires_at IS NOT NULL AND qr_reference IS NOT NULL))));

CREATE INDEX qr_interbank_work_qr_payload ON qr_interbank_work(qr_payload_hash);
CREATE INDEX qr_interbank_work_qr_key ON qr_interbank_work(qr_key_id);

-- Owner-bank claim ledger. Static payloads may be reused across transfers; dynamic
-- payloads are single-use. Transfer and idempotency identities are immutable.
CREATE TABLE qr_owner_claim (
    transfer_id UUID PRIMARY KEY,
    idempotency_key VARCHAR(160) NOT NULL UNIQUE,
    destination_participant_id UUID NOT NULL,
    destination_account_id UUID NOT NULL,
    key_id UUID NOT NULL,
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('STATIC','DYNAMIC')),
    payload_hash CHAR(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    payload_id UUID,
    expires_at TIMESTAMPTZ,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency VARCHAR(3) NOT NULL CHECK (currency='USD'),
    reference VARCHAR(160),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((kind='STATIC' AND payload_id IS NULL AND expires_at IS NULL AND reference IS NULL)
        OR (kind='DYNAMIC' AND payload_id IS NOT NULL AND expires_at IS NOT NULL AND reference IS NOT NULL))
);
CREATE UNIQUE INDEX qr_owner_claim_dynamic_payload ON qr_owner_claim(payload_hash) WHERE kind='DYNAMIC';
CREATE INDEX qr_owner_claim_key ON qr_owner_claim(key_id);
