#!/usr/bin/env bash
set -Eeuo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
EMU="$SDK/emulator/emulator"; ADB="$SDK/platform-tools/adb"
AVDMANAGER="$SDK/cmdline-tools/latest/bin/avdmanager"
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
SUFFIX="$(python3 -c 'import secrets; print(secrets.token_hex(5))')"
NETWORK="p24-android-$SUFFIX"; DB="$NETWORK-db"; KC="$NETWORK-keycloak"; BANK="$NETWORK-costa"; IMAGE="p24-android-bank:$SUFFIX"
AVD="P24_Disposable_$SUFFIX"
SCRATCH="$(mktemp -d /tmp/p24-android.XXXXXXXX)"
mkdir -p "$SCRATCH/android-user" "$SCRATCH/avd" "$SCRATCH/evidence"
export ANDROID_USER_HOME="$SCRATCH/android-user" ANDROID_EMULATOR_HOME="$SCRATCH/avd" ANDROID_AVD_HOME="$SCRATCH/avd" ANDROID_SDK_ROOT="$SDK"
fail(){ printf 'P24 Android acceptance blocked: %s\n' "$*" >&2; exit 1; }
[ -x "$EMU" ] && [ -x "$ADB" ] && [ -x "$AVDMANAGER" ] && [ -x "$SDKMANAGER" ] || fail 'required Android SDK tools unavailable'
command -v timeout >/dev/null || fail 'GNU timeout unavailable'
docker info >/dev/null 2>&1 || fail 'Docker daemon unavailable'
WALLET="$ROOT/mobile/wallet"
[ -f "$WALLET/pubspec.yaml" ] || fail 'worktree wallet source missing'
printf 'P24_ANDROID_WALLET_SOURCE=%s\n' "$WALLET"
PORT_DATA="$(P24_ANDROID_EMULATOR_PORT="${P24_ANDROID_EMULATOR_PORT:-}" P24_ANDROID_ADB_SERVER_PORT="${P24_ANDROID_ADB_SERVER_PORT:-}" python3 - <<'PY'
import os,socket
reserved=[]; sockets=[]
def choose(requested,even=None):
 candidates=[int(requested)] if requested else range(24000,49000)
 for p in candidates:
  if even is not None and p%2!=even:continue
  if p in reserved:continue
  s=socket.socket()
  try:s.bind(('127.0.0.1',p))
  except OSError:
   s.close();continue
  sockets.append(s);reserved.append(p);return p
 raise SystemExit('no collision-free requested loopback port')
def choose_pair(requested):
 candidates=[int(requested)] if requested else range(24000,49000,2)
 for p in candidates:
  if p%2 or p+1 in reserved:continue
  first=socket.socket();second=socket.socket()
  try:first.bind(('127.0.0.1',p));second.bind(('127.0.0.1',p+1))
  except OSError:
   first.close();second.close();continue
  sockets.extend((first,second));reserved.extend((p,p+1));return p
 raise SystemExit('no collision-free emulator console/adb port pair')
emu=choose_pair(os.environ['P24_ANDROID_EMULATOR_PORT'] or None)
custom=choose(os.environ['P24_ANDROID_ADB_SERVER_PORT'] or None,None)
keycloak=choose(None,None);bank=choose(None,None);proxy=choose(None,None)
print('\n'.join(map(str,(emu,custom,keycloak,bank,proxy))))
PY
)"
mapfile -t PORTS <<< "$PORT_DATA"
EMU_PORT="${PORTS[0]}"; ADB_PORT="${PORTS[1]}"; KC_PORT="${PORTS[2]}"; BANK_PORT="${PORTS[3]}"; PROXY_PORT="${PORTS[4]}"
export ANDROID_ADB_SERVER_PORT="$ADB_PORT" ADB_SERVER_SOCKET="tcp:127.0.0.1:$ADB_PORT"
SUBNET="$(python3 - <<'PY'
import ipaddress,subprocess
used=set()
for ident in subprocess.run(['docker','network','ls','-q'],text=True,capture_output=True,check=True).stdout.split():
 r=subprocess.run(['docker','network','inspect','--format','{{range .IPAM.Config}}{{.Subnet}} {{end}}',ident],text=True,capture_output=True)
 if r.returncode==0:used.update(r.stdout.split())
routes=subprocess.run(['ip','route','show'],text=True,capture_output=True)
route=[]
for line in routes.stdout.splitlines():
 try:route.append(ipaddress.ip_network(line.split()[0],strict=False))
 except ValueError:pass
