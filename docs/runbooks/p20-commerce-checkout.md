# Runbook P20

Levantar con `docker compose -f commerce/compose.yaml up --build`; configura `COMMERCE_READ_TOKEN`, `COMMERCE_DB_ADMIN_PASSWORD`, `COMMERCE_DB_MIGRATOR_PASSWORD` y `COMMERCE_DB_APP_PASSWORD` en un entorno local no versionado. Las tres contraseñas de PostgreSQL deben ser distintas. Para un volumen existente, sigue la [transición desde V1](../../commerce/README.md) antes de arrancar. Validar `/health/ready`, `/metrics`, autorización bearer, checkout idempotente, paginación y export CSV según `api/commerce.openapi.yaml` y `commerce/README.md`.

La prueba de outage debe ejecutarse solo en un proyecto sintético aislado: parar `commerce-db` antes de una mutación, confirmar que no se informa éxito ni se publica un cambio solo en memoria, recuperar la DB y comparar lectura/snapshot antes y después del reinicio. Registrar resultados y estado durable; no asumir que un timeout implica que la operación no se confirmó.

La aceptación sintética de T4 se reproduce con `bash infra/tests/p20_commerce_acceptance.sh`. Comprueba recuperación de estado (incluido el inventario), rollback, límites de `limit`/`offset`, CSV completo, autorización de listados y exportaciones y privilegios mínimos del rol runtime. Consulta los resultados y límites en [P20 T4](../../odd/tasks/phase-39-p20-commerce-checkout.md). No es una restauración desde backup.
