"""Static S4 contract checks; do not generate or inspect private-key material."""

import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class PaymentSecurityCertificateRotationContract(unittest.TestCase):
    def test_documented_rotation_is_fail_closed_without_reload_proof(self):
        doc = (ROOT / "docs/architecture/payment-security-transport.md").read_text()
        self.assertIn("7 days before expiry", doc)
        self.assertIn("both generations", doc)
        self.assertIn("every proxy has reloaded", doc)
        self.assertRegex(doc, re.compile(r"must\s+fail closed"))
        self.assertIn("not demonstrated", doc)

    def test_effective_profile_keeps_identity_and_ack_volumes_per_proxy(self):
        env = dict(os.environ, OPERATOR_CONSOLE_TOKEN="synthetic", CHOLONET_HMAC_SECRET="synthetic")
        command = ["docker", "compose", "-f", "infra/compose.yaml", "-f", "infra/compose.payment-security.yaml",
                   "--profile", "payment-security", "config", "--format", "json"]
        result = subprocess.run(command, cwd=ROOT, env=env, text=True, capture_output=True, check=True)
        services = json.loads(result.stdout)["services"]
        coordinator = services["payment-security-rotation"]
        coordinator_mounts = {m["target"]: m for m in coordinator["volumes"]}
        self.assertIn("/ca", coordinator_mounts)
        bank_services = ("bank-core", "bank-core-sierra", "bank-core-oriente")
        network = set(services["network"]["networks"])
        for bank in bank_services:
            self.assertFalse(services[bank].get("ports"), bank)
            self.assertFalse(network.intersection(services[bank]["networks"]), bank)
        identities, acknowledgements = set(), set()
        for proxy in ("cholonet", "bank-costa", "bank-sierra", "bank-oriente"):
            service = services[f"{proxy}-tls"]
            mounts = {m["target"]: m for m in service["volumes"]}
            self.assertNotIn("/ca", mounts)
            self.assertNotIn("/state", mounts)
            self.assertTrue(mounts["/identity"]["read_only"])
            self.assertFalse(mounts["/ack"].get("read_only", False))
            self.assertEqual(mounts["/identity"]["source"], coordinator_mounts[f"/identities/{proxy}"]["source"])
            self.assertEqual(mounts["/ack"]["source"], coordinator_mounts[f"/acks/{proxy}"]["source"])
            self.assertTrue(coordinator_mounts[f"/acks/{proxy}"]["read_only"])
            identities.add(mounts["/identity"]["source"])
            acknowledgements.add(mounts["/ack"]["source"])
        self.assertEqual(len(identities), 4)
        self.assertEqual(len(acknowledgements), 4)

    def test_scheduler_resumes_pending_and_only_renews_near_expiry(self):
        script = ROOT / "infra/payment-security/run-rotation.sh"
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch)
            (path / script.name).write_text(script.read_text())
            (path / "rotation.sh").write_text('printf "%s\\n" "$1" >> "$CALLS"\n')
            openssl = path / "openssl"
            openssl.write_text('#!/bin/sh\n[ "$CERT_FRESH" = yes ]\n')
            openssl.chmod(0o700)
            (path / "current").write_text("0\n")
            calls = path / "calls"
            env = dict(os.environ, PATH=f"{path}:{os.environ['PATH']}", ROTATION_STATE=scratch,
                       PAYMENT_IDENTITIES_DIR=scratch, CALLS=str(calls), CERT_FRESH="yes")
            command = ["sh", str(path / script.name), "--once"]
            (path / "pending").write_text("\n")
            subprocess.run(command, env=env, check=True, timeout=5)
            self.assertFalse(calls.exists())
            subprocess.run(command, env=dict(env, CERT_FRESH="no"), check=True, timeout=5)
            self.assertEqual(calls.read_text(), "rotate\nretire\n")
            (path / "pending").write_text("1\n")
            calls.write_text("")
            subprocess.run(command, env=env, check=True, timeout=5)
            self.assertEqual(calls.read_text(), "rotate\nretire\n")

    def test_profile_does_not_mount_container_control_socket(self):
        compose = (ROOT / "infra/compose.payment-security.yaml").read_text()
        self.assertNotIn("/var/run/docker.sock", compose)

    def test_protected_routes_use_verified_dynamic_tls_upstreams(self):
        compose = (ROOT / "infra/compose.payment-security.yaml").read_text()
        cholonet = (ROOT / "infra/payment-security/cholonet.conf").read_text()
        self.assertIn("BANK_RECEIVER_CREDIT_URL: http://cholonet-tls:8083/", compose)
        self.assertIn("BANK_RECEIVER_ROUTES:", compose)
        for participant_secret in (
            "${NETWORK_ADAPTER_SECRET:-local-test-only}",
            "${SIERRA_NETWORK_ADAPTER_SECRET:-sierra-local-test-only}",
            "${ORIENTE_NETWORK_ADAPTER_SECRET:-oriente-local-test-only}",
        ):
            self.assertIn(participant_secret, compose)
        self.assertIn("resolver 127.0.0.11 valid=10s ipv6=off;", cholonet)
        for participant in ("costa", "sierra", "oriente"):
            self.assertIn(f"upstream {participant} {{ zone {participant} 64k; server bank-{participant}-tls:8443 resolve; }}", cholonet)
            self.assertIn(f"proxy_ssl_name bank-{participant};", cholonet)
            self.assertIn(f"proxy_ssl_verify on;", cholonet)

    def test_bank_apps_are_isolated_unpublished_and_only_proxy_routed(self):
        compose = (ROOT / "infra/compose.payment-security.yaml").read_text()
        for service, app_network in (
            ("bank-core:", "costa_app"),
            ("bank-core-sierra:", "sierra_app"),
            ("bank-core-oriente:", "oriente_app"),
        ):
            name = service[:-1]
            match = re.search(rf"(?ms)^  {re.escape(name)}:\n(.*?)(?=^  [^ ]|\Z)", compose)
            self.assertIsNotNone(match, name)
            section = match.group(1)
            self.assertIn(f"{app_network}:", section)
            self.assertIn("ports: !reset []", section)
            self.assertNotIn("network_app:", section)
        self.assertIn("\n  network:\n", compose)
        self.assertIn("network_app: {ipv4_address: 172.30.10.3}", compose)
        self.assertIn("cholonet_to_bank_tls:", compose)


if __name__ == "__main__":
    unittest.main()
