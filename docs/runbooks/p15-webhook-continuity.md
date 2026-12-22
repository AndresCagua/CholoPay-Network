# P15 — continuidad operativa de webhooks

## Ejecución Docker

```sh
sh infra/tests/p15_webhook_continuity_acceptance.sh
```

El runner crea/verifica un backup, compara las superficies durables en una base temporal, recupera leases vencidos y comprueba observabilidad básica sin publicar puertos por defecto.

## Recuperación

`webhook-recover.sh` libera solo filas `processing` con `locked_at` anterior al timeout y un `lease_token` presente. El worker reclamante genera un nuevo token; un worker anterior no puede confirmar la fila.

## Límites

Es evidencia sintética local. No es una implementación productiva de RPO/RTO, PITR/WAL, HA, cifrado, exactly-once u ordering global.
