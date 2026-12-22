# Phase 29 — P10: endurecimiento durable de webhook
Slice grande para cerrar las brechas de migración, replay y concurrencia detectadas después de P9, manteniendo el entorno educativo, sintético y Docker-only.

## Specs

1. "avanza con el siguiente issue con una PR grande".
2. El slice debe agrupar migración durable, replay, concurrencia, worker, pruebas, documentación y Docker en una única PR coherente.
3. Las issues, PR y commits de este slice deben estar en español.
4. La migración de replay debe ser explícita, repetible y compatible con una base existente sin borrar volúmenes ni datos.
5. La aceptación de firmas repetidas debe ser durable y no dejar una clave en memoria si falla la persistencia.
6. El límite de entregas por endpoint debe conservarse bajo concurrencia, con una política nombrada y una prueba Docker observable.
7. El worker debe confirmar o reprogramar únicamente el trabajo que conserva su lease, sin afirmar exactly-once ni ordering global.
8. Deben documentarse los límites educativos: at-least-once, deduplicación, idempotencia, sin dinero real ni garantías productivas.

## Tasks

- T1 (S1-S4): Versionar la migración durable de replay y añadir compatibilidad de actualización para instalaciones existentes; commit pendiente.
- T2 (S5-S7): Hacer atómica la admisión/capacidad, corregir el flujo anti-replay ante fallos y cercar confirmaciones del worker por lease; commit pendiente.
- T3 (S2-S8): Agregar pruebas unitarias/integración y aceptación Docker de migración repetida, replay fallido, concurrencia y reinicio del worker; commit pendiente.
- T4 (S1-S8): Actualizar OpenAPI, runbook, README, trazabilidad y Compose; abrir PR completa y registrar evidencia; commit pendiente.

## Log

- L1. "avanza con el siguiente issue con una PR grande"
- L2. El slice se enfoca en los hallazgos residuales de la revisión P9: migración de replay en despliegues existentes, carrera del límite de capacidad, poisoning de replay por fallo de base y fencing del worker.
