#!/bin/sh
set -eu
: "${PGHOST:=webhook-db}"
: "${PGPORT:=5432}"
: "${PGUSER:=cholopay}"
: "${PGDATABASE:=cholopay_webhooks}"
: "${PGPASSWORD:=cholopay_local_only}"
: "${LEASE_TIMEOUT_SECONDS:=5}"
export PGHOST PGPORT PGUSER PGDATABASE PGPASSWORD
psql -v ON_ERROR_STOP=1 -At <<SQL
WITH recovered AS (
  UPDATE webhook_outbox
     SET status='pending', locked_at=NULL, locked_by=NULL, lease_token=NULL, available_at=now()
   WHERE status='processing'
     AND locked_at < now() - make_interval(secs => ${LEASE_TIMEOUT_SECONDS})
     AND lease_token IS NOT NULL
   RETURNING id
)
SELECT json_build_object('recovered', count(*), 'lease_timeout_seconds', ${LEASE_TIMEOUT_SECONDS}) FROM recovered;
SQL
