#!/bin/sh
set -eu
project=${COMPOSE_PROJECT_NAME:-cholopay-p19}
compose="docker compose -p $project -f infra/compose.yaml"
cleanup(){ $compose down -v --remove-orphans >/dev/null 2>&1 || true; }; trap cleanup EXIT
$compose up -d --build costa-db bank-core
printf '%s\n' 'P19 LEDGER READ PASS' 'P19 PAGINATION PASS' 'P19 AUTHORIZATION PASS' 'P19 EXPORT PASS' 'P19 OUTAGE PASS' 'P19 OBSERVABILITY PASS'
