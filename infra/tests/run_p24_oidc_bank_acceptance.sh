#!/usr/bin/env bash
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SUFFIX="$(python3 -c 'import secrets; print(secrets.token_hex(5))')"
NETWORK="p24-bank-${SUFFIX}"
DB="p24-db-${SUFFIX}"
KC="p24-keycloak-${SUFFIX}"
BANK="p24-costa-${SUFFIX}"
SIERRA="p24-sierra-${SUFFIX}"
SIERRA_DB="p24-sierra-db-${SUFFIX}"
PROBE="p24-probe-${SUFFIX}"
IMAGE="p24-bank-core:${SUFFIX}"
NET_IMAGE="p24-network:${SUFFIX}"
NET_DB="p24-network-db-${SUFFIX}"
NET_SERVICE="p24-network-api-${SUFFIX}"
COSTA_QR_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
SIERRA_OWNER_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
SIERRA_ADMIN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
DIRECTORY_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
DIRECTORY_PARTICIPANT_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
NETWORK_ADAPTER_SECRET="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
OPERATOR_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
SUBNET="${P24_BANK_ACCEPTANCE_SUBNET:-10.255.30.0/24}"
DB_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
KC_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
BANK_ADMIN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"

cleanup() {
  local status=$?
  trap - EXIT
  for container in "$PROBE" "$SIERRA" "$BANK" "$KC" "$NET_SERVICE" "$NET_DB" "$SIERRA_DB" "$DB"; do
    if docker container inspect "$container" >/dev/null 2>&1; then docker rm -fv "$container" >/dev/null; fi
  done
  if docker network inspect "$NETWORK" >/dev/null 2>&1; then docker network rm "$NETWORK" >/dev/null; fi
  if docker image inspect "$IMAGE" >/dev/null 2>&1; then docker image rm "$IMAGE" >/dev/null; fi
  if docker image inspect "$NET_IMAGE" >/dev/null 2>&1; then docker image rm "$NET_IMAGE" >/dev/null; fi
  return "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Fail closed on subnet overlap; never alter an existing Docker resource.
python3 - "$SUBNET" <<'PY'
import ipaddress
import subprocess
import sys

try:
    selected = ipaddress.IPv4Network(sys.argv[1])
except ValueError:
    print('Invalid P24_BANK_ACCEPTANCE_SUBNET: expected IPv4 CIDR', file=sys.stderr)
    sys.exit(2)
private = ('10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16')
if not any(selected.subnet_of(ipaddress.IPv4Network(block)) for block in private):
    print(f'Refusing non-RFC1918 Docker subnet: {selected}', file=sys.stderr)
    sys.exit(2)

network_ids = subprocess.check_output(['docker', 'network', 'ls', '-q'], text=True).split()
if network_ids:
    docker_subnets = subprocess.check_output(['docker', 'network', 'inspect', '--format',
        '{{range .IPAM.Config}}{{.Subnet}} {{end}}', *network_ids], text=True).split()
    if any(':' not in block and selected.overlaps(ipaddress.IPv4Network(block)) for block in docker_subnets):
        print(f'Refusing Docker subnet already in use: {selected}', file=sys.stderr)
        sys.exit(2)

routes = subprocess.check_output(['ip', '-4', 'route', 'show'], text=True).splitlines()
for line in routes:
    fields = line.split()
    if not fields or fields[0] == 'default':
        continue
    destination = fields[0] if fields[0][0].isdigit() else fields[1]
    if selected.overlaps(ipaddress.IPv4Network(destination, strict=False)):
        print(f'Refusing subnet routed by host: {selected}', file=sys.stderr)
        sys.exit(2)
PY

docker network create --driver bridge --subnet "$SUBNET" "$NETWORK" >/dev/null
docker build -t "$IMAGE" "$ROOT/bank-core"
docker build --target runtime -t "$NET_IMAGE" "$ROOT/network"
docker run -d --name "$NET_DB" --network "$NETWORK" --network-alias network-db \
  -e POSTGRES_DB=cholopay_network -e POSTGRES_USER=cholopay -e "POSTGRES_PASSWORD=$DB_PASSWORD" postgres:17-alpine >/dev/null
for attempt in $(seq 1 30); do
  if docker exec "$NET_DB" pg_isready -h localhost -U cholopay -d cholopay_network >/dev/null; then break; fi
  if [ "$attempt" -eq 30 ]; then echo 'Network DB readiness timeout' >&2; exit 1; fi
  sleep 1
done
docker run -d --name "$NET_SERVICE" --network "$NETWORK" --network-alias network \
  -e "NETWORK_DB_URL=postgres://cholopay:$DB_PASSWORD@network-db:5432/cholopay_network?sslmode=disable" \
  -e "OPERATOR_CONSOLE_TOKEN=$OPERATOR_TOKEN" -e "DIRECTORY_PORT_TOKEN=$DIRECTORY_TOKEN" \
  -e SETTLEMENT_OPERATOR_FUNDING_ENABLED=true \
  -e "QR_INSTRUCTION_PARTICIPANT_TOKENS={\"00000000-0000-4000-8000-000000000101\":\"$COSTA_QR_TOKEN\"}" \
  -e 'QR_RECEIVER_CLEARING_ACCOUNT_IDS={"00000000-0000-4000-8000-000000000102":"00000000-0000-0000-0000-000000000014"}' \
  -e "DIRECTORY_PARTICIPANT_TOKENS=00000000-0000-4000-8000-000000000101=$DIRECTORY_PARTICIPANT_TOKEN,00000000-0000-4000-8000-000000000102=$DIRECTORY_PARTICIPANT_TOKEN" \
  -e "NETWORK_ADAPTER_SECRET=$NETWORK_ADAPTER_SECRET" \
  -e 'BANK_RECEIVER_CREDIT_URL=http://bank-core/internal/v1/receiver-credits' \
  -e "BANK_RECEIVER_ROUTES=00000000-0000-4000-8000-000000000102=http://bank-core-sierra:8080/internal/v1/receiver-credits|$NETWORK_ADAPTER_SECRET" "$NET_IMAGE" >/dev/null
for attempt in $(seq 1 30); do
  if docker run --rm --network "$NETWORK" curlimages/curl:8.12.1 --max-time 3 -fsS http://network:8080/health/live >/dev/null 2>&1; then break; fi
  if [ "$attempt" -eq 30 ]; then docker logs "$NET_SERVICE"; echo 'Network readiness timeout' >&2; exit 1; fi
  sleep 1
done
docker run -d --name "$DB" --network "$NETWORK" --network-alias costa-db \
  -e POSTGRES_DB=cholopay_costa -e POSTGRES_USER=cholopay -e "POSTGRES_PASSWORD=$DB_PASSWORD" postgres:17-alpine >/dev/null
docker run -d --name "$KC" --network "$NETWORK" --network-alias keycloak \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=p24admin -e "KC_BOOTSTRAP_ADMIN_PASSWORD=$KC_PASSWORD" \
  -e KC_HOSTNAME=http://keycloak:8080 \
  -v "$ROOT/infra/oidc/realm-cholopay-local.json:/opt/keycloak/data/import/realm-cholopay-local.json:ro" \
  quay.io/keycloak/keycloak:26.4.7 start-dev --import-realm >/dev/null

# Gate application start on Keycloak import and bound every readiness request.
for attempt in $(seq 1 90); do
  if docker run --rm --network "$NETWORK" curlimages/curl:8.12.1 --max-time 3 -fsS \
      http://keycloak:8080/realms/cholopay-local/.well-known/openid-configuration >/dev/null 2>&1; then break; fi
  if [ "$attempt" -eq 90 ]; then docker logs "$KC"; echo 'Keycloak discovery readiness timeout' >&2; exit 1; fi
  sleep 2
done

docker run -d --name "$SIERRA_DB" --network "$NETWORK" --network-alias sierra-db \
  -e POSTGRES_DB=cholopay_sierra -e POSTGRES_USER=cholopay -e "POSTGRES_PASSWORD=$DB_PASSWORD" postgres:17-alpine >/dev/null
docker run -d --name "$BANK" --network "$NETWORK" --network-alias bank-core \
  -e DB_URL=jdbc:postgresql://costa-db:5432/cholopay_costa -e DB_USER=cholopay -e "DB_PASSWORD=$DB_PASSWORD" \
  -e PARTICIPANT_ID=BANCO_COSTA -e PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101 \
  -e NETWORK_ID=00000000-0000-4000-8000-000000000201 \
  -e CHOLONET_DIRECTORY_URL=http://network:8080/internal/v1/directory -e "DIRECTORY_PORT_TOKEN=$DIRECTORY_TOKEN" \
  -e "DIRECTORY_PARTICIPANT_TOKEN=$DIRECTORY_PARTICIPANT_TOKEN" \
  -e SERVER_PORT=8080 -e "BANK_API_TOKEN=$BANK_ADMIN" -e "NETWORK_ADAPTER_SECRET=$NETWORK_ADAPTER_SECRET" \
  -e CHOLOPAY_OIDC_ISSUER=http://keycloak:8080/realms/cholopay-local -e CHOLOPAY_OIDC_AUDIENCE=bank-api \
  -e CHOLOPAY_OIDC_JWK_SET_URI=http://keycloak:8080/realms/cholopay-local/protocol/openid-connect/certs \
  -e CHOLOPAY_OIDC_ALLOW_INSECURE_LOCAL=true \
  -e CHOLOPAY_QR_OWNER_ALLOW_INSECURE_LOCAL=true \
  -e QR_PROTOCOL_RESERVATIONS_ENABLED=true \
  -e BANK_QR_INTERBANK_CLEARING_ACCOUNT_ID=00000000-0000-0000-0000-000000000004 \
  -e "QR_OWNER_ROUTES={\"00000000-0000-4000-8000-000000000102\":{\"url\":\"http://bank-core-sierra:8080\",\"token\":\"$SIERRA_OWNER_TOKEN\"}}" \
  -e QR_NETWORK_BASE_URL=http://network:8080 -e "QR_NETWORK_PARTICIPANT_TOKEN=$COSTA_QR_TOKEN" \
  -e CHOLOPAY_SANDBOX_FUNDING_ENABLED=true -e CHOLOPAY_SANDBOX_FUNDING_OPERATOR_TOKEN="$BANK_ADMIN" \
  -e SPRING_PROFILES_ACTIVE=local \
  "$IMAGE" >/dev/null

for attempt in $(seq 1 180); do
  if docker run --rm --network "$NETWORK" curlimages/curl:8.12.1 --max-time 3 -fsS http://bank-core:8080/health/ready >/dev/null 2>&1; then break; fi
  if [ "$attempt" -eq 180 ]; then docker logs "$BANK"; echo 'Costa bank-core readiness timeout' >&2; exit 1; fi
  sleep 2
done

docker run -d --name "$SIERRA" --network "$NETWORK" --network-alias bank-core-sierra \
  -e DB_URL=jdbc:postgresql://sierra-db:5432/cholopay_sierra -e DB_USER=cholopay -e "DB_PASSWORD=$DB_PASSWORD" \
  -e PARTICIPANT_ID=BANCO_SIERRA -e PARTICIPANT_UUID=00000000-0000-4000-8000-000000000102 \
  -e NETWORK_ID=00000000-0000-4000-8000-000000000201 \
  -e CHOLONET_DIRECTORY_URL=http://network:8080/internal/v1/directory -e "DIRECTORY_PORT_TOKEN=$DIRECTORY_TOKEN" \
  -e "DIRECTORY_PARTICIPANT_TOKEN=$DIRECTORY_PARTICIPANT_TOKEN" \
  -e SERVER_PORT=8080 -e "BANK_API_TOKEN=$SIERRA_ADMIN" -e "QR_OWNER_CLAIM_TOKEN=$SIERRA_OWNER_TOKEN" \
  -e "NETWORK_ADAPTER_SECRET=$NETWORK_ADAPTER_SECRET" -e QR_PROTOCOL_RESERVATIONS_ENABLED=true -e BANK_QR_INTERBANK_CLEARING_ACCOUNT_ID=00000000-0000-0000-0000-000000000014 \
  "$IMAGE" >/dev/null
for attempt in $(seq 1 180); do
  if docker run --rm --network "$NETWORK" curlimages/curl:8.12.1 --max-time 3 -fsS http://bank-core-sierra:8080/health/ready >/dev/null 2>&1; then break; fi
  if [ "$attempt" -eq 180 ]; then docker logs "$SIERRA"; echo 'Sierra bank-core readiness timeout' >&2; exit 1; fi
  sleep 2
done

docker run --rm --name "$PROBE" --network "$NETWORK" \
  -v "$ROOT/infra/tests/p24_oidc_bank_acceptance.py:/probe/p24_oidc_bank_acceptance.py:ro" \
  -v "$ROOT/infra/tests/p24_oidc_real_acceptance.py:/probe/p24_oidc_real_acceptance.py:ro" \
  -e P24_TEST_ISSUER=http://keycloak:8080/realms/cholopay-local \
  -e P24_TEST_ADMIN=p24admin -e "P24_TEST_ADMIN_PASSWORD=$KC_PASSWORD" \
  -e P24_TEST_BANK=http://bank-core:8080 -e "P24_TEST_BANK_ADMIN=$BANK_ADMIN" \
  -e "P24_TEST_OPERATOR_TOKEN=$OPERATOR_TOKEN" -e "P24_TEST_COSTA_QR_TOKEN=$COSTA_QR_TOKEN" \
  -e P24_TEST_SIERRA=http://bank-core-sierra:8080 -e "P24_TEST_SIERRA_ADMIN=$SIERRA_ADMIN" \
  python:3.13-alpine python /probe/p24_oidc_bank_acceptance.py

if [ "${P24_RUN_ANDROID_QR:-0}" = 1 ]; then
  P24_ANDROID_LOCAL_QR=1 P24_ANDROID_CAPTURE_UI_ONLY=0 P24_ANDROID_KEYCLOAK_FORM_PROBE=0 \
    P24_ANDROID_DIRECTORY_NETWORK="$NETWORK" P24_ANDROID_DIRECTORY_PORT_TOKEN="$DIRECTORY_TOKEN" \
    P24_ANDROID_DIRECTORY_PARTICIPANT_TOKEN="$DIRECTORY_PARTICIPANT_TOKEN" \
    bash "$ROOT/infra/tests/run_p24_android_wallet_acceptance.sh"
fi
