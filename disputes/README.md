# Disputes — laboratorio P21

Servicio aislado para estudiar reclamos sintéticos asociados a referencias de checkout. No contacta redes de pago ni modifica un ledger; ninguna respuesta representa una disputa financiera real.

## Docker only

Exportá `DISPUTES_DB_ADMIN_PASSWORD`, `DISPUTES_DB_APP_PASSWORD` y `DISPUTES_API_TOKEN` en el entorno local. El Compose falla cerrado si falta alguno.

```sh
docker compose -f disputes/compose.yaml up --build
docker compose -f disputes/compose.yaml --profile test run --rm disputes-test
sh infra/tests/p21_disputes_acceptance.sh
docker compose -f disputes/compose.yaml down -v
```

No se publican puertos. El rol `disputes_app` no puede crear objetos de esquema y solo recibe SELECT/INSERT/UPDATE sobre `disputes_state`.

## API

- `POST /v1/disputes` con `Idempotency-Key`, referencia sintética, razón y descripción.
- `POST /v1/disputes/{id}/transitions` con target, actor, reason y evidencia opcional. Las transiciones agregan eventos inmutables.
- `GET /v1/disputes?limit=50&offset=0` y `GET /v1/disputes/export?limit=50&offset=0` requieren bearer.
- `GET /health/live`, `GET /health/ready`, `GET /metrics`.

Estados: OPEN, EVIDENCE_REQUIRED, UNDER_REVIEW, RESOLVED_CUSTOMER y RESOLVED_MERCHANT. Los cambios terminales no se revierten. PostgreSQL conserva estado sintético mediante una fila JSONB. No se afirma exactly-once, ordering global, HA, PITR/WAL, RPO/RTO ni TLS/mTLS productivo.
