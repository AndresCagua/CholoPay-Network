# Plan de pruebas P13 de webhooks

| Escenario | Runner | Evidencia |
|---|---|---|
| Migraciones repetidas | `p13_webhook_migration_check.py` | Registro V1/V2/V3 y datos preservados |
| Entrega durable | `p9_webhook_durable_acceptance.py` | Outbox, retries y DLQ |
| Duplicados concurrentes | `p11_webhook_concurrency_acceptance.py` | Una entrega y cuerpos idempotentes |
| Operación durable | `p12_webhook_operations_acceptance.py` | Replay, `lease_token` y recuperación |
| Integración completa | `p13_webhook_integral_acceptance.py` | Registro, entrega y métricas |

Todos los runners se ejecutan dentro de Compose. Ninguno usa el socket Docker ni afirma garantías productivas.
