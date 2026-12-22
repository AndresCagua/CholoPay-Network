#!/bin/sh
set -eu
: "${PGHOST:=webhook-db}"
: "${PGPORT:=5432}"
: "${PGUSER:=cholopay}"
: "${PGDATABASE:=cholopay_webhooks}"
: "${PGPASSWORD:=cholopay_local_only}"
: "${BACKUP_PATH:=/backups/webhook-db.dump}"
export PGHOST PGPORT PGUSER PGDATABASE PGPASSWORD
backup_dir=$(dirname "$BACKUP_PATH")
backup_name=$(basename "$BACKUP_PATH")
temporary_path="$backup_dir/.${backup_name}.tmp.$$"
temporary_checksum="$temporary_path.sha256"
trap 'rm -f "$temporary_path" "$temporary_checksum"' EXIT
pg_dump --format=custom --no-owner --file="$temporary_path" "$PGDATABASE"
sha256sum "$temporary_path" > "$temporary_checksum"
checksum=$(awk '{print $1}' "$temporary_checksum")
printf '%s  %s\n' "$checksum" "$BACKUP_PATH" > "$backup_dir/.${backup_name}.sha256.tmp.$$"
mv "$temporary_path" "$BACKUP_PATH"
mv "$backup_dir/.${backup_name}.sha256.tmp.$$" "$BACKUP_PATH.sha256"
printf '%s\n' "$BACKUP_PATH"
