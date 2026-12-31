import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "rotate-adapter-credentials.py"


class RotationCliTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name) / "keys"

    def run_cli(self, *args, expected=0):
        result = subprocess.run(
            [sys.executable, str(SCRIPT), *map(str, args)],
            text=True, capture_output=True, check=False,
        )
        self.assertEqual(expected, result.returncode, result.stderr)
        self.assertEqual("", result.stdout)
        return result

    def test_init_tick_overlap_retirement_and_restart(self):
        self.run_cli("init", "--directory", self.root, "--scopes", "sender-a,receiver-b", "--grace", "10", "--now", "100")
        first = json.loads((self.root / "sender-a.json").read_text())
        self.assertEqual(first["active"], first["previous"])
        self.assertEqual(0o600, (self.root / "sender-a.json").stat().st_mode & 0o777)
        self.assertNotEqual(first["active"], json.loads((self.root / "receiver-b.json").read_text())["active"])
        self.run_cli("tick", "--directory", self.root, "--grace", "10", "--now", "105")
        self.assertEqual(first, json.loads((self.root / "sender-a.json").read_text()))
        self.run_cli("tick", "--directory", self.root, "--grace", "10", "--now", "110")
        overlap = json.loads((self.root / "sender-a.json").read_text())
        self.assertNotEqual(overlap["active"], overlap["previous"])
        self.run_cli("tick", "--directory", self.root, "--grace", "10", "--now", "110")
        self.assertEqual(overlap, json.loads((self.root / "sender-a.json").read_text()))
        self.run_cli("tick", "--directory", self.root, "--grace", "10", "--now", "120")
        rotated_again = json.loads((self.root / "sender-a.json").read_text())
        self.assertNotEqual(overlap["active"], rotated_again["active"])
        self.assertEqual(overlap["active"], rotated_again["previous"])

    def test_reader_group_can_read_active_keys_across_rotation(self):
        reader_gid = os.getgid()
        self.run_cli(
            "init", "--directory", self.root, "--scopes", "receiver-a", "--grace", "10", "--now", "100",
            "--reader-gid", reader_gid,
        )
        credential = self.root / "receiver-a.json"
        schedule = self.root / ".receiver-a.schedule.json"
        self.assertEqual(reader_gid, self.root.stat().st_gid)
        self.assertEqual(0o750, self.root.stat().st_mode & 0o777)
        self.assertEqual(reader_gid, credential.stat().st_gid)
        self.assertEqual(0o640, credential.stat().st_mode & 0o777)
        self.assertEqual(0o600, schedule.stat().st_mode & 0o777)

        self.run_cli(
            "tick", "--directory", self.root, "--grace", "10", "--now", "110", "--reader-gid", reader_gid,
        )
        self.assertEqual(reader_gid, credential.stat().st_gid)
        self.assertEqual(0o640, credential.stat().st_mode & 0o777)
        self.assertNotEqual(
            json.loads(credential.read_text())["active"],
            json.loads(credential.read_text())["previous"],
        )

    def test_negative_reader_group_fails_without_creating_state(self):
        result = self.run_cli(
            "init", "--directory", self.root, "--scopes", "receiver-a", "--grace", "10", "--now", "100",
            "--reader-gid", -1, expected=2,
        )
        self.assertEqual("rotation refused: reader group must not be negative\n", result.stderr)
        self.assertFalse(self.root.exists())

    def test_malformed_managed_file_fails_closed_without_rewrite(self):
        self.run_cli("init", "--directory", self.root, "--scopes", "a", "--grace", "10", "--now", "100")
        target = self.root / "a.json"
        target.write_text('{"active":"broken"}\n')
        before = target.read_bytes()
        self.run_cli("tick", "--directory", self.root, "--grace", "10", "--now", "101", expected=2)
        self.assertEqual(before, target.read_bytes())

    def test_init_is_idempotent_for_complete_scopes(self):
        self.run_cli("init", "--directory", self.root, "--scopes", "a", "--grace", "10", "--now", "100")
        credential = self.root / "a.json"
        schedule = self.root / ".a.schedule.json"
        credential_before = credential.read_bytes()
        schedule_before = schedule.read_bytes()
        self.run_cli("init", "--directory", self.root, "--scopes", "a", "--grace", "10", "--now", "101")
        self.assertEqual(credential_before, credential.read_bytes())
        self.assertEqual(schedule_before, schedule.read_bytes())

    def test_init_repairs_partial_setup_and_preserves_existing_keys(self):
        self.run_cli("init", "--directory", self.root, "--scopes", "a", "--grace", "10", "--now", "100")
        credential = self.root / "a.json"
        schedule = self.root / ".a.schedule.json"
        credential_before = credential.read_bytes()
        schedule.unlink()  # Simulate interruption after the credential write.

        self.run_cli("init", "--directory", self.root, "--scopes", "a,b", "--grace", "10", "--now", "101")

        self.assertEqual(credential_before, credential.read_bytes())
        self.assertEqual({"next": 111}, json.loads(schedule.read_text()))
        new_key = json.loads((self.root / "b.json").read_text())
        self.assertEqual(new_key["active"], new_key["previous"])
        self.assertNotEqual(new_key["active"], json.loads(credential.read_text())["active"])
        self.assertEqual({"next": 111}, json.loads((self.root / ".b.schedule.json").read_text()))

    def test_init_recovers_pending_key_when_credential_is_missing(self):
        self.run_cli("init", "--directory", self.root, "--scopes", "a", "--grace", "10", "--now", "100")
        credential = self.root / "a.json"
        schedule = self.root / ".a.schedule.json"
        pending = {"active": "b" * 64, "previous": "a" * 64}
        schedule.write_text(json.dumps({"next": 110, "pending": pending}) + "\n")
        credential.unlink()  # Simulate interruption after recording the pending transition.

        self.run_cli("init", "--directory", self.root, "--scopes", "a", "--grace", "10", "--now", "101")

        self.assertEqual(pending, json.loads(credential.read_text()))
        self.assertEqual({"next": 110}, json.loads(schedule.read_text()))

    def test_tick_recovers_pending_key_when_credential_is_missing(self):
        self.run_cli("init", "--directory", self.root, "--scopes", "a", "--grace", "10", "--now", "100")
        credential = self.root / "a.json"
        schedule = self.root / ".a.schedule.json"
        pending = {"active": "b" * 64, "previous": "a" * 64}
        schedule.write_text(json.dumps({"next": 110, "pending": pending}) + "\n")
        credential.unlink()  # Simulate interruption after recording the pending transition.

        self.run_cli("tick", "--directory", self.root, "--grace", "10", "--now", "100")

        self.assertEqual(pending, json.loads(credential.read_text()))
        self.assertEqual({"next": 110}, json.loads(schedule.read_text()))


if __name__ == "__main__":
    unittest.main()