for n in range(31,15,-1):
 net=ipaddress.ip_network(f'172.{n}.0.0/16')
 if any(ipaddress.ip_network(s,strict=False).overlaps(net) for s in used):continue
 if any(x.overlaps(net) for x in route):continue
 print(net);break
else:raise SystemExit('no unused Docker subnet available')
PY
)"
python3 - "$SUBNET" <<'PY'
import ipaddress,sys
selected=ipaddress.ip_network(sys.argv[1],strict=True)
if not selected.subnet_of(ipaddress.ip_network('172.16.0.0/12')):
 raise SystemExit(f'refusing non-RFC1918 Docker subnet: {selected}')
PY
DB_PASS="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
KC_PASS="$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
BANK_ADMIN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
created_net=0;created_db=0;created_kc=0;created_bank=0;created_image=0;emulator_started=0;adb_started=0;proxy_pid=''
cleanup(){ local status=$?; trap - EXIT; set +e
 if [ "$adb_started" = 1 ] && [ -n "${SERIAL:-}" ];then
  diagnostics=$(timeout --kill-after=2s 8s "$ADB" -P "$ADB_PORT" -s "$SERIAL" logcat -d -v raw 2>/dev/null | grep -F 'P24_ANDROID_DIAG' | tail -20)
  if [ -n "$diagnostics" ];then printf 'P24_ANDROID_DIAGNOSTICS_BEGIN\n%s\nP24_ANDROID_DIAGNOSTICS_END\n' "$diagnostics" >&2;fi
 fi
 if [ "$emulator_started" = 1 ];then
  timeout --kill-after=2s 5s "$ADB" -P "$ADB_PORT" -s "emulator-$EMU_PORT" emu kill >/dev/null 2>&1
  if [ -n "${EMU_PID:-}" ];then
   kill "$EMU_PID" >/dev/null 2>&1
   for _ in 1 2 3 4 5;do kill -0 "$EMU_PID" >/dev/null 2>&1 || break; sleep 1;done
   kill -KILL "$EMU_PID" >/dev/null 2>&1
   wait "$EMU_PID" >/dev/null 2>&1
  fi
 fi
 if [ "$adb_started" = 1 ];then timeout --kill-after=2s 5s "$ADB" -P "$ADB_PORT" kill-server >/dev/null 2>&1;fi
 [ "$created_bank" = 0 ]||docker rm -fv "$BANK" >/dev/null 2>&1
 [ "$created_kc" = 0 ]||docker rm -fv "$KC" >/dev/null 2>&1
 [ "$created_db" = 0 ]||docker rm -fv "$DB" >/dev/null 2>&1
 [ "$created_net" = 0 ]||docker network rm "$NETWORK" >/dev/null 2>&1
 [ "$created_image" = 0 ]||docker image rm "$IMAGE" >/dev/null 2>&1
 [ -z "$proxy_pid" ]||kill "$proxy_pid" >/dev/null 2>&1
 rm -rf -- "$SCRATCH"
 return "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

wallet_device() {
 timeout --kill-after=3s 15s "$ADB" -P "$ADB_PORT" -s "$SERIAL" "$@"
}

wallet_package_manager_ready() {
 [ "$(wallet_device shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] &&
  wallet_device shell pm path android 2>/dev/null | grep -q '^package:'
}

install_and_launch_wallet() {
 local apk="$WALLET/build/app/outputs/flutter-apk/app-debug.apk"
 # Interact with the app using the disposable AVD's hardware keyboard, without an IME overlay.
 wallet_device shell settings put secure show_ime_with_hard_keyboard 0
 (
  cd "$WALLET"
  timeout --kill-after=20s 420s flutter build apk --debug --target-platform android-x64 \
   --dart-define="CHOLONET_OIDC_ISSUER=$P24_TEST_ISSUER" \
   --dart-define=CHOLONET_OIDC_CLIENT_ID=wallet-mobile --dart-define=CHOLONET_OIDC_ALLOW_LOCAL_HTTP=true \
   --dart-define=CHOLONET_P24_ANDROID_DIAGNOSTICS=true \
   --dart-define="CHOLONET_WALLET_API_BASE_URL=http://10.0.2.2:$PROXY_PORT/api"
 )
 [ -s "$apk" ] || fail 'debug APK missing after build'
 timeout --kill-after=5s 100s "$ADB" -P "$ADB_PORT" -s "$SERIAL" install --no-streaming "$apk" || fail 'debug APK install failed on disposable emulator'
 wallet_device shell pm path com.example.cholopay_wallet | grep -q '^package:' || fail 'wallet package unavailable after installation'
 wallet_device shell am start -W -n com.example.cholopay_wallet/.MainActivity | tr -d '\r' | grep -Fxq 'Status: ok' || fail 'wallet activity failed to start'
}

qr_env=()
if [ "${P24_ANDROID_LOCAL_QR:-0}" = 1 ]; then
 [[ "${P24_ANDROID_DIRECTORY_NETWORK:-}" =~ ^p24-bank-([a-f0-9]{10})$ ]] || fail 'local QR requires the disposable bank acceptance directory'
 directory_container="p24-network-api-${BASH_REMATCH[1]}"
 [ -n "${P24_ANDROID_DIRECTORY_PORT_TOKEN:-}" ] && [ -n "${P24_ANDROID_DIRECTORY_PARTICIPANT_TOKEN:-}" ] || fail 'local QR requires synthetic directory configuration'
 docker network inspect --format '{{range .Containers}}{{println .Name}}{{end}}' "$P24_ANDROID_DIRECTORY_NETWORK" | grep -Fxq "$directory_container" || fail 'disposable directory is not attached to its expected network'
 qr_env=(-e "CHOLONET_DIRECTORY_URL=http://$directory_container:8080/internal/v1/directory"
         -e "DIRECTORY_PORT_TOKEN=$P24_ANDROID_DIRECTORY_PORT_TOKEN"
         -e "DIRECTORY_PARTICIPANT_TOKEN=$P24_ANDROID_DIRECTORY_PARTICIPANT_TOKEN"
         -e CHOLOPAY_SANDBOX_FUNDING_ENABLED=true -e "CHOLOPAY_SANDBOX_FUNDING_OPERATOR_TOKEN=$BANK_ADMIN")
fi
for resource in "$NETWORK" "$DB" "$KC" "$BANK";do
 docker network inspect "$resource" >/dev/null 2>&1 && fail "resource name collision: $resource"
 docker container inspect "$resource" >/dev/null 2>&1 && fail "resource name collision: $resource"
done
"$SDKMANAGER" --list_installed | grep -Fq 'system-images;android-36.1;google_apis_playstore;x86_64' || fail 'API 36.1 Play Store x86_64 image unavailable'
"$AVDMANAGER" list avd 2>/dev/null | grep -Fq "$AVD" && fail "disposable AVD name collision: $AVD"
"$AVDMANAGER" create avd --name "$AVD" --package 'system-images;android-36.1;google_apis_playstore;x86_64' --device pixel_2 </dev/null >/dev/null
AVD_DIR="$ANDROID_AVD_HOME/$AVD.avd";[ -d "$AVD_DIR" ]||fail 'new AVD directory missing'
printf 'avd.ini.encoding=UTF-8\npath=%s\npath.rel=avd/%s.avd\ntarget=android-36.1\n' "$AVD_DIR" "$AVD" > "$ANDROID_AVD_HOME/$AVD.ini"
python3 - "$AVD_DIR/config.ini" <<'PY'
from pathlib import Path
import sys

path = Path(sys.argv[1])
settings = {
    'image.sysdir.1': 'system-images/android-36.1/google_apis_playstore/x86_64/',
    'tag.id': 'google_apis_playstore', 'abi.type': 'x86_64', 'hw.cpu.arch': 'x86_64',
    'hw.keyboard': 'yes',
}
lines = [line for line in path.read_text().splitlines() if line.partition('=')[0].strip() not in settings]
lines.extend(f'{key}={value}' for key, value in settings.items())
path.write_text('\n'.join(lines) + '\n')
PY

if [ "${P24_ANDROID_CAPTURE_UI_ONLY:-0}" = 1 ]; then
 "$ADB" -P "$ADB_PORT" start-server >/dev/null;adb_started=1
 "$EMU" -avd "$AVD" -port "$EMU_PORT" -no-window -no-audio -no-snapshot -gpu swiftshader_indirect -no-boot-anim -memory 3072 >"$SCRATCH/emulator.log" 2>&1 & EMU_PID=$!;emulator_started=1
 SERIAL="emulator-$EMU_PORT";booted=0
 for _ in $(seq 1 150);do
  kill -0 "$EMU_PID" 2>/dev/null||{ tail -60 "$SCRATCH/emulator.log" >&2;fail 'disposable emulator exited';}
  if wallet_package_manager_ready;then booted=1;break;fi
  sleep 2
 done
 [ "$booted" = 1 ]||{ tail -60 "$SCRATCH/emulator.log" >&2;fail 'Android API 36.1 boot timeout';}
 export P24_TEST_ISSUER="http://10.0.2.2:$KC_PORT/realms/cholopay-local" P24_TEST_KEYCLOAK_CONTAINER=unused
 export P24_TEST_ADMIN=unused P24_TEST_ADMIN_PASSWORD=unused P24_TEST_BANK=http://127.0.0.1 P24_TEST_BANK_ADMIN=unused
 export P24_TEST_ADB="$ADB" P24_TEST_ADB_SERVER_PORT="$ADB_PORT" P24_TEST_SERIAL="$SERIAL" P24_TEST_EVIDENCE="$SCRATCH/evidence/session.json"
 install_and_launch_wallet
 python3 "$ROOT/infra/tests/p24_android_wallet_acceptance.py" --capture-ui-only
 exit 0
fi

docker network create --driver bridge --subnet "$SUBNET" "$NETWORK" >/dev/null;created_net=1
docker run -d --name "$DB" --network "$NETWORK" --network-alias p24-db -e POSTGRES_DB=cholopay_costa -e POSTGRES_USER=cholopay -e "POSTGRES_PASSWORD=$DB_PASS" postgres:17-alpine >/dev/null;created_db=1
ready=0;for _ in $(seq 1 40);do if docker exec "$DB" pg_isready -h localhost -U cholopay -d cholopay_costa >/dev/null 2>&1;then ready=1;break;fi;sleep 1;done
[ "$ready" = 1 ]||fail 'isolated PostgreSQL readiness timeout'
ISSUER="http://10.0.2.2:$KC_PORT/realms/cholopay-local"
KC_HOST="http://127.0.0.1:$KC_PORT"
docker run -d --name "$KC" --network "$NETWORK" --network-alias keycloak -e KC_BOOTSTRAP_ADMIN_USERNAME=p24admin -e "KC_BOOTSTRAP_ADMIN_PASSWORD=$KC_PASS" -e "KC_HOSTNAME=http://10.0.2.2:$KC_PORT" -e KC_HTTP_ACCESS_LOG_ENABLED=true -e 'KC_HTTP_ACCESS_LOG_PATTERN=P24_HTTP %m %U %s' -v "$ROOT/infra/oidc/realm-cholopay-local.json:/opt/keycloak/data/import/realm-cholopay-local.json:ro" -p "127.0.0.1:$KC_PORT:8080" quay.io/keycloak/keycloak:26.4.7 start-dev --import-realm >/dev/null;created_kc=1
ready=0;for _ in $(seq 1 110);do if curl --noproxy '*' --max-time 2 -fsS "$KC_HOST/realms/cholopay-local/.well-known/openid-configuration" >/dev/null 2>&1;then ready=1;break;fi;sleep 1;done
[ "$ready" = 1 ]||{ docker logs "$KC"|tail -50 >&2;fail 'isolated Keycloak readiness timeout';}
docker build -t "$IMAGE" "$ROOT/bank-core" >/dev/null;created_image=1
docker run -d --name "$BANK" --network "$NETWORK" --network-alias bank-core "${qr_env[@]}" -e DB_URL=jdbc:postgresql://p24-db:5432/cholopay_costa -e DB_USER=cholopay -e "DB_PASSWORD=$DB_PASS" -e PARTICIPANT_ID=BANCO_COSTA -e PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101 -e NETWORK_ID=00000000-0000-4000-8000-000000000201 -e SERVER_PORT=8080 -e "BANK_API_TOKEN=$BANK_ADMIN" -e "CHOLOPAY_OIDC_ISSUER=$ISSUER" -e CHOLOPAY_OIDC_AUDIENCE=bank-api -e CHOLOPAY_OIDC_JWK_SET_URI=http://keycloak:8080/realms/cholopay-local/protocol/openid-connect/certs -e CHOLOPAY_OIDC_ALLOW_INSECURE_LOCAL=true -e SPRING_PROFILES_ACTIVE=local -p "127.0.0.1:$BANK_PORT:8080" "$IMAGE" >/dev/null;created_bank=1
if [ "${P24_ANDROID_LOCAL_QR:-0}" = 1 ]; then
 docker network connect "$P24_ANDROID_DIRECTORY_NETWORK" "$BANK"
fi
ready=0;for _ in $(seq 1 180);do if curl --noproxy '*' --max-time 2 -fsS "http://127.0.0.1:$BANK_PORT/health/ready" >/dev/null 2>&1;then ready=1;break;fi;sleep 1;done
[ "$ready" = 1 ]||{ docker logs "$BANK"|tail -60 >&2;fail 'isolated Costa readiness timeout';}
proxy_entry="$ROOT/infra/wallet-proxy.py"
if [ "${P24_ANDROID_QR_RECOVERY:-0}" = 1 ]; then
 [ "${P24_ANDROID_LOCAL_QR:-0}" = 1 ] || fail 'QR recovery requires the disposable local QR run'
 export P24_ANDROID_QR_FAULT_STATUS="$SCRATCH/qr-fault-status"
 proxy_entry="$ROOT/infra/tests/p24_android_qr_fault_proxy.py"
else
 unset P24_ANDROID_QR_FAULT_STATUS
fi
WALLET_PROXY_HOST=127.0.0.1 WALLET_PROXY_PORT="$PROXY_PORT" WALLET_BANK_CORE_URL="http://127.0.0.1:$BANK_PORT" python3 "$proxy_entry" >"$SCRATCH/proxy.log" 2>&1 & proxy_pid=$!
sleep .3;kill -0 "$proxy_pid" 2>/dev/null||{ cat "$SCRATCH/proxy.log" >&2;fail 'isolated wallet proxy failed to start';}
"$ADB" -P "$ADB_PORT" start-server >/dev/null;adb_started=1
"$EMU" -avd "$AVD" -port "$EMU_PORT" -no-window -no-audio -no-snapshot -gpu swiftshader_indirect -no-boot-anim -memory 3072 >"$SCRATCH/emulator.log" 2>&1 & EMU_PID=$!;emulator_started=1
SERIAL="emulator-$EMU_PORT";booted=0
for _ in $(seq 1 150);do kill -0 "$EMU_PID" 2>/dev/null||{ tail -60 "$SCRATCH/emulator.log" >&2;fail 'disposable emulator exited';};if wallet_package_manager_ready;then booted=1;break;fi;sleep 2;done
[ "$booted" = 1 ]||{ tail -60 "$SCRATCH/emulator.log" >&2;fail 'Android API 36.1 boot timeout';}
export PYTHONPATH="$ROOT/infra/tests${PYTHONPATH:+:$PYTHONPATH}"
export P24_TEST_ISSUER="$ISSUER" P24_TEST_KEYCLOAK_CONTAINER="$KC" P24_TEST_ADMIN=p24admin P24_TEST_ADMIN_PASSWORD="$KC_PASS"
export P24_TEST_BANK="http://127.0.0.1:$BANK_PORT" P24_TEST_BANK_ADMIN="$BANK_ADMIN"
export P24_TEST_ADB="$ADB" P24_TEST_ADB_SERVER_PORT="$ADB_PORT" P24_TEST_SERIAL="$SERIAL" P24_TEST_EVIDENCE="$SCRATCH/evidence/session.json"
if [ "${P24_ANDROID_CAPTURE_UI_ONLY:-0}" != 1 ]; then
 python3 "$ROOT/infra/tests/p24_android_wallet_acceptance.py" --prepare-only
fi
install_and_launch_wallet
if [ "${P24_ANDROID_CAPTURE_UI_ONLY:-0}" = 1 ]; then
 python3 "$ROOT/infra/tests/p24_android_wallet_acceptance.py" --capture-ui-only
 exit 0
fi
python3 "$ROOT/infra/tests/p24_android_wallet_acceptance.py"
if [ "${P24_ANDROID_KEYCLOAK_FORM_PROBE:-0}" = 1 ]; then
 printf 'P24_ANDROID_FORM_PROBE=COMPLETE; no callback or account acceptance claimed.\n'
 exit 0
fi
printf 'P24_ANDROID_ACCEPTANCE=PASS\nEvidence: actual AppAuth system-browser round-trip and bound Costa own-account UI.\n'
if [ "${P24_ANDROID_QR_RECOVERY:-0}" = 1 ]; then
 printf 'P24_ANDROID_QR_RECOVERY=PASS; restart, second-identity isolation, and same-payment replay verified.\n'
elif [ "${P24_ANDROID_LOCAL_QR:-0}" = 1 ]; then
 printf 'P24_ANDROID_LOCAL_QR=PASS; restart and second Android identity not covered.\n'
else
 printf 'No payment or restart acceptance claimed.\n'
fi
