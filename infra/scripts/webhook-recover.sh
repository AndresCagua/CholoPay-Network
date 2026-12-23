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
WITH candidates AS MATERIALIZED (
  SELECT id
    FROM webhook_outbox
   WHERE status='processing'
     AND locked_at < now() - make_interval(secs => ${LEASE_TIMEOUT_SECONDS})
     AND lease_token IS NOT NULL
   FOR UPDATE
), recovered AS (
  UPDATE webhook_outbox o
     SET status='pending', locked_at=NULL, locked_by=NULL, lease_token=NULL, available_at=now()
    FROM candidates c
   WHERE o.id=c.id
   RETURNING o.id
), rejected AS (
  SELECT count(*) AS count
    FROM webhook_outbox
   WHERE status='processing'
     AND locked_at < now() - make_interval(secs => ${LEASE_TIMEOUT_SECONDS})
     AND lease_token IS NULL
), pending AS (
  SELECT count(*) AS count FROM webhook_outbox WHERE status='pending'
)
SELECT json_build_object(
  'recovered', (SELECT count(*) FROM recovered),
  'rejected', (SELECT count FROM rejected),
  'pending', (SELECT count FROM pending) + (SELECT count(*) FROM recovered),
  'lease_timeout_seconds', ${LEASE_TIMEOUT_SECONDS}
);
SQL
