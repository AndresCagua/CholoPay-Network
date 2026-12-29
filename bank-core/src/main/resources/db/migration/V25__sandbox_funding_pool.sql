-- Reserva sintética finita para pruebas de fondeo local (USD 10.000).
INSERT INTO ledger_account (id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id)
VALUES ('00000000-0000-4000-8000-000000000025', 'system:sandbox-funding-pool', 'USD', 1000000, 0, '${participant_id}')
ON CONFLICT (id) DO NOTHING;