#!/bin/sh
set -eu
until pg_isready -h disputes-db -U disputes_admin -d disputes; do sleep 1; done
escaped_password=$(printf '%s' "$DISPUTES_DB_APP_PASSWORD" | sed "s/'/''/g")
role_exists=$(psql -h disputes-db -U disputes_admin -d disputes -Atc "SELECT 1 FROM pg_roles WHERE rolname = 'disputes_app'")
if [ "$role_exists" != "1" ]; then
  psql -h disputes-db -U disputes_admin -d disputes -v ON_ERROR_STOP=1 -c "CREATE ROLE disputes_app LOGIN PASSWORD '$escaped_password'"
fi
psql -h disputes-db -U disputes_admin -d disputes -v ON_ERROR_STOP=1 -f /migrations/V1__disputes.sql
