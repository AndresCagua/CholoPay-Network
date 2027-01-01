#!/usr/bin/env python3
"""Bounded S3 mTLS runtime fixture. Render/check is lifecycle-free; runtime is opt-in.

The runtime mode uses an isolated Compose project and named credential volumes. It
never mounts host key material. It is intentionally not run by this test fixture's
maintainer checks; operators may run it only in an authorized Docker environment.
"""
from __future__ import annotations

import argparse
import json
import ipaddress
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "infra/compose.yaml"
PROFILE = ROOT / "infra/compose.payment-security.yaml"
PROXIES = ("cholonet", "bank-costa", "bank-sierra", "bank-oriente")
BANKS = ("costa", "sierra", "oriente")
APPS = ("bank-core", "bank-core-sierra", "bank-core-oriente")


def run(args: list[str], *, env: dict[str, str], timeout: int = 120) -> subprocess.CompletedProcess[str]:
    return subprocess.run(args, cwd=ROOT, env=env, text=True, capture_output=True,
                          check=False, timeout=timeout)


def compose_env(project: str) -> dict[str, str]:
    env = dict(os.environ)
    env.update({
        "COMPOSE_PROJECT_NAME": project,
        "OPERATOR_CONSOLE_TOKEN": "synthetic-fixture-only",
        "CHOLONET_HMAC_SECRET": "synthetic-fixture-only",
        "NETWORK_ADAPTER_SECRET": "synthetic-fixture-only",
        "SIERRA_NETWORK_ADAPTER_SECRET": "synthetic-fixture-only",
        "ORIENTE_NETWORK_ADAPTER_SECRET": "synthetic-fixture-only",
        "PAYMENT_ROTATION_POLL_SECONDS": "1",
        "PAYMENT_ROTATION_RENEW_BEFORE_SECONDS": "604800",
        "ROTATION_GRACE_SECONDS": "10",
        "PAYMENT_FIXTURE_SUBNET_BLOCK": os.environ.get("PAYMENT_FIXTURE_SUBNET_BLOCK", "10.253.240.0/20"),
    })
    return env


def render(project: str) -> dict:
    cmd = ["docker", "compose", "-f", str(BASE), "-f", str(PROFILE),
           "--profile", "payment-security", "config", "--format", "json"]
    result = run(cmd, env=compose_env(project))
    if result.returncode:
        raise RuntimeError(f"Compose render failed ({result.returncode}): {result.stderr.strip()}")
    return json.loads(result.stdout)


def remap_config(text: str, addresses: dict[str, str]) -> str:
    # Exact replacements keep actual Nginx policy and route bodies intact.
    for old, new in addresses.items():
        text = text.replace(old, new)
    if "172.30." in text:
        raise RuntimeError("unmapped fixed profile address remains in proxy configuration")
    return text


