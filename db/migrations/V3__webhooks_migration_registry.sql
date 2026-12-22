-- Registro durable de migraciones del laboratorio webhook; no elimina ni reescribe datos.
CREATE TABLE IF NOT EXISTS webhook_schema_migrations (
  version text PRIMARY KEY,
  applied_at timestamptz NOT NULL DEFAULT now(),
  checksum text NOT NULL
);
INSERT INTO webhook_schema_migrations(version, checksum)
VALUES
  ('V1__webhooks_durables.sql', 'schema-p9'),
  ('V2__webhooks_durable_hardening.sql', 'schema-p10')
ON CONFLICT (version) DO NOTHING;
INSERT INTO webhook_schema_migrations(version, checksum)
VALUES ('V3__webhooks_migration_registry.sql', 'schema-p13')
ON CONFLICT (version) DO NOTHING;
