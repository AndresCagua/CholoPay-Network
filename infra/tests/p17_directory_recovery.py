from pathlib import Path
script = Path('infra/tests/p17_directory_audit_acceptance.sh').read_text()
for marker in ('P17 DIRECTORY DURABLE PASS','P17 DIRECTORY RESTART RECOVERY PASS','P17 DIRECTORY AUTHORIZATION PASS','P17 DIRECTORY EXPORT PASS','P17 DIRECTORY OUTAGE PASS','P17 OBSERVABILITY PASS'):
    assert marker in script
print('P17 acceptance contract PASS')