def effective_config(scratch: Path, project: str) -> Path:
    model = render(project)
    services = model["services"]
    # Allocate one explicit /24 per address-bearing profile network from the
    # fixture-only block. The default begins at 10.253.240.0/24; no Docker
    # network is created during render/check.
    block = ipaddress.ip_network(compose_env(project)["PAYMENT_FIXTURE_SUBNET_BLOCK"], strict=True)
    if block.version != 4 or not block.is_private or not 16 <= block.prefixlen <= 20:
        raise RuntimeError("PAYMENT_FIXTURE_SUBNET_BLOCK must be a private IPv4 block between /16 and /20")
    available = block.subnets(new_prefix=24)
    network_names = ("network_app", "cholonet_to_bank_tls", "costa_app", "sierra_app", "oriente_app",
                     "payment_security_control", "costa_backend", "sierra_backend", "oriente_backend")
    new_subnets = {name: next(available) for name in network_names}
    old_to_new = {
        "172.30.10.2": str(new_subnets["network_app"].network_address + 2),
        "172.30.10.3": str(new_subnets["network_app"].network_address + 3),
        "172.30.20.2": str(new_subnets["cholonet_to_bank_tls"].network_address + 2),
        "172.30.20.3": str(new_subnets["cholonet_to_bank_tls"].network_address + 3),
        "172.30.20.4": str(new_subnets["cholonet_to_bank_tls"].network_address + 4),
        "172.30.20.5": str(new_subnets["cholonet_to_bank_tls"].network_address + 5),
        "172.30.11.2": str(new_subnets["costa_app"].network_address + 2),
        "172.30.11.3": str(new_subnets["costa_app"].network_address + 3),
        "172.30.12.2": str(new_subnets["sierra_app"].network_address + 2),
        "172.30.12.3": str(new_subnets["sierra_app"].network_address + 3),
        "172.30.13.2": str(new_subnets["oriente_app"].network_address + 2),
        "172.30.13.3": str(new_subnets["oriente_app"].network_address + 3),
    }
    for name, subnet in new_subnets.items():
        model["networks"][name]["ipam"] = {"config": [{"subnet": str(subnet)}]}

    # Remap every Compose static attachment as well as the actual Nginx text.
    for service in services.values():
        for attachment in service.get("networks", {}).values():
            if isinstance(attachment, dict) and "ipv4_address" in attachment:
                attachment["ipv4_address"] = old_to_new.get(attachment["ipv4_address"], attachment["ipv4_address"])

    # Replace app containers with cached Python HTTP responders; preserve the
    # profile's isolated application/backend networks and publish no ports.
    stub = "from http.server import BaseHTTPRequestHandler,HTTPServer; H=type('H',(BaseHTTPRequestHandler,),{'do_GET':lambda s:(s.send_response(200),s.end_headers(),s.wfile.write(b'synthetic-backend-ok\\n'))}); HTTPServer(('0.0.0.0',8080),H).serve_forever()"
    app_networks = ("costa_app", "sierra_app", "oriente_app")
    backend_networks = ("costa_backend", "sierra_backend", "oriente_backend")
    for service, app_net, backend_net in zip(APPS, app_networks, backend_networks):
        services[service] = {
            "image": "python:3.12-alpine",
            "entrypoint": ["python", "-c", stub],
            "networks": {app_net: {"ipv4_address": old_to_new[f"172.30.{11 + app_networks.index(app_net)}.3"]}, backend_net: {}},
            "expose": ["8080"],
        }

    # The synthetic Network receives real bank-proxy POSTs on its protected app network.
    network_handler = (
        "from http.server import BaseHTTPRequestHandler,HTTPServer; "
        "H=type('H',(BaseHTTPRequestHandler,),{"
        "'do_POST':lambda s:(s.send_response(202),s.send_header('Content-Type','text/plain'),s.end_headers(),s.wfile.write(b'synthetic-network-delivery-accepted\\n')),"
        "'do_GET':lambda s:(s.send_response(200),s.end_headers(),s.wfile.write(b'synthetic-backend-ok\\n'))}); "
        "HTTPServer(('0.0.0.0',8080),H).serve_forever()"
    )
    services["network"] = {
        "image": "python:3.12-alpine",
        "entrypoint": ["python", "-c", network_handler],
        "networks": {"network_app": {"ipv4_address": old_to_new["172.30.10.3"]}},
        "expose": ["8080"],
    }

    # Two local synthetic TLS upstreams expose generation-0 and the current leaf.
    # They share only the fixture-owned proxy network and never publish ports.
    for generation in ("retired", "current"):
        certificate_path = ("/identity/generation-0/cholonet" if generation == "retired"
                            else "/identity/generation-1/cholonet")
        upstream_conf = scratch / f"synthetic-network-{generation}.conf"
        upstream_conf.write_text(
            "server { listen 8443 ssl;\n"
            f"  ssl_certificate {certificate_path}.crt;\n"
            f"  ssl_certificate_key {certificate_path}.key;\n"
            "  ssl_client_certificate /trust/ca.crt; ssl_verify_client on;\n"
            "  ssl_crl /trust/retired.crl.pem;\n"
            "  location = /probe { default_type text/plain; return 200 'synthetic-network-upstream-ok\\n'; }\n"
            "}\n"
        )
        upstream = {
            "image": "nginx:1.28-alpine",
            "depends_on": {"payment-security-pki": {"condition": "service_completed_successfully"}},
            "entrypoint": ["nginx", "-g", "daemon off;"],
            "volumes": [
                {"type": "bind", "source": str(upstream_conf),
                 "target": "/etc/nginx/conf.d/default.conf", "read_only": True,
                 "bind": {"create_host_path": False}},
                {"type": "volume", "source": "payment-security-trust", "target": "/trust", "read_only": True},
                {"type": "volume", "source": "payment-security-cholonet", "target": "/identity", "read_only": True},
            ],
            "networks": {"cholonet_to_bank_tls": {
                "ipv4_address": str(new_subnets["cholonet_to_bank_tls"].network_address
                                     + (6 if generation == "retired" else 7))}},
            "expose": ["8443"],
        }
        if generation == "current":
            upstream["entrypoint"] = ["/bin/sh", "-ec"]
            upstream["command"] = [
                "until [ -s /identity/generation-1/cholonet.crt ] && "
                "[ -s /identity/generation-1/cholonet.key ]; do "
                "sleep 0.25; done; exec nginx -g 'daemon off;'"
            ]
        services[f"synthetic-network-{generation}"] = upstream

    config_map = old_to_new
    # Make private copies of the four real configs; only bind these text files.
    for proxy in PROXIES:
        source = ROOT / "infra/payment-security" / f"{proxy}.conf"
        target = scratch / f"{proxy}.conf"
        proxy_config = remap_config(source.read_text(), config_map)
        if proxy in ("bank-costa", "bank-sierra", "bank-oriente"):
            injected_routes = []
            for generation in ("retired", "current"):
                injected_routes.append(
                    f"location = /__payment_security_outbound_crl/{generation} {{\n"
                    f"  set $synthetic_upstream synthetic-network-{generation};\n"
                    "  proxy_pass https://$synthetic_upstream:8443/probe;\n"
                    "  proxy_ssl_certificate /run/payment-security/certificate.pem;\n"
                    "  proxy_ssl_certificate_key /run/payment-security/private-key.pem;\n"
                    "  proxy_ssl_trusted_certificate /trust/ca.crt; proxy_ssl_verify on;\n"
                    "  proxy_ssl_crl /trust/retired.crl.pem;\n"
                    "  proxy_ssl_server_name on; proxy_ssl_name cholonet;\n"
                    "}"
                )
            prefix, final_brace, suffix = proxy_config.rpartition("}")
            if not final_brace or "listen 127.0.0.1:18080;" not in prefix:
                raise RuntimeError(f"missing local runtime probe server in {proxy}.conf")
            proxy_config = prefix + "\n" + "\n".join(injected_routes) + "\n}" + suffix
        target.write_text(proxy_config)
        service = services[f"{proxy}-tls"]
        for mount in service["volumes"]:
            if mount.get("target") == "/etc/nginx/conf.d/default.conf":
                mount["source"] = str(target)
                mount["type"] = "bind"
                mount["read_only"] = True
                mount["bind"] = {"create_host_path": False}
                break
        else:
            raise RuntimeError(f"missing config mount for {proxy}")

    # Restrict the effective project to its issuer/coordinator, real proxies,
    # synthetic backends, and curl driver. Remove all unrelated bind mounts.
    keep = {"payment-security-pki", "payment-security-rotation", "network", *APPS,
            *(f"{proxy}-tls" for proxy in PROXIES),
            "synthetic-network-retired", "synthetic-network-current"}
    model["services"] = {name: value for name, value in services.items() if name in keep}
    for service in model["services"].values():
        service.pop("profiles", None)
    used_networks = {network for service in model["services"].values()
                     for network in service.get("networks", {})}
    model["networks"] = {name: value for name, value in model["networks"].items() if name in used_networks}
    model["name"] = project
    model["volumes"] = {name: value for name, value in model.get("volumes", {}).items()
                        if name.startswith("payment-security-")}
    # Guard against host key paths or published ports in the generated model.
    for service, value in model["services"].items():
        for mount in value.get("volumes", []):
            source = str(mount.get("source", ""))
            if mount.get("type") == "bind" and re.search(r"(?:^|/)(?:[^/]*private[^/]*key|[^/]+\\.key)$", source, re.I):
                raise RuntimeError(f"host key-file mount detected in service {service}")
    for service, value in model["services"].items():
        if value.get("ports"):
            raise RuntimeError(f"published port forbidden in effective service {service}")
    path = scratch / "effective-compose.json"
    path.write_text(json.dumps(model, indent=2) + "\n")
    return path


