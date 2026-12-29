ALTER TABLE qr_reservation_operation
    ADD COLUMN central_status VARCHAR(32),
    ADD COLUMN central_journal_id UUID,
    ADD COLUMN bank_journal_id UUID REFERENCES journal(id),
    ADD COLUMN clearing_account_id UUID REFERENCES ledger_account(id);

ALTER TABLE qr_reservation_operation
    ADD CONSTRAINT qr_reservation_operation_central_evidence CHECK (
        (operation_type = 'RESERVE' AND central_status IS NULL AND central_journal_id IS NULL AND bank_journal_id IS NULL AND clearing_account_id IS NULL)
        OR (operation_type = 'CAPTURE' AND central_status = 'SETTLED_JOURNAL_COMMITTED' AND central_journal_id IS NOT NULL AND bank_journal_id IS NOT NULL AND clearing_account_id IS NOT NULL)
        OR (operation_type = 'RELEASE' AND central_status = 'REJECTED_TERMINAL_EVIDENCE' AND central_journal_id IS NULL AND bank_journal_id IS NULL AND clearing_account_id IS NULL)
    );

CREATE INDEX qr_reservation_operation_central_journal ON qr_reservation_operation(central_journal_id);
