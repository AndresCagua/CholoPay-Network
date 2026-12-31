"""Static S4 contract checks; do not generate or inspect private-key material."""

from pathlib import Path
import re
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

    def test_profile_does_not_mount_container_control_socket(self):
        compose = (ROOT / "infra/compose.payment-security.yaml").read_text()
        self.assertNotIn("/var/run/docker.sock", compose)


if __name__ == "__main__":
    unittest.main()
