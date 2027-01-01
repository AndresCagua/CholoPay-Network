"""Behavioral tests for synthetic, persisted certificate generation coordination."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "infra/payment-security/rotation.sh"


class RotationLifecycleTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="payment-security-rotation-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.state, self.ca, self.trust = (self.root / name for name in ("state", "ca", "trust"))
        self.identities, self.acks = self.root / "identities", self.root / "acks"
        for directory in (self.state, self.ca, self.trust, self.identities, self.acks):
            directory.mkdir()
        self.env = {**os.environ, "ROTATION_STATE": str(self.state), "ROTATION_PROXIES": "alpha,beta",
                    "PAYMENT_CA_DIR": str(self.ca), "PAYMENT_TRUST_DIR": str(self.trust),
                    "PAYMENT_IDENTITIES_DIR": str(self.identities), "ROTATION_ACKS": str(self.acks),
                    "ROTATION_NOW": "100", "ROTATION_GRACE_SECONDS": "10"}
        subprocess.run(["/bin/sh", str(ROOT / "infra/payment-security/issue.sh")], env=self.env,
                       text=True, capture_output=True, check=True)

    def run_cli(self, *args, ok=True):
        result = subprocess.run(["/bin/sh", str(SCRIPT), *args], env=self.env,
                                text=True, capture_output=True, check=False)
        if ok:
            self.assertEqual(0, result.returncode, result.stderr)
        else:
            self.assertNotEqual(0, result.returncode, result.stdout)
        return result

    def serial(self, generation, identity):
        cert = self.state / f"generation-{generation}" / f"{identity}.crt"
        result = subprocess.run(["openssl", "x509", "-in", str(cert), "-noout", "-serial"],
                                text=True, capture_output=True, check=True)
        return result.stdout.strip().split("=", 1)[1].upper()

    def write_proof(self, proxy, generation=1, server=None, client=None, serial=None):
        expected = self.serial(generation, proxy) if serial is None else serial
        path = self.acks / proxy / f"generation-{generation}"
        path.parent.mkdir(exist_ok=True)
        path.write_text(f"generation={generation}\nserver_serial={expected if server is None else server}\n"
                        f"client_serial={expected if client is None else client}\n")

    def test_issuer_signed_crl_tracks_retired_leaves_cumulatively(self):
        crl = self.trust / "retired.crl.pem"
        self.assertTrue(crl.is_file())
        self.verify_crl()
        self.run_cli("init")
        first = self.state / "generation-0" / "alpha.crt"
        self.verify_leaf(first, ok=True)
        self.run_cli("rotate")
        generation_one = self.state / "generation-1" / "alpha.crt"
        self.verify_leaf(generation_one, ok=True)
        self.write_proof("alpha")
        self.write_proof("beta")
        self.env["ROTATION_NOW"] = "109"
        self.run_cli("retire")
        self.verify_leaf(first, ok=True)
        self.env["ROTATION_NOW"] = "110"
        self.run_cli("retire")
        self.verify_leaf(first, ok=False)
        self.verify_leaf(generation_one, ok=True)
        self.assertEqual(2, self.crl_revoked_count())
        self.run_cli("rotate")
        self.write_proof("alpha", generation=2)
        self.write_proof("beta", generation=2)
        self.env["ROTATION_NOW"] = "120"
        self.run_cli("retire")
        self.assertEqual(4, self.crl_revoked_count())
        self.verify_leaf(first, ok=False)
        self.verify_leaf(generation_one, ok=False)

    def verify_leaf(self, cert, ok):
        result = subprocess.run(["openssl", "verify", "-crl_check", "-CAfile", str(self.trust / "ca.crt"),
                                 "-CRLfile", str(self.trust / "retired.crl.pem"), str(cert)],
                                text=True, capture_output=True, check=False)
        self.assertEqual(ok, result.returncode == 0, result.stdout + result.stderr)
        return result

    def verify_crl(self):
        subprocess.run(["openssl", "crl", "-in", str(self.trust / "retired.crl.pem"),
                        "-noout", "-verify", "-CAfile", str(self.trust / "ca.crt")], check=True,
                       text=True, capture_output=True)

    def crl_revoked_count(self):
        result = subprocess.run(["openssl", "crl", "-in", str(self.trust / "retired.crl.pem"),
                                 "-noout", "-text"], check=True, text=True, capture_output=True)
        return result.stdout.count("Serial Number:")

    def test_rotation_waits_for_all_proofs_and_grace(self):
        self.run_cli("init")
        self.run_cli("rotate")
        self.write_proof("alpha")
        self.run_cli("retire")
        self.assertEqual("0", (self.state / "retired").read_text().strip())
        self.write_proof("beta")
        self.run_cli("retire")
        self.assertEqual("0", (self.state / "retired").read_text().strip())
        self.assert_generation(1)
        self.env["ROTATION_NOW"] = "110"
        self.run_cli("retire")
        self.assertEqual("1", (self.state / "retired").read_text().strip())
        self.assert_generation(0)
        self.assertNotEqual(self.serial(0, "alpha"), self.serial(1, "alpha"))
        for generation in (0, 1):
            cert = self.state / f"generation-{generation}" / "alpha.crt"
            subject = subprocess.run(["openssl", "x509", "-in", str(cert), "-noout", "-subject",
                                      "-nameopt", "RFC2253"], check=True, capture_output=True, text=True)
            self.assertEqual(subject.stdout.strip(), "subject=CN=alpha")

    def test_rotation_uses_unique_staging_when_a_prior_pid_path_exists(self):
        self.run_cli("init")
        env = {**self.env, "ROTATION_SCRIPT": str(SCRIPT)}
        command = """
        pid=$$
        mkdir -p "$ROTATION_STATE/.generation-1.tmp.$pid" \
          "$PAYMENT_IDENTITIES_DIR/alpha/.generation-1.tmp.$pid" \
          "$PAYMENT_IDENTITIES_DIR/beta/.generation-1.tmp.$pid"
        printf partial > "$ROTATION_STATE/.generation-1.tmp.$pid/partial.key"
        exec /bin/sh "$ROTATION_SCRIPT" rotate
        """
        result = subprocess.run(["/bin/sh", "-c", command], env=env, text=True,
                                capture_output=True, check=False)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue((self.state / "generation-1" / "alpha.crt").is_file())
        self.assertTrue((self.identities / "alpha" / "generation-1" / "alpha.key").is_file())
        # A concurrent or interrupted process's staging path is never removed or reused.
        self.assertTrue(any(path.is_dir() and (path / "partial.key").is_file()
                            for path in self.state.glob(".generation-1.tmp.*")))
        self.assertTrue(any(path.is_dir() for path in self.identities.joinpath("alpha").glob(".generation-1.tmp.*")))

    def test_pending_generation_is_republished_without_allocating_another(self):
        self.run_cli("init")
        self.run_cli("rotate")
        (self.state / "current").write_text("0\n")
        (self.identities / "alpha" / "current").write_text("0\n")
        self.run_cli("rotate")
        self.assertEqual("1", (self.state / "current").read_text().strip())
        self.assertEqual("1", (self.identities / "alpha" / "current").read_text().strip())
        self.assertFalse((self.state / "generation-2").exists())

    def test_proofs_must_match_generation_and_both_expected_leaf_serials(self):
        self.run_cli("init")
        self.run_cli("rotate")
        self.write_proof("alpha", server="00")
        self.write_proof("beta")
        self.env["ROTATION_NOW"] = "110"
        self.run_cli("retire")
        self.assertEqual("0", (self.state / "retired").read_text().strip())
        self.write_proof("alpha", client="00")
        self.run_cli("retire")
        self.assertEqual("0", (self.state / "retired").read_text().strip())
        self.write_proof("alpha")
        self.run_cli("retire")
        self.assertEqual("1", (self.state / "retired").read_text().strip())

    def test_per_proxy_volume_only_contains_its_own_identity(self):
        self.run_cli("init")
        for proxy in ("alpha", "beta"):
            volume = self.identities / proxy / "generation-0"
            self.assertTrue((volume / f"{proxy}.crt").is_file())
            self.assertTrue((volume / f"{proxy}.key").is_file())
            other = "beta" if proxy == "alpha" else "alpha"
            self.assertFalse((volume / f"{other}.key").exists())
            self.assertEqual("0", (self.identities / proxy / "current").read_text().strip())

    def assert_generation(self, generation):
        for identity in ("alpha", "beta"):
            cert, key = self.state / f"generation-{generation}" / f"{identity}.crt", self.state / f"generation-{generation}" / f"{identity}.key"
            cert_pub = subprocess.run(["openssl", "x509", "-in", str(cert), "-pubkey", "-noout"],
                                      text=True, capture_output=True, check=True).stdout
            key_pub = subprocess.run(["openssl", "pkey", "-in", str(key), "-pubout"],
                                     text=True, capture_output=True, check=True).stdout
            self.assertEqual(cert_pub, key_pub)


if __name__ == "__main__":
    unittest.main()
