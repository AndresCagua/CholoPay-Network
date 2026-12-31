import os
import subprocess
import tempfile
import unittest
from pathlib import Path

RUNNER = Path(__file__).resolve().with_name('run_p24_oidc_bank_acceptance.sh')


class P24BankAcceptanceSubnetTest(unittest.TestCase):
    def test_preflight_rejects_subnets_without_mutating_resources(self):
        cases = (
            (None, 'Refusing Docker subnet already in use: 10.255.30.0/24'),
            ('10.255.28.0/22', 'Refusing Docker subnet already in use: 10.255.28.0/22'),
            ('203.0.113.0/24', 'Refusing non-RFC1918 Docker subnet: 203.0.113.0/24'),
            ('10.239.251.0/24', 'Refusing subnet routed by host: 10.239.251.0/24'),
        )
        for subnet, error in cases:
            with self.subTest(subnet=subnet), tempfile.TemporaryDirectory() as directory:
                scratch = Path(directory)
                docker = scratch / 'docker'
                docker.write_text('''#!/bin/sh
case "$1 $2" in
  'network ls') echo fixture-network ;;
  'network inspect') [ "$3" = '--format' ] || exit 1; echo 10.255.30.0/24 ;;
  'container inspect'|'image inspect') exit 1 ;;
  *) printf '%s\\n' "$*" >> "$MUTATIONS"; exit 97 ;;
esac
''')
                ip = scratch / 'ip'
                ip.write_text('#!/bin/sh\necho "10.239.250.0/23 dev synthetic"\n')
                docker.chmod(0o700)
                ip.chmod(0o700)
                mutations = scratch / 'mutations'
                env = dict(os.environ, PATH=f'{scratch}:{os.environ["PATH"]}', MUTATIONS=str(mutations))
                env.pop('P24_BANK_ACCEPTANCE_SUBNET', None)
                if subnet is not None:
                    env['P24_BANK_ACCEPTANCE_SUBNET'] = subnet
                result = subprocess.run(['bash', str(RUNNER)], env=env, text=True,
                                        capture_output=True, timeout=10, check=False)
                self.assertEqual(result.returncode, 2)
                self.assertEqual(result.stdout, '')
                self.assertEqual(result.stderr, error + '\n')
                self.assertFalse(mutations.exists(), 'rejected network input mutated Docker resources')


if __name__ == '__main__':
    unittest.main()
