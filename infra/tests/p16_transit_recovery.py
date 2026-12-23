"""Smoke checks for the P16 transit durable acceptance contract."""
import pathlib

text = pathlib.Path('infra/tests/p16_transit_durable_acceptance.sh').read_text()
for marker in ('P16 TRANSIT DURABLE PASS', 'P16 TRANSIT RESTART RECOVERY PASS', 'P16 TRANSIT REPLAY IDEMPOTENCY PASS', 'P16 TRANSIT OUTAGE PASS', 'P16 OBSERVABILITY PASS'):
    assert marker in text
print('P16 acceptance contract PASS')
