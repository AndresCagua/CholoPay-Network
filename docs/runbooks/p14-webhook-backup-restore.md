# P14 — backup y restore de webhooks

## Ejecución

```sh
sh infra/tests/p14_webhook_backup_restore.sh
```

El flujo crea un dump PostgreSQL custom, calcula SHA-256, restaura en una base sintética separada y rechaza un dump modificado. No borra `webhook-db` ni usa el socket Docker desde los contenedores.

## Límites

La prueba no afirma RPO/RTO, PITR/WAL, cifrado productivo, rotación de claves, alta disponibilidad ni consistencia cross-database. Es evidencia educativa sobre un volumen PostgreSQL sintético.
