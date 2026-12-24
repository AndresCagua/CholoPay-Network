from pathlib import Path
text=Path('infra/tests/p18_reconciliation_acceptance.sh').read_text()
for marker in ('P18 RECONCILIATION DURABLE PASS','P18 RESTART RECOVERY PASS','P18 AUTHORIZATION PASS','P18 EXPORT PASS','P18 OUTAGE PASS','P18 OBSERVABILITY PASS'):
    assert marker in text
print('P18 acceptance contract PASS')
