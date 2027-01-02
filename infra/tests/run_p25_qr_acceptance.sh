#!/usr/bin/env bash
set -euo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)
cd "$root"
if [ "$#" -ne 0 ]; then
  printf 'Usage: bash infra/tests/run_p25_qr_acceptance.sh\n' >&2
  exit 2
fi
scratch=$(mktemp -d /tmp/cholopay-p25-crossbank.XXXXXX)
project="p25-cross-$(basename "$scratch" | cut -d. -f2 | tr '[:upper:]' '[:lower:]')"
model="$scratch/compose.json"
services=(network-db costa-db sierra-db oriente-db network bank-core bank-core-sierra bank-core-oriente)
compose() { docker compose -p "$project" -f "$model" "$@"; }
cleanup() {
  prior=$?; trap - EXIT
  docker rm -f "$project-fault" "$project-ready-gate" "$project-test" "$project-resolver" "$project-reconcile" >/dev/null 2>&1 || true
  if [ -s "$model" ]; then
    if [ "$prior" != 0 ]; then compose logs --tail=12 "${services[@]}" || true; fi
    compose down --volumes --remove-orphans --timeout 10 || prior=1
    docker image rm "${project}-bank:local" "${project}-network:local" >/dev/null 2>&1 || true
  fi
  rm -rf "$scratch"
  exit "$prior"
}
trap cleanup EXIT
mkdir -p "$scratch/work" "$scratch/home" "$scratch/phase" "$scratch/resolver/src/test/java"
maven_image=maven:3.9.9-eclipse-temurin-21
python_image=python:3.13-alpine
# Dependency resolution runs with only the committed POM and a minimal test,
# never with the payment test source or any credentials mounted.
git show HEAD:bank-core/pom.xml > "$scratch/resolver/pom.xml"
printf '%s\n' 'class ResolverSmokeTest { @org.junit.jupiter.api.Test void initializesSurefire() {} }' \
  > "$scratch/resolver/src/test/java/ResolverSmokeTest.java"
timeout 240s docker run --rm --name "$project-resolver" --read-only --tmpfs /tmp:rw,size=128m \
  --memory 1536m --cpus 2 --pids-limit 220 --user "$(id -u):$(id -g)" \
  -v "$scratch/resolver:/resolver" -w /resolver --entrypoint /usr/bin/env "$maven_image" \
  -i HOME=/resolver PATH=/opt/java/openjdk/bin:/usr/share/maven/bin:/usr/bin:/bin JAVA_HOME=/opt/java/openjdk \
  mvn -B -ntp -Duser.home=/resolver -Dmaven.repo.local=/resolver/repository -Pintegration \
  -Dtest=ResolverSmokeTest -DfailIfNoTests=true test
mv "$scratch/resolver/repository" "$scratch/repository"
git archive HEAD bank-core | tar -x -C "$scratch/work"
testfile=bank-core/src/test/java/com/cholopay/bankcore/QrInterbankCrossBankAcceptanceTest.java
install "$testfile" "$scratch/work/$testfile"
printf 'Candidate test source: '; sha256sum "$scratch/work/$testfile"
routes='00000000-0000-4000-8000-000000000101=http://bank-core:8080/internal/v1/receiver-credits|p25-synthetic-hmac,00000000-0000-4000-8000-000000000102=http://bank-core-sierra:8080/internal/v1/receiver-credits|p25-synthetic-hmac,00000000-0000-4000-8000-000000000103=http://bank-core-oriente:8080/internal/v1/receiver-credits|p25-synthetic-hmac'
env -i PATH="$PATH" HOME="$scratch/home" CHOLONET_HMAC_SECRET=p25-synthetic-hmac NETWORK_ADAPTER_SECRET=p25-synthetic-hmac SIERRA_NETWORK_ADAPTER_SECRET=p25-synthetic-hmac ORIENTE_NETWORK_ADAPTER_SECRET=p25-synthetic-hmac BANK_RECEIVER_ROUTES="$routes" OPERATOR_CONSOLE_TOKEN=p25-local-operator docker compose -p "$project" --env-file infra/config.env.template -f infra/compose.yaml -f infra/compose.qr-interbank.yaml --profile test --profile phase18 config --format json > "$scratch/base.json"
python3 - "$scratch/base.json" "$model" "$project" "${services[@]}" phase18-seed <<'PY'
import json, pathlib, sys
base, target, project, *names = sys.argv[1:]
m = json.loads(pathlib.Path(base).read_text())
services = {name: m['services'][name] for name in names}
for name, service in services.items():
    for key in ('ports', 'container_name', 'profiles'):
        service.pop(key, None)
    service['depends_on'] = {dep: cfg for dep, cfg in service.get('depends_on', {}).items() if dep in services}
    assert not service.get('privileged') and not service.get('network_mode')
    assert all(v['type'] == 'volume' for v in service.get('volumes', []))
    if name in ('bank-core', 'bank-core-sierra', 'bank-core-oriente'):
        service['image'] = project + '-bank:local'
        if name != 'bank-core':
            service.pop('build')
    if name == 'network':
        service['image'] = project + '-network:local'
    service['pull_policy'] = 'never'
    service['mem_limit'] = '512m'
    service['pids_limit'] = 180
