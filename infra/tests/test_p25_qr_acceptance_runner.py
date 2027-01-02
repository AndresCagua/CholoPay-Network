import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

RUNNER = Path(__file__).resolve().with_name('run_p25_qr_acceptance.sh')
DATABASES = ('network-db', 'costa-db', 'sierra-db', 'oriente-db')
SERVICES = DATABASES + ('network', 'bank-core', 'bank-core-sierra', 'bank-core-oriente', 'phase18-seed')


class P25QrAcceptanceRunnerTest(unittest.TestCase):
    def test_pins_every_postgres_service_even_when_base_tag_differs(self):
        runner = RUNNER.read_text()
        image = re.search(r"^postgres_image='([^']+)'", runner, re.MULTILINE)
        self.assertIsNotNone(image, 'runner must declare its pinned PostgreSQL image')
        self.assertRegex(image.group(1), r'^postgres:17-alpine@sha256:[0-9a-f]{64}$')

        assignment = runner.index('base, target, project, postgres_image, *names = sys.argv[1:]')
        heredoc_start = runner.rfind("<<'PY'\n", 0, assignment) + len("<<'PY'\n")
        heredoc_end = runner.index('\nPY\n', assignment)
        transform = runner[heredoc_start:heredoc_end]
        base = {
            'services': {
                **{name: {'image': 'postgres:17-alpine', 'volumes': [], 'depends_on': {}}
                   for name in DATABASES},
                'network': {'image': 'network:base', 'volumes': [], 'depends_on': {}},
                'bank-core': {'image': 'bank-core:base', 'environment': {}, 'volumes': [], 'depends_on': {}},
                'bank-core-sierra': {'image': 'bank-core:base', 'build': {}, 'volumes': [], 'depends_on': {}},
                'bank-core-oriente': {'image': 'bank-core:base', 'build': {}, 'volumes': [], 'depends_on': {}},
                'phase18-seed': {'image': 'phase18-seed:base', 'volumes': [], 'depends_on': {}},
            }
        }

        with tempfile.TemporaryDirectory() as directory:
            base_path = Path(directory) / 'base.json'
            model_path = Path(directory) / 'model.json'
            base_path.write_text(json.dumps(base))
            result = subprocess.run(
                [sys.executable, '-', str(base_path), str(model_path), 'p25-test', image.group(1), *SERVICES],
                input=transform, text=True, capture_output=True, check=False, timeout=10,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            model = json.loads(model_path.read_text())

        for name in DATABASES:
            with self.subTest(service=name):
                self.assertEqual(model['services'][name]['image'], image.group(1))
                self.assertEqual(model['services'][name]['pull_policy'], 'never')


if __name__ == '__main__':
    unittest.main()
