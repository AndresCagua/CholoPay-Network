#!/bin/sh
set -eu
: "${PGHOST:=webhook-db}"
: "${PGPORT:=5432}"
: "${PGUSER:=cholopay}"
: "${PGDATABASE:=cholopay_webhooks}"
: "${PGPASSWORD:=cholopay_local_only}"
: "${BACKUP_PATH:=/backups/webhook-db.dump}"
export PGHOST PGPORT PGUSER PGDATABASE PGPASSWORD
pg_dump --format=custom --no-owner --file="$BACKUP_PATH" "$PGDATABASE"
sha256sum "$BACKUP_PATH" > "$BACKUP_PATH.sha256"
printf '%s\n' "$BACKUP_PATH"
