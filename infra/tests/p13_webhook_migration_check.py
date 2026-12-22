import os
import psycopg

url = os.environ['DATABASE_URL']
with psycopg.connect(url) as connection:
    with connection.cursor() as cursor:
        cursor.execute('SELECT version, checksum FROM webhook_schema_migrations ORDER BY version')
        rows = cursor.fetchall()
        assert rows == [
            ('V1__webhooks_durables.sql', 'schema-p9'),
            ('V2__webhooks_durable_hardening.sql', 'schema-p10'),
            ('V3__webhooks_migration_registry.sql', 'schema-p13'),
        ]
print('P13 MIGRATION REGISTRY PASS')
