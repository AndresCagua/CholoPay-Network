CREATE TABLE IF NOT EXISTS disputes_state (
  singleton SMALLINT PRIMARY KEY CHECK (singleton = 1),
  state JSONB NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
GRANT CONNECT ON DATABASE disputes TO disputes_app;
GRANT USAGE ON SCHEMA public TO disputes_app;
GRANT SELECT, INSERT, UPDATE ON disputes_state TO disputes_app;
