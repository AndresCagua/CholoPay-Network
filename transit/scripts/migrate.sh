#!/bin/sh
set -eu
: "${DB_URL:?DB_URL is required}"
python - <<'PY'
import os
from urllib.parse import urlparse
import psycopg
url=os.environ['DB_URL']
with psycopg.connect(url, autocommit=True) as conn:
    with conn.cursor() as cur:
        cur.execute("CREATE TABLE IF NOT EXISTS transit_schema_migrations (version text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())")
        cur.execute("INSERT INTO transit_schema_migrations(version) VALUES ('runtime-bootstrap') ON CONFLICT DO NOTHING")
print('P16 TRANSIT MIGRATION PASS')
PY
