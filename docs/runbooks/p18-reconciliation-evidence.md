# Runbook P18 — evidencia de reconciliación

`GET /internal/v1/reconciliation/runs?offset=0&limit=100` lista ejecuciones y `GET /internal/v1/reconciliation/export` entrega CSV. Ambas rutas requieren el bearer de operador y permanecen privadas en Compose.

Una caída de PostgreSQL devuelve una respuesta controlada. Después de restaurar la base, las ejecuciones y diferencias siguen disponibles desde `reconciliation_run` y `reconciliation_difference`.