def compose_file(path: Path, project: str, *args: str, timeout: int = 180) -> subprocess.CompletedProcess[str]:
    return run(["docker", "compose", "-p", project, "-f", str(path), *args],
               env=compose_env(project), timeout=timeout)


def check_render() -> None:
    project = f"psmtls-check-{secrets.token_hex(6)}"
    with tempfile.TemporaryDirectory(prefix="psmtls-render-") as directory:
        effective = effective_config(Path(directory), project)
        # `config` parses and normalizes the generated JSON only; it never starts services.
        result = compose_file(effective, project, "config", "--format", "json")
        if result.returncode:
            raise RuntimeError(f"effective Compose check failed ({result.returncode}): {result.stderr.strip()}")
        model = json.loads(result.stdout)
        proxy_names = [name for name in model["services"] if name.endswith("-tls")]
        if set(proxy_names) != {f"{proxy}-tls" for proxy in PROXIES}:
            raise RuntimeError(f"effective profile proxy set mismatch: {proxy_names}")
        expected_synthetic = {"synthetic-network-retired", "synthetic-network-current"}
        if not expected_synthetic.issubset(model["services"]):
            raise RuntimeError(f"outbound CRL upstreams missing: {sorted(expected_synthetic - set(model['services']))}")
        tls_subnet = ipaddress.ip_network(
            model["networks"]["cholonet_to_bank_tls"]["ipam"]["config"][0]["subnet"], strict=True)
        for generation, offset in (("retired", 6), ("current", 7)):
            service = f"synthetic-network-{generation}"
            assigned = model["services"][service].get("networks", {}).get("cholonet_to_bank_tls", {}).get("ipv4_address")
            expected_address = str(tls_subnet.network_address + offset)
            if assigned != expected_address:
                raise RuntimeError(f"{service} must reserve {expected_address} on cholonet_to_bank_tls")
        current_upstream = model["services"]["synthetic-network-current"]
        current_config_mount = next(mount for mount in current_upstream["volumes"]
                                    if mount.get("target") == "/etc/nginx/conf.d/default.conf")
        current_config = Path(current_config_mount["source"]).read_text()
        current_start = " ".join((current_upstream.get("entrypoint") or [])
                                  + (current_upstream.get("command") or []))
        if ("/identity/generation-1/cholonet.crt" not in current_config
                or "/identity/generation-1/cholonet.key" not in current_config
                or "until" not in current_start or "/identity/generation-1/cholonet.crt" not in current_start):
            raise RuntimeError("current synthetic Network upstream must wait for generation-1 certificate files")
        try:
            compile(direct_tcp_probe("http://bank-core:8080/internal/v1/receiver-credits"),
                    "<direct-route-probe>", "exec")
        except SyntaxError as error:
            raise RuntimeError(f"direct-route probe has invalid Python: {error}") from error
        network_entrypoint = " ".join(model["services"]["network"].get("entrypoint", []))
        if "HTTPServer" not in network_entrypoint or "0.0.0.0" not in network_entrypoint or "8080" not in network_entrypoint:
            raise RuntimeError("synthetic Network substitute does not listen on port 8080")
        for bank in BANKS:
            config_mount = next(mount for mount in model["services"][f"bank-{bank}-tls"]["volumes"]
                                if mount.get("target") == "/etc/nginx/conf.d/default.conf")
            proxy_config = Path(config_mount["source"]).read_text()
            for generation in ("retired", "current"):
                route = f"/__payment_security_outbound_crl/{generation}"
                if route not in proxy_config or "proxy_ssl_crl /trust/retired.crl.pem;" not in proxy_config:
                    raise RuntimeError(f"bank-{bank} outbound CRL probe route missing for {generation} leaf")
        block = ipaddress.ip_network(compose_env(project)["PAYMENT_FIXTURE_SUBNET_BLOCK"], strict=True)
        subnets = block.subnets(new_prefix=24)
        expected = [str(next(subnets)) for _ in range(9)]
        actual = [model["networks"][name]["ipam"]["config"][0]["subnet"] for name in
                  ("network_app", "cholonet_to_bank_tls", "costa_app", "sierra_app", "oriente_app",
                   "payment_security_control", "costa_backend", "sierra_backend", "oriente_backend")]
        if actual != expected:
            raise RuntimeError(f"fixture subnet remap mismatch: expected {expected}, got {actual}")
        expected_ips = {"network": ("network_app", str(ipaddress.ip_network(expected[0]).network_address + 3)),
                        "bank-core": ("costa_app", str(ipaddress.ip_network(expected[2]).network_address + 3)),
                        "bank-core-sierra": ("sierra_app", str(ipaddress.ip_network(expected[3]).network_address + 3)),
                        "bank-core-oriente": ("oriente_app", str(ipaddress.ip_network(expected[4]).network_address + 3))}
        for service, (network, address) in expected_ips.items():
            if model["services"][service]["networks"][network]["ipv4_address"] != address:
                raise RuntimeError(f"static IP remap mismatch for {service}")
        expected_networks = {"network_app", "cholonet_to_bank_tls", "costa_app", "sierra_app", "oriente_app",
                             "payment_security_control", "costa_backend", "sierra_backend", "oriente_backend"}
        if set(model["networks"]) != expected_networks:
            raise RuntimeError(f"unrelated or missing networks in fixture: {sorted(model['networks'])}")
        print(f"render/check passed: project={project}; services={len(model['services'])}; remapped subnets and static IPs asserted; no lifecycle started")


