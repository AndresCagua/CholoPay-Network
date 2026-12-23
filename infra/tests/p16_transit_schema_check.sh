#!/bin/sh
set -eu
schema=transit/migrations/V2__transit_durable_recovery.sql
for table in transit_registration transit_fine transit_obligation transit_payment_intent transit_payment_key transit_event transit_constancia transit_schema_migrations; do
  grep -q "CREATE TABLE IF NOT EXISTS $table" "$schema"
done
for column in 'plate text UNIQUE NOT NULL' 'registration_id text NOT NULL' 'obligation_id text NOT NULL' 'event_id text PRIMARY KEY' 'fingerprint text NOT NULL' 'record jsonb NOT NULL'; do
  grep -q "$column" "$schema"
done
printf '%s\n' 'P16 SCHEMA CONTRACT PASS'
