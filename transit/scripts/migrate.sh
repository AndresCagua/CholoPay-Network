#!/bin/sh
set -eu
: "${DB_URL:?DB_URL is required}"
python - <<'PY'
import os
import pathlib
import psycopg
url = os.environ['DB_URL']
sql = pathlib.Path('/app/migrations/V2__transit_durable_recovery.sql').read_text()
with psycopg.connect(url, autocommit=True) as conn:
    with conn.cursor() as cur:
        cur.execute(sql)
print('P16 TRANSIT MIGRATION PASS')
PY