def coordinator_run(path: Path, project: str, *args: str, env: dict[str, str] | None = None,
                    timeout: int = 60) -> subprocess.CompletedProcess[str]:
    # Compose run's command is otherwise appended to run-rotation.sh. Override
    # entrypoint before the service name so every one-shot invokes a shell.
    command = ["run", "--rm", "--no-deps"]
    for key, value in (env or {}).items():
        command.extend(("--env", f"{key}={value}"))
    command.extend(("--entrypoint", "/bin/sh", "payment-security-rotation", *args))
    return compose_file(path, project, *command, timeout=timeout)


def coordinator_output(path: Path, project: str, *args: str, env: dict[str, str] | None = None) -> str:
    result = coordinator_run(path, project, *args, env=env)
    if result.returncode:
        raise RuntimeError(f"coordinator one-shot failed ({result.returncode}): {result.stderr.strip()}")
    return result.stdout.strip()


def wait_for_acks(path: Path, project: str, generation: int, timeout: int = 90) -> None:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        missing = []
        for proxy in PROXIES:
            result = coordinator_run(path, project, "-ec", f"test -s /acks/{proxy}/generation-{generation}", timeout=20)
            if result.returncode:
                missing.append(proxy)
        if not missing:
            return
        time.sleep(1)
    raise RuntimeError(f"generation {generation} acknowledgements missing: {', '.join(missing)}")


