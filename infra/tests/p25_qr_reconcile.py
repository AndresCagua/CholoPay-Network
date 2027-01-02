#!/usr/bin/env python3
"""Verify and read back a targeted reconciliation in the isolated P25 fixture."""
import json
import os
import sys
import time
from urllib.request import Request, urlopen
from uuid import UUID


def call(path, method, expected):
    request = Request(
        f'http://network:8080/internal/v1/reconciliation/runs{path}',
        headers={'Authorization': 'Bearer ' + os.environ['OPERATOR_CONSOLE_TOKEN']},
        method=method,
    )
    with urlopen(request, timeout=5) as response:
        if response.status != expected:
            raise RuntimeError(f'{method} reconciliation: expected {expected}, got {response.status}')
        return json.load(response)


def clean(run):
    return run['DifferenceCount'] == 0 and run['Differences'] in (None, [])


def reconcile(transfer):
    deadline = time.monotonic() + 15
    while True:
        run = call(f'?transfer_id={transfer}', 'POST', 201)
        if clean(run):
            break
        codes = [difference['Code'] for difference in (run['Differences'] or [])]
        if not codes or set(codes) - {'DELIVERY_PENDING'} or time.monotonic() >= deadline:
            raise RuntimeError(f'Unresolved reconciliation for {transfer}: {codes}')
        time.sleep(1)

    run_id = UUID(run['RunID'])
    persisted = call(f'/{run_id}', 'GET', 200)
    if persisted['RunID'] != str(run_id) or not clean(persisted):
        raise RuntimeError(f'Unexpected persisted reconciliation for {transfer}')
    print(f'Persisted reconciliation for {transfer}: {run_id}, 0 differences')


if __name__ == '__main__':
    if len(sys.argv) != 3:
        raise SystemExit('Expected exactly two transfer IDs, one per restart phase')
    transfers = [UUID(value) for value in sys.argv[1:]]
    if len(set(transfers)) != len(transfers):
        raise SystemExit('Expected distinct transfer IDs for the two restart phases')
    for transfer in transfers:
        reconcile(transfer)
