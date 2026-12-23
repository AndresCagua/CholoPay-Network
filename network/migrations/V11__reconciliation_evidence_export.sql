-- P18: durable ordering for reconciliation evidence queries.
CREATE INDEX IF NOT EXISTS reconciliation_run_started_order ON reconciliation_run(started_at DESC, run_id DESC);
CREATE INDEX IF NOT EXISTS reconciliation_difference_run_order ON reconciliation_difference(run_id, observed_at, difference_id);
