#!/usr/bin/env bash
set -Eeuo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SUFFIX="$(python3 -c 'import secrets; print(secrets.token_hex(6))')"
NETWORK="p24-operator-${SUFFIX}"
DB="p24-operator-db-${SUFFIX}"
KC="p24-operator-keycloak-${SUFFIX}"
SERVICE="p24-operator-network-${SUFFIX}"
PROBE="p24-operator-probe-${SUFFIX}"
IMAGE="p24-network-operator:${SUFFIX}"
SUBNET="10.255.38.0/24"
DB_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
KC_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
OPERATOR_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"

cleanup() {
  local status=$?
  trap - EXIT
  for container in "$PROBE" "$SERVICE" "$KC" "$DB"; do
    if docker container inspect "$container" >/dev/null 2>&1; then docker rm -fv "$container" >/dev/null; fi
  done
  if docker network inspect "$NETWORK" >/dev/null 2>&1; then docker network rm "$NETWORK" >/dev/null; fi
  if docker image inspect "$IMAGE" >/dev/null 2>&1; then docker image rm "$IMAGE" >/dev/null; fi
  return "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if docker network ls -q | xargs -r docker network inspect --format '{{range .IPAM.Config}}{{.Subnet}} {{end}}' | tr ' ' '\n' | grep -Fxq "$SUBNET"; then
  echo "Refusing Docker subnet already in use: $SUBNET" >&2; exit 2
fi
if ip route show 2>/dev/null | awk '{print $1}' | grep -Eq '^10\.255\.38\.'; then
  echo "Refusing subnet routed by host: $SUBNET" >&2; exit 2
fi
docker network create --driver bridge --subnet "$SUBNET" "$NETWORK" >/dev/null
docker build --target runtime -t "$IMAGE" "$ROOT/network"
docker run -d --name "$DB" --network "$NETWORK" --network-alias network-db \
  -e POSTGRES_DB=cholopay_network -e POSTGRES_USER=cholopay -e "POSTGRES_PASSWORD=$DB_PASSWORD" postgres:17-alpine >/dev/null
for attempt in $(seq 1 30); do
  if docker exec "$DB" pg_isready -h localhost -U cholopay -d cholopay_network >/dev/null; then break; fi
  if (( attempt == 30 )); then echo 'Network DB readiness timeout' >&2; exit 1; fi
  sleep 1
done
docker run -d --name "$KC" --network "$NETWORK" --network-alias keycloak \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=p24admin -e "KC_BOOTSTRAP_ADMIN_PASSWORD=$KC_PASSWORD" \
  -e KC_HOSTNAME=http://keycloak:8080 \
  -v "$ROOT/infra/oidc/realm-cholopay-local.json:/opt/keycloak/data/import/realm-cholopay-local.json:ro" \
  quay.io/keycloak/keycloak:26.4.7 start-dev --import-realm >/dev/null
for attempt in $(seq 1 90); do
  if docker run --rm --network "$NETWORK" curlimages/curl:8.12.1 --max-time 3 -fsS http://keycloak:8080/realms/cholopay-local/.well-known/openid-configuration >/dev/null 2>&1; then break; fi
  if (( attempt == 90 )); then docker logs "$KC"; echo 'Keycloak readiness timeout' >&2; exit 1; fi
  sleep 2
done
docker run -d --name "$SERVICE" --network "$NETWORK" --network-alias network \
  -e "NETWORK_DB_URL=postgres://cholopay:$DB_PASSWORD@network-db:5432/cholopay_network?sslmode=disable" \
  -e "OPERATOR_CONSOLE_TOKEN=$OPERATOR_TOKEN" \
  -e OIDC_OPERATOR_ISSUER=http://keycloak:8080/realms/cholopay-local -e OIDC_OPERATOR_AUDIENCE=operator-api \
  -e OIDC_OPERATOR_JWKS_URL=http://keycloak:8080/realms/cholopay-local/protocol/openid-connect/certs \
  -e OIDC_OPERATOR_WEB_ORIGIN=http://localhost:3004 "$IMAGE" >/dev/null
for attempt in $(seq 1 90); do
  if docker run --rm --network "$NETWORK" curlimages/curl:8.12.1 --max-time 3 -fsS http://network:8080/health/ready >/dev/null 2>&1; then break; fi
  if (( attempt == 90 )); then docker logs "$SERVICE"; echo 'Network readiness timeout' >&2; exit 1; fi
  sleep 2
done
docker run --rm --name "$PROBE" --network "$NETWORK" \
  -v "$ROOT/infra/tests/p24_oidc_operator_acceptance.py:/probe/p24_oidc_operator_acceptance.py:ro" \
  -v "$ROOT/infra/tests/p24_oidc_real_acceptance.py:/probe/p24_oidc_real_acceptance.py:ro" \
  -e P24_TEST_ISSUER=http://keycloak:8080/realms/cholopay-local -e P24_TEST_NETWORK=http://network:8080 \
  -e P24_TEST_ADMIN=p24admin -e "P24_TEST_ADMIN_PASSWORD=$KC_PASSWORD" \
  -e "P24_TEST_LEGACY_OPERATOR_TOKEN=$OPERATOR_TOKEN" \
  python:3.13-alpine python /probe/p24_oidc_operator_acceptance.py
