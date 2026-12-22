# ADR 0017: backup y restore durable de webhooks

- Estado: aceptado para el laboratorio
- Fecha: 2026-12-22

P14 usa `pg_dump --format=custom` y `pg_restore` dentro de imágenes PostgreSQL de Compose. Cada dump tiene un checksum SHA-256; un backup corrupto se rechaza antes de restaurar. El restore de aceptación usa una base sintética separada para no mutar el origen.

Esta decisión no afirma RPO/RTO productivo, PITR/WAL, cifrado productivo, exactly-once ni ordering global.
