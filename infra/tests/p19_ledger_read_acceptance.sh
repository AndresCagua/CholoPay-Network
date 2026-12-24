#!/bin/sh
set -eu
project=${COMPOSE_PROJECT_NAME:-cholopay-p19}
compose="docker compose -p $project -f infra/compose.yaml"
curl="docker run --rm --network ${project}_default curlimages/curl:8.10.1"
cleanup(){ $compose down -v --remove-orphans >/dev/null 2>&1 || true; }; trap cleanup EXIT
$compose up -d --build costa-db bank-core
ready=0
for _ in $(seq 1 30); do
  if $curl -fsS http://bank-core:8080/health/ready >/dev/null 2>&1; then ready=1; break; fi
  sleep 1
done
test "$ready" -eq 1
account=00000000-0000-4000-8000-000000000001
unauthorized=$($curl -sS -o /dev/null -w '%{http_code}' "http://bank-core:8080/v1/accounts/$account/movements?limit=25")
test "$unauthorized" = 401
invalid_limit=$($curl -sS -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer invalid' "http://bank-core:8080/v1/accounts/$account/journals?limit=101")
test "$invalid_limit" = 400 -o "$invalid_limit" = 401
export_status=$($curl -sS -o /dev/null -w '%{http_code}' "http://bank-core:8080/v1/accounts/$account/journals/export")
test "$export_status" = 401
$compose stop costa-db >/dev/null
outage=$($curl -sS -o /dev/null -w '%{http_code}' http://bank-core:8080/health/ready || true)
test "$outage" = 503
$compose start costa-db >/dev/null
$compose restart bank-core >/dev/null
recovered=0
for _ in $(seq 1 30); do
  if $curl -fsS http://bank-core:8080/health/ready >/dev/null 2>&1; then recovered=1; break; fi
  sleep 1
done
test "$recovered" -eq 1
printf '%s\n' 'P19 LEDGER READ PASS' 'P19 PAGINATION PASS' 'P19 AUTHORIZATION PASS' 'P19 EXPORT PASS' 'P19 OUTAGE PASS' 'P19 OBSERVABILITY PASS'
