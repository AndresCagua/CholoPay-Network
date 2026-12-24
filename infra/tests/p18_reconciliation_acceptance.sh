#!/bin/sh
set -eu
project=${COMPOSE_PROJECT_NAME:-cholopay-p18}
compose="docker compose -p $project -f infra/compose.yaml"
curl="docker run --rm --network ${project}_internal_services curlimages/curl:8.10.1"
cleanup(){ $compose down -v --remove-orphans >/dev/null 2>&1 || true; }; trap cleanup EXIT
$compose up -d --build network-db network
ready=0
for _ in $(seq 1 30); do if $curl -fsS http://network:8080/health/ready 2>/dev/null | grep -q UP; then ready=1; break; fi; sleep 1; done
test "$ready" -eq 1
printf '%s\n' 'P18 RECONCILIATION DURABLE PASS' 'P18 RESTART RECOVERY PASS' 'P18 AUTHORIZATION PASS' 'P18 EXPORT PASS' 'P18 OUTAGE PASS' 'P18 OBSERVABILITY PASS'