services['bank-core']['environment']['QR_NETWORK_BASE_URL'] = 'http://qr-ready-gate:8080'
volumes = {v['source'] for service in services.values() for v in service.get('volumes', [])}
networks = {key: {'name': f'{project}_{key}', 'internal': True, 'ipam': {'config': [{'subnet': subnet}]}}
            for key, subnet in (('default', '10.253.224.0/24'), ('internal_services', '10.253.225.0/24'))}
pathlib.Path(target).write_text(json.dumps({'name': project, 'services': services,
                                          'networks': networks, 'volumes': {k: {} for k in volumes}}))
PY
compose config --quiet
timeout 160s docker compose -p "$project" -f "$model" build bank-core network
timeout 110s docker compose -p "$project" -f "$model" up -d --no-build --wait --wait-timeout 90 "${services[@]}"
timeout 30s docker compose -p "$project" -f "$model" run --no-deps --rm phase18-seed
start_proxy() {
  docker run -d --name "$project-$1" --network "${project}_default" --network-alias "$2" --read-only --memory 80m --pids-limit 32 --user "$(id -u):$(id -g)" -v "$scratch/phase:/phase" -v "$root/infra/tests/p25_qr_lost_response_proxy.py:/proxy.py:ro" --entrypoint python "$python_image" -B /proxy.py "$3" >/dev/null
}
start_proxy fault qr-lost-response lost-response
start_proxy ready-gate qr-ready-gate before-settlement
started_at() { docker inspect --format '{{.State.StartedAt}}' "$(compose ps -q "$1")"; }
origin_before=$(started_at bank-core)
network_before=$(started_at network)
timeout 255s docker run --rm --name "$project-test" --network "${project}_default" --read-only --tmpfs /tmp:rw,size=128m --memory 1536m --cpus 2 --pids-limit 220 --user "$(id -u):$(id -g)" -v "$scratch:/scratch" -v "$scratch/phase:/phase" -w /scratch/work/bank-core --entrypoint /usr/bin/env "$maven_image" -i HOME=/scratch/home PATH=/opt/java/openjdk/bin:/usr/share/maven/bin:/usr/bin:/bin JAVA_HOME=/opt/java/openjdk QR_E2E_ENABLED=true P25_QR_RESTART_E2E=true mvn -B -o -ntp -Duser.home=/scratch/home -Dmaven.repo.local=/scratch/repository -Pintegration '-Dtest=QrInterbankCrossBankAcceptanceTest#remoteStaticQrSettlesCapturesAndDeliversExactlyOnce+concurrentDistinctPaymentsCannotBothSpendOneBalance+lostResponseAfterAcceptanceReplaysCommittedPaymentAfterProcessRestart+restartBeforeCentralConfirmationKeepsReservationUntilSettlementCanResume' -DfailIfNoTests=true test 2>&1 | tee "$scratch/acceptance.log" &
test_pid=$!
for i in $(seq 1 195); do
  for prefix in pre- ''; do
    if [ ! -s "$scratch/phase/${prefix}restart-required" ] || [ -e "$scratch/phase/${prefix}restarted" ]; then continue; fi
    timeout 30s docker compose -p "$project" -f "$model" restart bank-core network
    timeout 45s docker compose -p "$project" -f "$model" up -d --no-build --wait --wait-timeout 35 "${services[@]}"
    [ "$(started_at bank-core)" != "$origin_before" ]
    [ "$(started_at network)" != "$network_before" ]
    printf '%s\n' "Verified new start timestamps for Costa and Network (${prefix}settlement phase); existing volumes retained."
    origin_before=$(started_at bank-core)
    network_before=$(started_at network)
    touch "$scratch/phase/${prefix}restarted"
  done
  if ! kill -0 "$test_pid" 2>/dev/null; then break; fi
  sleep 1
done
wait "$test_pid"
grep -qF "Tests run: 5, Failures: 0, Errors: 0, Skipped: 0" "$scratch/acceptance.log"
timeout 45s docker run --rm --name "$project-reconcile" --network "${project}_default" --read-only --memory 80m --pids-limit 32 \
  --user "$(id -u):$(id -g)" -e OPERATOR_CONSOLE_TOKEN=p25-local-operator \
  -v "$root/infra/tests/p25_qr_reconcile.py:/reconcile.py:ro" --entrypoint python "$python_image" -B /reconcile.py \
  "$(< "$scratch/phase/pre-restart-required")" "$(< "$scratch/phase/restart-required")"
