# P20 — checkout commerce durable

Issue: #37. Rama: `feat/p20-commerce-checkout-durable`.

- Contrato y persistencia PostgreSQL: `commerce/app.py`, `commerce/migrations/`, Compose.
- Lectura autorizada, paginación y exportación: endpoints y OpenAPI.
- Recuperación y observabilidad: readiness, metrics y runner Docker.
- Evidencia: suite `commerce/tests` y `infra/tests/p20_commerce_acceptance.sh`.