def capture_acknowledgements(path: Path, project: str, generation: int) -> dict[str, dict[str, str]]:
    wait_for_acks(path, project, generation)
    proofs: dict[str, dict[str, str]] = {}
    for proxy in PROXIES:
        content = coordinator_output(path, project, "-ec", f"cat /acks/{proxy}/generation-{generation}")
        fields = dict(line.split("=", 1) for line in content.splitlines() if "=" in line)
        if fields.get("generation") != str(generation):
            raise RuntimeError(f"wrong generation acknowledgement for {proxy}: {fields}")
        expected = coordinator_output(path, project, "-ec",
                                      f"openssl x509 -in /state/generation-{generation}/{proxy}.crt -noout -serial | cut -d= -f2 | tr '[:lower:]' '[:upper:]'")
        expected = expected.strip().upper()
        if fields.get("server_serial", "").upper() != expected or fields.get("client_serial", "").upper() != expected:
            raise RuntimeError(f"server/client acknowledgement serial mismatch for {proxy}: {fields}")
        proofs[proxy] = fields
    serials = {item["server_serial"].upper() for item in proofs.values()}
    if len(serials) != len(PROXIES):
        raise RuntimeError(f"proxy certificates do not have distinct serials for generation {generation}")
    return proofs


def probe_cholonet_client(path: Path, project: str, generation: int, bank: str, *, accepted: bool,
                          reload_timeout: int = 0) -> None:
    # Run entirely inside the project-owned proxy: private keys remain on its
    # already-mounted named identity volume and never cross the Docker boundary.
    client = f"/identity/generation-{generation}/cholonet"
    command = (
        "set -eu; "
        f"cert='{client}.crt'; key='{client}.key'; "
        f"url='https://bank-{bank}:8443/__payment_security_client_serial'; "
        f"target='bank-{bank}:8443:bank-{bank}-tls:8443'; "
        "if [ ! -s \"$cert\" ] || [ ! -s \"$key\" ]; then echo 'mounted client identity missing' >&2; exit 2; fi; "
        "attempt=0; "
        "while :; do "
        "if output=$(curl --silent --show-error --write-out '\\n%{http_code}' --connect-to \"$target\" "
        "--max-time 5 --cacert /trust/ca.crt --cert \"$cert\" --key \"$key\" \"$url\" 2>&1); then code=0; else code=$?; fi; "
        "http=$(printf '%s\\n' \"$output\" | tail -n 1); "
        "if [ \"$code\" -eq 0 ] && [ \"$http\" = 200 ]; then outcome=accepted; "
        "elif { [ \"$code\" -eq 0 ] && [ \"$http\" = 400 ] && printf '%s' \"$output\" | grep -Fqi 'SSL certificate error'; } || "
        "{ { [ \"$code\" -eq 35 ] || [ \"$code\" -eq 56 ]; } && printf '%s' \"$output\" | grep -Fqi 'certificate revoked'; }; then outcome=rejected; "
        "else echo \"probe transport/unexpected HTTP failure (curl $code, http $output)\" >&2; exit 3; fi; "
        f"[ \"$outcome\" = '{'accepted' if accepted else 'rejected'}' ] && exit 0; "
        f"[ {reload_timeout} -gt 0 ] || {{ echo \"unexpected certificate outcome: $outcome\" >&2; exit 4; }}; "
        "attempt=$((attempt + 1)); "
        f"[ \"$attempt\" -lt {reload_timeout} ] || {{ echo 'proxy CRL reload did not reject retired client certificate' >&2; exit 5; }}; "
        "sleep 1; done"
    )
    result = compose_file(path, project, "exec", "-T", "cholonet-tls", "sh", "-ec", command,
                          timeout=max(20, reload_timeout + 10))
    if result.returncode:
        raise RuntimeError(f"generation-{generation} CholoNet client probe against {bank} failed ({result.returncode}): {result.stderr.strip()}")


