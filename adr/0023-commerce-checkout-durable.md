# ADR 0023 — Checkout commerce durable

Estado: aceptado para el laboratorio sintético.

Commerce conserva un snapshot JSONB en PostgreSQL y lo actualiza después de mutaciones válidas. La decisión permite demostrar reinicio y outage sin afirmar garantías financieras, exactly-once o alta disponibilidad.
