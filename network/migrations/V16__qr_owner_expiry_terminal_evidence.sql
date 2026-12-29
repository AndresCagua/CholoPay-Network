ALTER TABLE qr_terminal_evidence
    DROP CONSTRAINT IF EXISTS qr_terminal_evidence_decision_source_check;

ALTER TABLE qr_terminal_evidence
    ADD CONSTRAINT qr_terminal_evidence_decision_source_check
        CHECK (decision_source IN ('NETWORK_ON_REQUEST', 'QR_OWNER_EXPIRY'));
