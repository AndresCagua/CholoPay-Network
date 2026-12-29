CREATE TABLE IF NOT EXISTS qr_transition_causation (
    transfer_id UUID NOT NULL REFERENCES transfer_instruction(transfer_id),
    state VARCHAR(40) NOT NULL,
    causation_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (transfer_id, state)
);

CREATE OR REPLACE FUNCTION reject_qr_transition_causation_mutation()
RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'qr transition causation is append-only';
END
$$;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_trigger
        WHERE tgname = 'qr_transition_causation_immutable'
          AND tgrelid = 'qr_transition_causation'::regclass
          AND NOT tgisinternal
    ) THEN
        EXECUTE 'CREATE TRIGGER qr_transition_causation_immutable
            BEFORE UPDATE OR DELETE ON qr_transition_causation
            FOR EACH ROW EXECUTE FUNCTION reject_qr_transition_causation_mutation()';
    END IF;
END
$$;
