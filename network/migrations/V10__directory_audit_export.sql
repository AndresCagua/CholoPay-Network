-- P17: durable audit pagination/export support for the synthetic directory.
CREATE INDEX IF NOT EXISTS directory_key_history_participant_order
  ON directory_key_history(participant_id, occurred_at, history_id);
