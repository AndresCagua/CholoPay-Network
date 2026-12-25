# ADR 0024 — Ciclo durable de disputas sintéticas

Estado: aceptado para el laboratorio educativo.

## Contexto

El laboratorio necesita enseñar reclamos posteriores a un checkout sin procesar dinero real ni modificar el ledger. El ciclo tiene que conservar actor, motivo y evidencia a través de reinicios.

## Decisión

Crear un servicio Docker aislado `disputes`, con estados explícitos y transiciones validadas. PostgreSQL conserva un snapshot JSONB del conjunto de casos y eventos. La API protege cambios y lecturas con bearer configurable y clave de idempotencia; el rol runtime de DB no puede alterar el esquema.

## Consecuencias

La persistencia permite ejercicios de replay y recuperación, pero no establece exactly-once, ordering global, HA ni garantías financieras. La evidencia de eventos se agrega y no se ofrece operación de edición o borrado.
