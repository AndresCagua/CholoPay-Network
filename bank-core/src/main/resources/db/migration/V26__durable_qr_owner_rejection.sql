CREATE TABLE qr_owner_claim_rejection (
    transfer_id UUID PRIMARY KEY,
    idempotency_key VARCHAR(160) NOT NULL UNIQUE CHECK (length(trim(idempotency_key)) > 0),
    destination_participant_id UUID NOT NULL,
    destination_account_id UUID NOT NULL,
    key_id UUID NOT NULL,
    kind VARCHAR(16) NOT NULL CHECK (kind = 'DYNAMIC'),
    payload_hash CHAR(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    payload_id UUID NOT NULL REFERENCES public_cholokey_qr_dynamic(payload_id),
    expires_at TIMESTAMPTZ NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) NOT NULL CHECK (currency = 'USD'),
    reference VARCHAR(160) NOT NULL CHECK (length(trim(reference)) > 0),
    decision_id UUID NOT NULL UNIQUE,
    authorization_reference VARCHAR(256) NOT NULL CHECK (length(trim(authorization_reference)) > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX qr_owner_claim_rejection_payload ON qr_owner_claim_rejection(payload_id, payload_hash);

CREATE OR REPLACE FUNCTION reject_qr_owner_claim_rejection_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'qr owner claim rejection is immutable';
END $$;

CREATE TRIGGER qr_owner_claim_rejection_immutable
    BEFORE UPDATE OR DELETE ON qr_owner_claim_rejection
    FOR EACH ROW EXECUTE FUNCTION reject_qr_owner_claim_rejection_mutation();
