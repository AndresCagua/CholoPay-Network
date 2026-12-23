# Runbook P16 — tránsito durable

## Arranque

```sh
docker compose -f infra/compose.yaml up -d transit-db transit-migrator transit
```

No se publican puertos por defecto. `transit-db` usa un volumen aislado y `transit-migrator` aplica el esquema antes del servicio.

## Aceptación

```sh
sh infra/tests/p16_transit_durable_acceptance.sh
```

La salida esperada contiene `P16 TRANSIT DURABLE PASS`, `P16 TRANSIT RESTART RECOVERY PASS`, `P16 TRANSIT REPLAY IDEMPOTENCY PASS`, `P16 TRANSIT OUTAGE PASS` y `P16 OBSERVABILITY PASS`.

## Recuperación

Reiniciar `transit` conserva registros en PostgreSQL. Repetir una idempotency key con el mismo payload devuelve la intención existente; cambiar el payload devuelve `409`. Repetir un evento con el mismo `event_id` devuelve el resultado existente. No se debe interpretar esto como exactly-once.
