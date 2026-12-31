-- Local-only receiver/payer clearing float funded from the synthetic pool with balanced journals.
DO $$
DECLARE
    bank_participant VARCHAR(120) := '${participant_id}';
    clearing_account_id UUID;
    clearing_owner_ref VARCHAR(160);
    journal_id UUID;
    transaction_id UUID;
    correlation_id UUID;
    debit_entry_id UUID;
    credit_entry_id UUID;
    opening_amount BIGINT := 100000;
BEGIN
    IF bank_participant = 'BANCO_COSTA' THEN
        clearing_account_id := '00000000-0000-0000-0000-000000000004';
        clearing_owner_ref := 'synthetic-qr-interbank-clearing-costa';
        journal_id := '00000000-0000-4000-8000-000000000104';
        transaction_id := '00000000-0000-4000-8000-000000000204';
        correlation_id := '00000000-0000-4000-8000-000000000304';
        debit_entry_id := '00000000-0000-4000-8000-000000000404';
        credit_entry_id := '00000000-0000-4000-8000-000000000504';
    ELSIF bank_participant = 'BANCO_SIERRA' THEN
        clearing_account_id := '00000000-0000-0000-0000-000000000014';
        clearing_owner_ref := 'synthetic-qr-interbank-clearing-sierra';
        journal_id := '00000000-0000-4000-8000-000000000114';
        transaction_id := '00000000-0000-4000-8000-000000000214';
        correlation_id := '00000000-0000-4000-8000-000000000314';
        debit_entry_id := '00000000-0000-4000-8000-000000000414';
        credit_entry_id := '00000000-0000-4000-8000-000000000514';
    ELSIF bank_participant = 'BANCO_ORIENTE' THEN
        clearing_account_id := '00000000-0000-0000-0000-000000000024';
        clearing_owner_ref := 'synthetic-qr-interbank-clearing-oriente';
        journal_id := '00000000-0000-4000-8000-000000000124';
        transaction_id := '00000000-0000-4000-8000-000000000224';
        correlation_id := '00000000-0000-4000-8000-000000000324';
        debit_entry_id := '00000000-0000-4000-8000-000000000424';
        credit_entry_id := '00000000-0000-4000-8000-000000000524';
    ELSE
        RETURN;
    END IF;

    INSERT INTO ledger_account (id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id, customer_id)
    VALUES (clearing_account_id, clearing_owner_ref, 'USD', 0, 0, bank_participant, NULL)
    ON CONFLICT (id) DO NOTHING;

    IF NOT EXISTS (
        SELECT 1 FROM ledger_account
        WHERE id = clearing_account_id AND owner_ref = clearing_owner_ref AND currency = 'USD'
          AND participant_id = bank_participant AND customer_id IS NULL
    ) THEN
        RAISE EXCEPTION 'QR interbank clearing account is not owned by %', bank_participant;
    END IF;

    UPDATE ledger_account
    SET posted_balance_minor = posted_balance_minor - opening_amount
    WHERE id = '00000000-0000-4000-8000-000000000025'
      AND owner_ref = 'system:sandbox-funding-pool' AND currency = 'USD'
      AND participant_id = bank_participant AND customer_id IS NULL
      AND posted_balance_minor - reserved_balance_minor >= opening_amount;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'sandbox funding pool cannot fund QR clearing for %', bank_participant;
    END IF;

    UPDATE ledger_account
    SET posted_balance_minor = posted_balance_minor + opening_amount
    WHERE id = clearing_account_id AND owner_ref = clearing_owner_ref AND currency = 'USD'
      AND participant_id = bank_participant AND customer_id IS NULL;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'QR interbank clearing account is missing for %', bank_participant;
    END IF;

    INSERT INTO journal (id, transaction_id, idempotency_key, correlation_id)
    VALUES (journal_id, transaction_id, 'qr-interbank-clearing-opening-v1:' || bank_participant, correlation_id);
    INSERT INTO journal_entry (id, journal_id, account_id, amount_minor, direction, currency)
    VALUES (debit_entry_id, journal_id, '00000000-0000-4000-8000-000000000025', opening_amount, 'DEBIT', 'USD'),
           (credit_entry_id, journal_id, clearing_account_id, opening_amount, 'CREDIT', 'USD');
END $$;