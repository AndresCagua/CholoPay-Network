# Plan de pruebas P13 de webhooks

| Escenario | Runner | Evidencia |
|---|---|---|
| Migraciones repetidas | `p12_webhook_operations_acceptance.py`, `p13_webhook_migration_check.py` | Reaplicación V1/V2 sobre datos creados, registro V1/V2/V3, checksums y datos preservados |
| Entrega durable | `p9_webhook_durable_acceptance.py` | Outbox, segundo intento, agotamiento y DLQ |
| Duplicados concurrentes | `p11_webhook_concurrency_acceptance.py` | Una entrega y cuerpos idempotentes |
| Operación durable | `p12_webhook_operations_acceptance.py` | Duplicado, retry agotado, DLQ, recover idempotente, replay y `lease_token` |
| Integración completa | `p13_webhook_integral_acceptance.py` | Registro, entrega y métricas |

Todos los runners se ejecutan dentro de Compose. El escenario P13 mueve un lease sintético de A a B y comprueba que la confirmación de A afecta cero filas; no sustituye una prueba de disponibilidad productiva. Ninguno afirma garantías productivas.
