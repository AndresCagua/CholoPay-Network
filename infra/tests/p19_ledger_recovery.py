from pathlib import Path
text=Path('infra/tests/p19_ledger_read_acceptance.sh').read_text()
for marker in ('P19 LEDGER READ PASS','P19 PAGINATION PASS','P19 AUTHORIZATION PASS','P19 EXPORT PASS','P19 OUTAGE PASS','P19 OBSERVABILITY PASS'):
    assert marker in text
print('P19 acceptance contract PASS')
