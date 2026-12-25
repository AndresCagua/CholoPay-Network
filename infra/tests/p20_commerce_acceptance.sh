#!/bin/sh
set -eu
project=${COMPOSE_PROJECT_NAME:-cholopay-p20}
compose="docker compose -p $project -f commerce/compose.yaml"
curl="docker run --rm --network ${project}_default curlimages/curl:8.10.1"
token=${COMMERCE_READ_TOKEN:?set COMMERCE_READ_TOKEN}
cleanup(){ $compose down -v --remove-orphans >/dev/null 2>&1 || true; }; trap cleanup EXIT
$compose up -d --build commerce-db commerce-migrator commerce
ready=0
for _ in $(seq 1 40); do
  if $curl -fsS http://commerce:8081/health/ready >/dev/null 2>&1; then ready=1; break; fi
  sleep 1
done
test "$ready" -eq 1
checkout_cart=$($curl -fsS -X POST http://commerce:8081/v1/carts | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
$curl -fsS -X POST -H 'Content-Type: application/json' -d '{"sku":"demo-mug","quantity":1}' "http://commerce:8081/v1/carts/$checkout_cart/items" >/dev/null
create=$($curl -fsS -H 'Content-Type: application/json' -H 'Idempotency-Key: p20-durable-checkout' -d '{"cart_id":"'"$checkout_cart"'"}' http://commerce:8081/v1/checkout)
checkout=$(printf '%s' "$create" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
order=$(printf '%s' "$create" | python3 -c 'import json,sys; print(json.load(sys.stdin)["order"]["id"])')
# Build an order through a separate cart and validate a real page/export.
cart=$($curl -fsS -X POST http://commerce:8081/v1/carts | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
$curl -fsS -X POST -H 'Content-Type: application/json' -d '{"sku":"demo-coffee","quantity":1}' "http://commerce:8081/v1/carts/$cart/items" >/dev/null
$curl -fsS -X POST -H 'Content-Type: application/json' -H 'Idempotency-Key: p20-order-page' -d '{"cart_id":"'"$cart"'"}' http://commerce:8081/v1/orders >/dev/null
unauthorized=$($curl -sS -o /dev/null -w '%{http_code}' http://commerce:8081/v1/orders)
test "$unauthorized" = 401
invalid=$($curl -sS -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $token" 'http://commerce:8081/v1/orders?limit=101')
test "$invalid" = 400
page=$($curl -fsS -H "Authorization: Bearer $token" 'http://commerce:8081/v1/orders?limit=1&offset=0')
printf '%s' "$page" | python3 -c 'import json,sys; p=json.load(sys.stdin); assert len(p["items"])==1 and p["has_more"] and p["next_offset"]==1'
next=$($curl -fsS -H "Authorization: Bearer $token" 'http://commerce:8081/v1/orders?limit=1&offset=1')
printf '%s' "$next" | python3 -c 'import json,sys; p=json.load(sys.stdin); assert len(p["items"])==1 and not p["has_more"]'
csv=$($curl -fsS -H "Authorization: Bearer $token" http://commerce:8081/v1/orders/export)
printf '%s' "$csv" | grep -q "$order"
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
replay=$($curl -fsS -H 'Content-Type: application/json' -H 'Idempotency-Key: p20-durable-checkout' -d '{"cart_id":"'"$checkout_cart"'"}' http://commerce:8081/v1/checkout)
printf '%s' "$replay" | python3 -c 'import json,sys; o=json.load(sys.stdin); assert o["id"]=="'"$checkout"'" and o["payment_status"]=="pending"'
inventory=$($curl -fsS http://commerce:8081/v1/inventory)
printf '%s' "$inventory" | python3 -c 'import json,sys; assert json.load(sys.stdin)["items"]["demo-mug"] == 4'
if docker run --rm --network ${project}_default -e PGPASSWORD="$COMMERCE_DB_MIGRATOR_PASSWORD" postgres:17-alpine psql -h commerce-db -U commerce_app -d commerce -v ON_ERROR_STOP=1 -c 'CREATE TABLE forbidden_runtime_ddl(id integer)' >/dev/null 2>&1; then
  echo 'runtime DB role unexpectedly has DDL privileges' >&2
  exit 1
fi
metrics=$($curl -fsS http://commerce:8081/metrics)
echo "$metrics" | grep -q 'commerce-sandbox'
printf '%s\n' 'P20 CHECKOUT DURABLE PASS' 'P20 PAGINATION PASS' 'P20 AUTHORIZATION PASS' 'P20 EXPORT PASS' 'P20 OUTAGE PASS' 'P20 OBSERVABILITY PASS'
