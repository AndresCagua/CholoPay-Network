\getenv admin_password PGPASSWORD
\getenv migrator_password COMMERCE_DB_MIGRATOR_PASSWORD
\getenv app_password COMMERCE_DB_APP_PASSWORD
SELECT :'admin_password' <> :'migrator_password'
   AND :'admin_password' <> :'app_password'
   AND :'migrator_password' <> :'app_password' AS distinct_passwords \gset
\if :distinct_passwords
\else
DO $$ BEGIN RAISE EXCEPTION 'Commerce database passwords must be distinct'; END $$;
\endif

BEGIN;
SELECT format('CREATE ROLE %I NOLOGIN', role_name)
FROM (VALUES ('commerce_migrator'), ('commerce_app')) AS roles(role_name)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = role_name) \gexec

ALTER ROLE commerce_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'migrator_password';
ALTER ROLE commerce_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'app_password';
REVOKE CREATE ON SCHEMA public FROM PUBLIC, commerce_app;
GRANT USAGE, CREATE ON SCHEMA public TO commerce_migrator;
GRANT CONNECT ON DATABASE commerce TO commerce_migrator, commerce_app;

DO $$
BEGIN
    IF to_regclass('public.commerce_state') IS NOT NULL THEN
        ALTER TABLE public.commerce_state OWNER TO commerce_migrator;
        REVOKE ALL ON TABLE public.commerce_state FROM commerce_app;
    END IF;
END;
$$;
COMMIT;
