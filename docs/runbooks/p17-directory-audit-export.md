# Runbook P17 — auditoría del directorio

## Consulta

`GET /internal/v1/directory/audit?offset=0&limit=100` requiere `Authorization: Bearer <DIRECTORY_PORT_TOKEN>`. Se puede filtrar por `participant_id`.

## Exportación

`GET /internal/v1/directory/audit/export` devuelve CSV y el mismo bearer. El endpoint es interno y no publica puertos por defecto.

## Recuperación

Reiniciar `network` conserva `directory_key_history` en PostgreSQL. Una caída del almacenamiento produce un error controlado y no una exportación parcial. Tras restaurar la base se vuelve a consultar la fuente durable.
