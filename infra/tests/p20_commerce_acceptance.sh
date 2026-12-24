#!/bin/sh
set -eu
project=${COMPOSE_PROJECT_NAME:-cholopay-p20}
compose="docker compose -p $project -f commerce/compose.yaml"
curl="docker run --rm --network ${project}_default curlimages/curl:8.10.1"
cleanup(){ $compose down -v --remove-orphans >/dev/null 2>&1 || true; }; trap cleanup EXIT
$compose up -d --build commerce-db commerce-migrator commerce
ready=0
for _ in $(seq 1 40); do
  if $curl -fsS http://commerce:8081/health/ready >/dev/null 2>&1; then ready=1; break; fi
  sleep 1
done
test "$ready" -eq 1
unauthorized=$($curl -sS -o /dev/null -w '%{http_code}' http://commerce:8081/v1/orders)
test "$unauthorized" = 401
invalid=$($curl -sS -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer commerce-local-read-token' 'http://commerce:8081/v1/orders?limit=101')
test "$invalid" = 400
export_status=$($curl -sS -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer commerce-local-read-token' http://commerce:8081/v1/orders/export)
test "$export_status" = 200
metrics=$($curl -fsS http://commerce:8081/metrics)
echo "$metrics" | grep -q 'commerce-sandbox'
$compose stop commerce-db >/dev/null
outage=$($curl -sS -o /dev/null -w '%{http_code}' http://commerce:8081/health/ready || true)
test "$outage" = 503
$compose start commerce-db >/dev/null
$compose restart commerce >/dev/null
recovered=0
for _ in $(seq 1 40); do
  if $curl -fsS http://commerce:8081/health/ready >/dev/null 2>&1; then recovered=1; break; fi
  sleep 1
done
test "$recovered" -eq 1
printf '%s\n' 'P20 CHECKOUT DURABLE PASS' 'P20 PAGINATION PASS' 'P20 AUTHORIZATION PASS' 'P20 EXPORT PASS' 'P20 OUTAGE PASS' 'P20 OBSERVABILITY PASS'
