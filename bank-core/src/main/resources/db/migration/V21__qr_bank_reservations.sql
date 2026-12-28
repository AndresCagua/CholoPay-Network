ALTER TABLE balance_reservation
    ADD COLUMN protocol_version VARCHAR(32),
    ADD COLUMN source_participant_id UUID,
    ADD COLUMN payment_fingerprint CHAR(64);

ALTER TABLE balance_reservation
    ADD CONSTRAINT balance_reservation_payment_fingerprint_format
        CHECK (payment_fingerprint IS NULL OR payment_fingerprint ~ '^[0-9a-f]{64}$');

CREATE TABLE qr_reservation_operation (
    id UUID PRIMARY KEY,
    transfer_id UUID NOT NULL REFERENCES balance_reservation(transfer_id) ON DELETE CASCADE,
    reservation_id UUID NOT NULL REFERENCES balance_reservation(id) ON DELETE CASCADE,
    customer_id UUID NOT NULL REFERENCES public_customer(id) ON DELETE CASCADE,
    source_participant_id UUID NOT NULL,
    operation_type VARCHAR(16) NOT NULL CHECK (operation_type IN ('RESERVE', 'CAPTURE', 'RELEASE')),
    idempotency_key VARCHAR(160) NOT NULL CHECK (length(trim(idempotency_key)) > 0),
    request_hash CHAR(64) NOT NULL CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    result_status VARCHAR(12) NOT NULL CHECK (result_status IN ('ACTIVE', 'CAPTURED', 'RELEASED')),
    evidence_kind VARCHAR(64),
    evidence_reference UUID,
    evidence_hash CHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT qr_reservation_operation_result_matches_type CHECK (
        (operation_type = 'RESERVE' AND result_status = 'ACTIVE'
            AND evidence_kind IS NULL AND evidence_reference IS NULL AND evidence_hash IS NULL)
        OR (operation_type = 'CAPTURE' AND result_status = 'CAPTURED'
            AND evidence_kind IS NOT NULL AND evidence_reference IS NOT NULL AND evidence_hash IS NOT NULL AND evidence_hash ~ '^[0-9a-f]{64}$')
        OR (operation_type = 'RELEASE' AND result_status = 'RELEASED'
            AND evidence_kind IS NOT NULL AND evidence_reference IS NOT NULL AND evidence_hash IS NOT NULL AND evidence_hash ~ '^[0-9a-f]{64}$')
    )
);

CREATE UNIQUE INDEX qr_reservation_operation_transfer_type
    ON qr_reservation_operation(transfer_id, operation_type);
CREATE UNIQUE INDEX qr_reservation_operation_customer_key
    ON qr_reservation_operation(customer_id, source_participant_id, operation_type, idempotency_key);
CREATE INDEX qr_reservation_operation_reservation_created
    ON qr_reservation_operation(reservation_id, created_at);
