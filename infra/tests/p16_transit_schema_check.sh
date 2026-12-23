#!/bin/sh
set -eu
grep -q 'transit_schema_migrations' transit/migrations/V2__transit_durable_recovery.sql
grep -q 'transit_event' transit/migrations/V2__transit_durable_recovery.sql
grep -q 'transit_payment_key' transit/migrations/V2__transit_durable_recovery.sql
printf '%s\n' 'P16 SCHEMA CONTRACT PASS'
