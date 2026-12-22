#!/bin/sh
set -eu
: "${COMPOSE_FILE:=infra/compose.yaml}"
: "${BACKUP_DIR:=/tmp/cholopay-p14-backup}"
export COMPOSE_PROFILES=acceptance
rm -rf "$BACKUP_DIR"
mkdir -p "$BACKUP_DIR"
export BACKUP_PATH=/backups/webhook-db.dump

docker compose -f "$COMPOSE_FILE" up -d webhook-db webhook-migrator
docker compose -f "$COMPOSE_FILE" run --rm webhook-migrator
docker compose -f "$COMPOSE_FILE" run --rm -e BACKUP_PATH="$BACKUP_PATH" -v "$BACKUP_DIR:/backups" webhook-backup
cp "$BACKUP_DIR/webhook-db.dump.sha256" "$BACKUP_DIR/original.sha256"
docker compose -f "$COMPOSE_FILE" run --rm -e BACKUP_PATH="$BACKUP_PATH" -e TARGET_DATABASE=webhook_restore_check -v "$BACKUP_DIR:/backups" webhook-restore
cp "$BACKUP_DIR/webhook-db.dump" "$BACKUP_DIR/corrupt.dump"
printf 'corrupt\n' >> "$BACKUP_DIR/corrupt.dump"
if docker compose -f "$COMPOSE_FILE" run --rm -e BACKUP_PATH=/backups/corrupt.dump -v "$BACKUP_DIR:/backups" webhook-restore; then
  echo 'P14 expected corrupt backup rejection' >&2
  exit 1
fi
printf '%s\n' 'P14 WEBHOOK BACKUP RESTORE PASS'