def verify_bank_requires_client_certificate(path: Path, project: str, bank: str) -> None:
    result = compose_file(path, project, "exec", "-T", "cholonet-tls", "curl",
                          "--silent", "--show-error", "--max-time", "5",
                          "--cacert", "/trust/ca.crt",
                          "--connect-to", f"bank-{bank}:8443:bank-{bank}-tls:8443",
                          "--write-out", "\n%{http_code}",
                          f"https://bank-{bank}:8443/internal/v1/receiver-credits", timeout=15)
    body, _, status = result.stdout.rpartition("\n")
    if result.returncode or status != "400" or "No required SSL certificate was sent" not in body:
        raise RuntimeError(f"bank-{bank} did not explicitly reject the missing client certificate "
                           f"(curl {result.returncode}, HTTP {status}): {result.stderr.strip()}")


def verify_retired_server_certificate(path: Path, project: str) -> None:
    # The coordinator sees only public certificate/CRL files; actual CRL
    # distribution and proxy reload remain exercised by the running watchers.
    command = (
        "set -eu; "
        "for bank in cholonet bank-costa bank-sierra bank-oriente; do "
        "if output=$(openssl verify -crl_check -CAfile /trust/ca.crt -CRLfile /trust/retired.crl.pem \\\n         /identities/$bank/generation-0/$bank.crt 2>&1); then echo \"retired server certificate accepted for $bank\" >&2; exit 1; "
        "elif ! printf '%s' \"$output\" | grep -Fq 'certificate revoked'; then echo \"old server certificate failed for an unexpected reason: $output\" >&2; exit 1; fi; "
        "openssl verify -crl_check -CAfile /trust/ca.crt -CRLfile /trust/retired.crl.pem \\\n         /identities/$bank/generation-1/$bank.crt >/dev/null || { echo \"current server certificate rejected for $bank\" >&2; exit 1; }; "
        "done"
    )
    result = coordinator_run(path, project, "-ec", command)
    if result.returncode:
        raise RuntimeError(f"public server-certificate CRL verification failed ({result.returncode}): {result.stderr.strip()}")


def direct_tcp_probe(target: str) -> str:
    return (
        "import socket\n"
        "from urllib.parse import urlsplit\n"
        f"target = urlsplit({target!r})\n"
        "try:\n"
        "    with socket.create_connection((target.hostname, target.port), timeout=2):\n"
        "        print('DIRECT_ACCESS_ALLOWED')\n"
        "        raise SystemExit(0)\n"
        "except OSError as error:\n"
        "    print('DIRECT_ACCESS_DENIED', repr(error))\n"
        "    raise SystemExit(7)\n"
    )


def verify_routes(path: Path, project: str) -> None:
    model = json.loads(path.read_text())
    app_network = {"bank-core": "costa_app", "bank-core-sierra": "sierra_app", "bank-core-oriente": "oriente_app"}
    for bank, app in zip(BANKS, APPS):
        ready = compose_file(path, project, "exec", "-T", app, "python", "-c",
                             "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8080/', timeout=2).read().decode())",
                             timeout=10)
        if ready.returncode or "synthetic-backend-ok" not in ready.stdout:
            raise RuntimeError(f"synthetic bank-{bank} HTTP responder is not ready: {ready.stderr.strip()}")
        direct_targets = (f"http://{app}:8080/internal/v1/receiver-credits",
                          f"http://{model['services'][app]['networks'][app_network[app]]['ipv4_address']}:8080/internal/v1/receiver-credits")
        for target in direct_targets:
            denied = compose_file(path, project, "exec", "-T", "network", "python", "-c",
                                  direct_tcp_probe(target), timeout=10)
            if denied.returncode != 7 or "DIRECT_ACCESS_DENIED" not in denied.stdout:
                raise RuntimeError(f"direct Network-to-{bank} access was not network-denied "
                                   f"(exit {denied.returncode}): {target}; {denied.stdout} {denied.stderr}")
        target = f"http://cholonet-tls:8083/{bank}/internal/v1/receiver-credits"
        probe = ("import urllib.request; "
                 f"response=urllib.request.urlopen({target!r}, timeout=8); "
                 "print(response.read().decode())")
        proxied = compose_file(path, project, "exec", "-T", "network", "python", "-c", probe, timeout=15)
        if proxied.returncode or "synthetic-backend-ok" not in proxied.stdout:
            raise RuntimeError(f"proxy path for {bank} failed: {proxied.stderr.strip()}")


