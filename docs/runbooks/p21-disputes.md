# Runbook P21 — disputas

1. Exportá las tres variables requeridas (`DISPUTES_DB_ADMIN_PASSWORD`, `DISPUTES_DB_APP_PASSWORD`, `DISPUTES_API_TOKEN`) en el shell local.
2. Ejecutá `docker compose -f disputes/compose.yaml up --build -d`.
3. Como Compose no publica el puerto del servicio al host, usá un contenedor cliente en la red del proyecto, por ejemplo `docker run --rm --network cholopay-disputes_default curlimages/curl:8.10.1 -fsS http://disputes:8082/health/live`. Validá de la misma manera `/health/ready`; readiness debe devolver 503 cuando PostgreSQL esté fuera.
4. Usá una credencial bearer y claves de idempotencia distintas para crear un caso y aplicar una transición.
5. Reiniciá `disputes`; repetí la creación con su misma clave y comprobá mismo ID, estado y eventos.
6. `sh infra/tests/p21_disputes_acceptance.sh` automatiza lectura paginada, CSV, autorización, pérdida y recuperación de conexión.
7. Bajá el entorno con `docker compose -f disputes/compose.yaml down -v` para eliminar el estado sintético de laboratorio.
