# Ciclo completo de webhooks P9–P15

La PR #28 reúne la evidencia ejecutable del ciclo completo, aunque P9–P14 ya estén mergeadas en `main`:

```sh
sh infra/tests/webhook_full_lifecycle_acceptance.sh
```

El wrapper ejecuta, en orden y sin ocultar fallos, las regresiones P9/P10/P11/P12/P13, la aceptación P14 y la aceptación P15. La salida final `WEBHOOK FULL LIFECYCLE PASS` solo aparece si todos los runners terminan correctamente.

El ciclo conserva las garantías declaradas: at-least-once, deduplicación, idempotencia, retries, DLQ, replay, fencing, backup verificable y recuperación de leases. No afirma exactly-once, ordering global, RPO/RTO, PITR/WAL, HA, TLS/mTLS productivo ni dinero real.
