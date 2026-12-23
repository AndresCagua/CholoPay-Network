# P15 — continuidad operativa de webhooks

## Ejecución Docker

```sh
sh infra/tests/p15_webhook_continuity_acceptance.sh
```

El runner crea/verifica un backup, compara fingerprints deterministas de las superficies durables en una base temporal, valida el registro V1–V3 y comprueba observabilidad real sin publicar puertos por defecto. También conserva el estado previo de `webhook-worker`.

## Recuperación

Uso independiente dentro del contenedor de herramientas:

```sh
docker compose -f infra/compose.yaml --profile acceptance run --rm webhook-recover
```

`webhook-recover.sh` libera solo filas `processing` con `locked_at` anterior al timeout y un `lease_token` presente. Devuelve JSON con `recovered`, `rejected` (leases vencidos sin fencing token) y `pending`. Las filas excluidas no se modifican; el worker reclamante genera un nuevo token y un worker anterior no puede confirmar la fila.

El verificador rechaza que `TARGET_DATABASE` sea la base fuente y elimina únicamente una base que haya creado correctamente.

## Límites

Es evidencia sintética local. No es una implementación productiva de RPO/RTO, PITR/WAL, HA, cifrado, exactly-once u ordering global.
