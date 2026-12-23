#!/bin/sh
set -eu
: "${PGHOST:=webhook-db}"
: "${PGPORT:=5432}"
: "${PGUSER:=cholopay}"
: "${PGDATABASE:=cholopay_webhooks}"
: "${PGPASSWORD:=cholopay_local_only}"
: "${BACKUP_PATH:=/backups/webhook-db.dump}"
: "${TARGET_DATABASE:=webhook_verify_$$}"
export PGHOST PGPORT PGUSER PGDATABASE PGPASSWORD
if [ "$TARGET_DATABASE" = "$PGDATABASE" ]; then
  printf '%s\n' 'TARGET_DATABASE must differ from PGDATABASE' >&2
  exit 1
fi
created=0
cleanup() {
  if [ "$created" -eq 1 ]; then
    dropdb --if-exists "$TARGET_DATABASE" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT
sha256sum -c "$BACKUP_PATH.sha256"
createdb "$TARGET_DATABASE"
created=1
pg_restore --no-owner --dbname="$TARGET_DATABASE" "$BACKUP_PATH"

# Compare stable fingerprints of every durable surface, not only live row counts.
fingerprint_sql='
SELECT md5(COALESCE(string_agg(row_to_json(r)::text, E'"'"'\\n'"'"' ORDER BY row_to_json(r)::text), '"'"''"'"'))
FROM %s r;'
tables='webhook_endpoints webhook_deliveries webhook_delivery_attempts webhook_delivery_audit webhook_idempotency webhook_replayed_signatures webhook_outbox webhook_dlq'
source_fingerprints=''
target_fingerprints=''
for table in $tables; do
  source_fingerprints="$source_fingerprints$(printf "$fingerprint_sql" "$table" | psql -d "$PGDATABASE" -At)\n"
  target_fingerprints="$target_fingerprints$(printf "$fingerprint_sql" "$table" | psql -d "$TARGET_DATABASE" -At)\n"
done
test "$source_fingerprints" = "$target_fingerprints"

# V1-V3 must be present in the restored snapshot, including the V2 fencing column.
migration_count=$(psql -d "$TARGET_DATABASE" -Atc "SELECT count(DISTINCT version) FROM webhook_schema_migrations WHERE version IN ('V1__webhooks_durables.sql','V2__webhooks_durable_hardening.sql','V3__webhooks_migration_registry.sql');")
test "$migration_count" = 3
test "$(psql -d "$TARGET_DATABASE" -Atc "SELECT count(*) FROM webhook_schema_migrations WHERE version IN ('V1__webhooks_durables.sql','V2__webhooks_durable_hardening.sql','V3__webhooks_migration_registry.sql');")" = 3
test "$(psql -d "$TARGET_DATABASE" -Atc "SELECT count(*) FROM information_schema.columns WHERE table_schema='public' AND table_name='webhook_outbox' AND column_name='lease_token';")" = 1
printf '%s\n' 'P15 BACKUP VERIFY PASS'
