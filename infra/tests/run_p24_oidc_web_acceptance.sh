#!/usr/bin/env bash
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
KEYCLOAK_PORT="${P24_KEYCLOAK_PORT:-18180}"
COSTA_PORT="${P24_COSTA_PORT:-13001}"
FIXTURE_PORT="${P24_FIXTURE_PORT:-13123}"
for value in "$KEYCLOAK_PORT" "$COSTA_PORT" "$FIXTURE_PORT"; do
  if ! [[ "$value" =~ ^[0-9]+$ ]] || (( value < 1024 || value > 65535 )); then
    echo 'P24 browser ports must be distinct unprivileged TCP port numbers.' >&2
    exit 2
  fi
done
if [[ "$KEYCLOAK_PORT" == "$COSTA_PORT" || "$KEYCLOAK_PORT" == "$FIXTURE_PORT" || "$COSTA_PORT" == "$FIXTURE_PORT" ]]; then
  echo 'P24 browser ports must be distinct.' >&2
  exit 2
fi

# Check every host binding before launching any job-owned resource. Never displace a listener.
python3 - "$KEYCLOAK_PORT" "$COSTA_PORT" "$FIXTURE_PORT" <<'PY'
import socket, sys
for port in map(int, sys.argv[1:]):
    sock = socket.socket()
    try:
        sock.bind(("127.0.0.1", port))
    except OSError as error:
        raise SystemExit(f"P24 browser acceptance port {port} is busy or unavailable: {error}")
    finally:
        sock.close()
PY

SUFFIX="$(python3 -c 'import secrets; print(secrets.token_hex(6))')"
TEMP_DIR="$(mktemp -d /tmp/p24-web-acceptance.XXXXXX)"
KC_CONTAINER="p24-web-keycloak-${SUFFIX}"
PW_IMAGE="p24-web-playwright:${SUFFIX}"
KC_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
TEST_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
TEST_USERNAME="p24-costa-${SUFFIX}"
APP_PID=''

cleanup() {
  local status=$?
  trap - EXIT
  if [[ -n "$APP_PID" ]]; then
    kill -- "-$APP_PID" 2>/dev/null || kill "$APP_PID" 2>/dev/null || true
    wait "$APP_PID" 2>/dev/null || true
  fi
  if docker container inspect "$KC_CONTAINER" >/dev/null 2>&1; then docker rm -f "$KC_CONTAINER" >/dev/null; fi
  if docker image inspect "$PW_IMAGE" >/dev/null 2>&1; then docker image rm "$PW_IMAGE" >/dev/null; fi
  echo "Temporary acceptance files retained for authorized OS-temp cleanup: $TEMP_DIR" >&2
  return "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

python3 - "$ROOT/infra/oidc/realm-cholopay-local.json" "$TEMP_DIR/realm.json" "$COSTA_PORT" <<'PY'
import json, sys
source, destination, port = sys.argv[1:]
with open(source, encoding="utf-8") as stream:
    realm = json.load(stream)
redirect = f"http://localhost:{port}/oidc/callback"
origin = f"http://localhost:{port}"
client = next(item for item in realm["clients"] if item["clientId"] == "wallet-web")
client["redirectUris"] = [redirect]
client["webOrigins"] = [origin]
with open(destination, "w", encoding="utf-8") as stream:
    json.dump(realm, stream)
PY

# Use a disposable copy so Next.js cannot write build/cache output into the worktree.
mkdir -p "$TEMP_DIR/costa"
tar -C "$ROOT/web/bank-costa" --exclude='./.next' --exclude='./node_modules' -cf - . | tar -C "$TEMP_DIR/costa" -xf -
ln -s "$ROOT/web/bank-costa/node_modules" "$TEMP_DIR/costa/node_modules"
mkdir -p "$TEMP_DIR/playwright"
cp "$ROOT/infra/tests/p23-qr-browser/package.json" "$ROOT/infra/tests/p23-qr-browser/package-lock.json" "$TEMP_DIR/playwright/"
cp "$ROOT/infra/tests/p24_oidc_web_acceptance.mjs" "$TEMP_DIR/playwright/acceptance.mjs"
cat > "$TEMP_DIR/playwright/Dockerfile" <<'DOCKERFILE'
FROM mcr.microsoft.com/playwright:v1.66.1-noble
WORKDIR /acceptance
ENV PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts
COPY acceptance.mjs ./acceptance.mjs
DOCKERFILE

docker run -d --name "$KC_CONTAINER" -p "127.0.0.1:${KEYCLOAK_PORT}:8080" \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=p24admin -e "KC_BOOTSTRAP_ADMIN_PASSWORD=$KC_PASSWORD" \
  -e "KC_HOSTNAME=http://localhost:${KEYCLOAK_PORT}" \
  -v "$TEMP_DIR/realm.json:/opt/keycloak/data/import/realm-cholopay-local.json:ro" \
  quay.io/keycloak/keycloak:26.4.7 start-dev --import-realm >/dev/null

ISSUER="http://localhost:${KEYCLOAK_PORT}/realms/cholopay-local"
if ! python3 - "$ISSUER" <<'PY'
import sys, time, urllib.error, urllib.request
url = sys.argv[1] + "/.well-known/openid-configuration"
for _ in range(120):
    try:
        with urllib.request.urlopen(url, timeout=2) as response:
            if response.status == 200:
                break
    except (OSError, urllib.error.URLError):
        time.sleep(1)
else:
    raise SystemExit("Job-owned Keycloak discovery did not become available")
PY
then
  docker logs --tail 80 "$KC_CONTAINER" >&2
  exit 1
fi

(
  cd "$TEMP_DIR/costa"
  export NEXT_PUBLIC_OIDC_ISSUER="$ISSUER"
  exec setsid npm run dev -- --hostname 127.0.0.1 --port "$COSTA_PORT"
) >"$TEMP_DIR/costa-server.log" 2>&1 &
APP_PID=$!
python3 - "$COSTA_PORT" <<'PY'
import sys, time, urllib.error, urllib.request
url = f"http://127.0.0.1:{sys.argv[1]}"
for _ in range(120):
    try:
        with urllib.request.urlopen(url, timeout=2) as response:
            if response.status < 500:
                break
    except (OSError, urllib.error.URLError):
        time.sleep(1)
else:
    raise SystemExit("Job-owned Costa development server did not become available")
PY

docker build -t "$PW_IMAGE" "$TEMP_DIR/playwright" >/dev/null
docker run --rm --network host \
  -e P24_COSTA_UI_URL="http://localhost:${COSTA_PORT}" \
  -e P24_TEST_ISSUER="$ISSUER" -e P24_TEST_ADMIN_PASSWORD="$KC_PASSWORD" \
  -e P24_TEST_USERNAME="$TEST_USERNAME" -e P24_TEST_PASSWORD="$TEST_PASSWORD" \
  -e P24_FIXTURE_PORT="$FIXTURE_PORT" \
  "$PW_IMAGE" node acceptance.mjs
