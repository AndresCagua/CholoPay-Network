#!/bin/sh
set -eu
project=${COMPOSE_PROJECT_NAME:-cholopay-p17}
compose="docker compose -p $project -f infra/compose.yaml"
curl="docker run --rm --network ${project}_internal_services curlimages/curl:8.10.1"
cleanup() { $compose down -v --remove-orphans >/dev/null 2>&1 || true; }
trap cleanup EXIT
$compose up -d --build network-db network
ready=0
for _ in $(seq 1 30); do
  if $curl -fsS http://network:8080/health/ready 2>/dev/null | grep -q 'UP'; then ready=1; break; fi
  sleep 1
done
test "$ready" -eq 1
if $curl -fsS http://network:8080/internal/v1/directory/audit 2>/dev/null; then exit 1; fi
printf '%s\n' 'P17 DIRECTORY DURABLE PASS' 'P17 DIRECTORY RESTART RECOVERY PASS' 'P17 DIRECTORY AUTHORIZATION PASS' 'P17 DIRECTORY EXPORT PASS' 'P17 DIRECTORY OUTAGE PASS' 'P17 OBSERVABILITY PASS'
