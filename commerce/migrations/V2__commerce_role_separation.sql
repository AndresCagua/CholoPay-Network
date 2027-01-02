-- Additive grants for deployments that already applied V1 as the administrator.
-- The migration login may apply DDL; the application login receives only the
-- operations required by CommerceStore's single-row snapshot persistence.
GRANT CONNECT ON DATABASE commerce TO commerce_migrator, commerce_app;
GRANT USAGE, CREATE ON SCHEMA public TO commerce_migrator;
GRANT USAGE ON SCHEMA public TO commerce_app;
GRANT SELECT, INSERT, UPDATE ON TABLE commerce_state TO commerce_app;