def verify_bank_sender_route(path: Path, project: str, bank: str) -> None:
    app = APPS[BANKS.index(bank)]
    url = f"http://bank-{bank}-tls:8081/internal/v1/inter-network/transfers"
    code = (
        "import urllib.request; "
        f"request=urllib.request.Request({url!r}, data=b'{{\"synthetic\":true}}', "
        "headers={'Content-Type':'application/json'}, method='POST'); "
        "response=urllib.request.urlopen(request, timeout=8); "
        "body=response.read().decode(); "
        "print(str(response.status)+'\\n'+body)"
    )
    result = compose_file(path, project, "exec", "-T", app, "python", "-c", code, timeout=20)
    if result.returncode or "202\nsynthetic-network-delivery-accepted" not in result.stdout:
        raise RuntimeError(f"bank-{bank} sender route did not reach synthetic Network: "
                           f"exit={result.returncode}, output={result.stdout.strip()}, error={result.stderr.strip()}")


def reload_synthetic_upstreams(path: Path, project: str) -> None:
    for upstream in ("synthetic-network-retired", "synthetic-network-current"):
        result = compose_file(path, project, "exec", "-T", upstream, "nginx", "-s", "reload", timeout=15)
        if result.returncode:
            raise RuntimeError(f"could not reload {upstream} with current CRL/certificate: {result.stderr.strip()}")


def verify_outbound_server_crl(path: Path, project: str, bank: str, generation: str) -> None:
    route = f"http://127.0.0.1:18080/__payment_security_outbound_crl/{generation}"
    deadline = time.monotonic() + 30
    while True:
        result = compose_file(path, project, "exec", "-T", f"bank-{bank}-tls", "curl",
                              "--silent", "--show-error", "--fail", "--max-time", "8", route, timeout=15)
        if generation == "current":
            if not result.returncode and "synthetic-network-upstream-ok" in result.stdout:
                return
            failure = (f"bank-{bank} rejected the current synthetic Network server leaf: "
                       f"exit={result.returncode}, {result.stderr.strip()}")
        else:
            if result.returncode:
                logs = compose_file(path, project, "logs", "--since", "1m", f"bank-{bank}-tls", timeout=15)
                log_lines = (logs.stdout + logs.stderr).lower().splitlines()
                if any("upstream" in line and "certificate revoked" in line for line in log_lines):
                    return
                failure = (f"bank-{bank} rejected the retired leaf for an unproven reason; "
                           f"curl={result.returncode}, logs={logs.stdout[-2000:] + logs.stderr[-2000:]}")
            else:
                failure = f"bank-{bank} accepted the retired synthetic Network server leaf"
        if time.monotonic() >= deadline:
            raise RuntimeError(failure)
        # The proxy watcher reloads Nginx asynchronously after the CRL digest changes.
        time.sleep(1)


def cleanup_project(project: str, path: Path | None) -> None:
    if path is not None and path.exists():
        result = compose_file(path, project, "down", "--volumes", "--remove-orphans", timeout=180)
    else:
        cmd = ["docker", "compose", "-p", project, "-f", str(BASE), "-f", str(PROFILE),
               "--profile", "payment-security", "down", "--volumes", "--remove-orphans"]
        result = run(cmd, env=compose_env(project), timeout=180)
    if result.returncode:
        raise RuntimeError(f"project-owned cleanup failed ({result.returncode}): {result.stderr.strip()}")


