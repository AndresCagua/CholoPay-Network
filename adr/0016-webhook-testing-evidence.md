# ADR 0016: evidencia Docker del ciclo webhook

- Estado: aceptado para el laboratorio
- Fecha: 2026-12-22

Las pruebas P9, P11, P12 y P13 se ejecutan como servicios Compose aislados, consultan HTTP y PostgreSQL sintéticos y publican marcadores PASS. La evidencia no se extrapola a producción, exactly-once, orden global ni dinero real.
