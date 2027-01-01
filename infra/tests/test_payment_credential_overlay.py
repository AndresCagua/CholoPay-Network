import json
import os
import shutil
import subprocess
import unittest
from pathlib import Path

INFRA = Path(__file__).resolve().parents[1]
BASE = INFRA / "compose.yaml"
OVERLAY = INFRA / "compose.payment-credentials.yaml"


@unittest.skipUnless(shutil.which("docker"), "Docker Compose is required for effective-profile acceptance")
class PaymentCredentialOverlayTests(unittest.TestCase):
    def compose_config(self, *files, profile=None):
        command = ["docker", "compose"]
        for path in files:
            command.extend(["-f", str(path)])
        for active_profile in profile or []:
            command.extend(["--profile", active_profile])
        command.extend(["config", "--format", "json"])
        env = os.environ.copy()
        env["OPERATOR_CONSOLE_TOKEN"] = "synthetic-acceptance-only"
        env["CHOLONET_HMAC_SECRET"] = "synthetic-hmac-fixture-only"
        result = subprocess.run(command, cwd=INFRA, env=env, text=True, capture_output=True, check=False)
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)

    def test_overlay_is_opt_in_isolated_and_wires_consumers(self):
        baseline = self.compose_config(BASE)
        combined = self.compose_config(BASE, OVERLAY, profile=["payment-credentials"])
        self.assertNotIn("payment-credentials-rotation", baseline["services"])
        rotation = combined["services"]["payment-credentials-rotation"]
        self.assertEqual(["payment-credentials"], rotation["profiles"])
        rotation_volume = next(volume for volume in rotation["volumes"] if volume["target"] == "/credentials")
        self.assertEqual("payment-credentials-data", rotation_volume["source"])
        self.assertEqual(
            "bank-to-network,network-to-costa,network-to-sierra,network-to-oriente",
            rotation["environment"]["ROTATION_SCOPES"],
        )
        self.assertEqual("0:10001", rotation["user"])
        self.assertEqual("10001", rotation["environment"]["ROTATION_READER_GID"])
        startup = rotation["command"][-1]
        self.assertIn("rotate-adapter-credentials.py init", startup)
        init_command = startup.split("while :", 1)[0]
        self.assertIn("|| exit $$?", init_command)
        self.assertNotIn("if [ ! -e /credentials/bank-to-network.json ]", startup)
        self.assertEqual(["payment-credentials"], combined["services"]["payment-credentials-reader"]["profiles"])
        reader_mount = combined["services"]["payment-credentials-reader"]["volumes"][0]
        self.assertTrue(reader_mount["read_only"])
        self.assertEqual("payment-credentials-data", reader_mount["source"])

        receiver_key_files = ",".join([
            "00000000-0000-4000-8000-000000000101=/credentials/network-to-costa.json",
            "00000000-0000-4000-8000-000000000102=/credentials/network-to-sierra.json",
            "00000000-0000-4000-8000-000000000103=/credentials/network-to-oriente.json",
        ])
        expected_consumers = {
            "network": {"CHOLONET_HMAC_KEY_FILE": "/credentials/bank-to-network.json",
                        "BANK_RECEIVER_KEY_FILES": receiver_key_files},
            "bank-core": {"CHOLONET_HMAC_KEY_FILE": "/credentials/bank-to-network.json",
                          "NETWORK_ADAPTER_HMAC_KEY_FILE": "/credentials/network-to-costa.json"},
            "bank-core-sierra": {"CHOLONET_HMAC_KEY_FILE": "/credentials/bank-to-network.json",
                                 "NETWORK_ADAPTER_HMAC_KEY_FILE": "/credentials/network-to-sierra.json"},
            "bank-core-oriente": {"CHOLONET_HMAC_KEY_FILE": "/credentials/bank-to-network.json",
                                  "NETWORK_ADAPTER_HMAC_KEY_FILE": "/credentials/network-to-oriente.json"},
        }
        for service_name, expected_environment in expected_consumers.items():
            service = combined["services"][service_name]
            for variable, expected_value in expected_environment.items():
                self.assertEqual(expected_value, service["environment"].get(variable), f"{service_name}.{variable}")
            credential_mount = next(
                (volume for volume in service.get("volumes", []) if volume["target"] == "/credentials"), None
            )
            self.assertIsNotNone(credential_mount, f"{service_name} credential volume")
            self.assertTrue(credential_mount["read_only"], f"{service_name} credential volume")
            self.assertEqual("payment-credentials-data", credential_mount["source"])
            if service_name in {"network", "bank-core", "bank-core-sierra", "bank-core-oriente"}:
                self.assertIn("10001", service.get("group_add", []), f"{service_name} key-reader group")

        for service_name, baseline_service in baseline["services"].items():
            merged_service = combined["services"][service_name]
            if service_name not in expected_consumers:
                self.assertEqual(baseline_service, merged_service, service_name)
                continue
            baseline_copy = json.loads(json.dumps(baseline_service))
            merged_copy = json.loads(json.dumps(merged_service))
            baseline_environment = baseline_copy.setdefault("environment", {})
            merged_environment = merged_copy.setdefault("environment", {})
            for variable, expected_value in expected_consumers[service_name].items():
                self.assertEqual(expected_value, merged_environment.pop(variable), f"{service_name}.{variable}")
                baseline_environment.pop(variable, None)
            self.assertEqual(baseline_environment, merged_environment, f"{service_name} other environment")
            if service_name == "network" or service_name.startswith("bank-core"):
                baseline_groups = baseline_copy.pop("group_add", []) or []
                merged_groups = merged_copy.pop("group_add", []) or []
                self.assertEqual(set(baseline_groups) | {"10001"}, set(merged_groups), f"{service_name} groups")
            baseline_volumes = baseline_copy.get("volumes", [])
            merged_volumes = merged_copy.get("volumes", [])
            credential_mount = next(
                volume for volume in merged_volumes
                if volume["source"] == "payment-credentials-data" and volume["target"] == "/credentials"
            )
            merged_volumes.remove(credential_mount)
            self.assertEqual(baseline_volumes, merged_volumes, f"{service_name} other volumes")
            baseline_copy["volumes"] = baseline_volumes
            merged_copy["volumes"] = merged_volumes
            self.assertEqual(baseline_copy, merged_copy, service_name)


if __name__ == "__main__":
    unittest.main()