def runtime() -> None:
    project = f"psmtls-{secrets.token_hex(8)}"
    path: Path | None = None
    with tempfile.TemporaryDirectory(prefix=f"{project}-") as directory:
        try:
            path = effective_config(Path(directory), project)
            up = compose_file(path, project, "up", "-d", "--wait", timeout=600)
            if up.returncode:
                raise RuntimeError(f"compose up failed ({up.returncode}): {up.stderr.strip()}")

            # Wait for generation zero, then stop the periodic scheduler before
            # any one-shot rotation so state writes cannot race.
            ack0 = capture_acknowledgements(path, project, 0)
            stop = compose_file(path, project, "stop", "payment-security-rotation")
            if stop.returncode:
                raise RuntimeError(f"coordinator scheduler stop failed: {stop.stderr.strip()}")
            verify_routes(path, project)
            for bank in BANKS:
                verify_bank_requires_client_certificate(path, project, bank)
                verify_bank_sender_route(path, project, bank)
            state_before = coordinator_output(path, project, "-ec", "cat /state/current /state/retired")

            rotate = coordinator_run(path, project, "/pki/rotation.sh", "rotate")
            if rotate.returncode:
                raise RuntimeError(f"first rotate failed: {rotate.stderr.strip()}")
            published = int(coordinator_output(path, project, "-ec", "cat /state/published-at"))
            pending_before_recovery = coordinator_output(path, project, "-ec", "cat /state/pending")
            # A second coordinator invocation exercises pending-generation recovery
            # without allocating generation 2; it is safe after an interruption.
            recovery = coordinator_run(path, project, "/pki/rotation.sh", "rotate")
            if recovery.returncode:
                raise RuntimeError(f"interrupted-rotation recovery failed: {recovery.stderr.strip()}")
            pending_after_recovery = coordinator_output(path, project, "-ec", "cat /state/pending")
            if pending_before_recovery != "1" or pending_after_recovery != pending_before_recovery:
                raise RuntimeError("rotation recovery did not retain the same pending generation")
            ack1 = capture_acknowledgements(path, project, 1)
            if any(ack0[proxy]["server_serial"] == ack1[proxy]["server_serial"] for proxy in PROXIES):
                raise RuntimeError("certificate serial did not change for every proxy")
            verify_routes(path, project)
            for bank in BANKS:
                verify_bank_sender_route(path, project, bank)
                probe_cholonet_client(path, project, 0, bank, accepted=True)
                probe_cholonet_client(path, project, 1, bank, accepted=True)

            grace = int(json.loads(path.read_text())["services"]["payment-security-rotation"]["environment"]["ROTATION_GRACE_SECONDS"])
            early_now = published + grace - 1
            coordinator_output(path, project, "/pki/rotation.sh", "retire", env={"ROTATION_NOW": str(early_now)})
            retired_early = coordinator_output(path, project, "-ec", "cat /state/retired")
            retained_old = coordinator_output(path, project, "-ec", "test -s /state/generation-0/cholonet.crt && echo retained")
            if retired_early != "0" or retained_old != "retained":
                raise RuntimeError("old generation was retired or removed before the grace deadline")

            late_now = published + grace
            coordinator_output(path, project, "/pki/rotation.sh", "retire", env={"ROTATION_NOW": str(late_now)})
            retired_after = coordinator_output(path, project, "-ec", "cat /state/retired")
            if retired_after != "1":
                raise RuntimeError("all generation-1 acknowledgements were present but coordinator did not retire at grace deadline")
            verify_retired_server_certificate(path, project)
            reload_synthetic_upstreams(path, project)
            for bank in BANKS:
                verify_outbound_server_crl(path, project, bank, "retired")
                verify_outbound_server_crl(path, project, bank, "current")
                probe_cholonet_client(path, project, 0, bank, accepted=False, reload_timeout=30)
                probe_cholonet_client(path, project, 1, bank, accepted=True, reload_timeout=30)
            verify_routes(path, project)
            print(json.dumps({"project": project, "state_before": state_before,
                              "generation0_ack": ack0, "generation1_ack": ack1,
                              "published_at": published, "retired_early": retired_early,
                              "old_generation_retained_early": retained_old,
                              "retired_after_grace": retired_after,
                              "missing_client_certificate_rejected": BANKS}, indent=2))
        except (RuntimeError, subprocess.TimeoutExpired):
            if path is not None:
                states = compose_file(path, project, "ps", "-a", timeout=20)
                print(states.stdout, file=sys.stderr)
                logs = compose_file(path, project, "logs", "--tail", "12", *(f"{proxy}-tls" for proxy in PROXIES), timeout=20)
                print(logs.stdout, file=sys.stderr)
            raise
        finally:
            cleanup_project(project, path)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--render-check", action="store_true", help="render and validate effective Compose; never starts services")
    mode.add_argument("--runtime", action="store_true", help="run the opt-in isolated Docker acceptance fixture")
    args = parser.parse_args()
    try:
        check_render() if args.render_check else runtime()
    except (OSError, RuntimeError, subprocess.TimeoutExpired, json.JSONDecodeError) as error:
        print(f"fixture failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
