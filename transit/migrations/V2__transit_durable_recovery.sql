-- P16 durable transit schema; synthetic records only.
CREATE TABLE IF NOT EXISTS transit_registration (id text PRIMARY KEY, plate text UNIQUE NOT NULL, record jsonb NOT NULL);
CREATE TABLE IF NOT EXISTS transit_fine (id text PRIMARY KEY, registration_id text NOT NULL, record jsonb NOT NULL);
CREATE TABLE IF NOT EXISTS transit_obligation (id text PRIMARY KEY, registration_id text NOT NULL, record jsonb NOT NULL);
CREATE TABLE IF NOT EXISTS transit_payment_intent (id text PRIMARY KEY, obligation_id text NOT NULL, record jsonb NOT NULL);
CREATE TABLE IF NOT EXISTS transit_payment_key (idempotency_key text PRIMARY KEY, intent_id text NOT NULL, fingerprint text NOT NULL);
CREATE TABLE IF NOT EXISTS transit_event (event_id text PRIMARY KEY, fingerprint text NOT NULL, result jsonb NOT NULL);
CREATE TABLE IF NOT EXISTS transit_constancia (id text PRIMARY KEY, registration_id text, obligation_id text, record jsonb NOT NULL);
CREATE TABLE IF NOT EXISTS transit_schema_migrations (version text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now());
INSERT INTO transit_schema_migrations(version) VALUES ('V2__transit_durable_recovery.sql') ON CONFLICT DO NOTHING;
CREATE INDEX IF NOT EXISTS transit_obligation_registration_idx ON transit_obligation(registration_id);
CREATE INDEX IF NOT EXISTS transit_event_fingerprint_idx ON transit_event(fingerprint);
