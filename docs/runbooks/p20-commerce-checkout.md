# Runbook P20

Levantar con `docker compose -f commerce/compose.yaml up --build`; proveer `COMMERCE_READ_TOKEN` y credenciales admin/migrator por entorno local no versionado, nunca por defecto ni en el repositorio. Validar `/health/ready`, `/metrics`, autorización bearer, checkout idempotente, paginación y export CSV según `api/commerce.openapi.yaml` y `commerce/README.md`.

La prueba de outage debe ejecutarse solo en un proyecto sintético aislado: parar `commerce-db` antes de una mutación, confirmar que no se informa éxito ni se publica un cambio solo en memoria, recuperar la DB y comparar lectura/snapshot antes y después del reinicio. Registrar resultados y estado durable; no asumir que un timeout implica que la operación no se confirmó.

La aceptación integral de los findings de revisión está pendiente en `odd/tasks/phase-39-p20-commerce-checkout.md` T4. Comprobar persistencia/rollback, límites de `limit`/`offset`, el alcance exacto de CSV (actualmente total, no paginado), autenticación sin token predeterminado y privilegios mínimos del rol runtime. El merge PR #38 no cierra T4.
