# Phase 25 — P5 gateway mutation rate limiting
Fuente: issue `feat(p5): rate limit all gateway mutations`.
Alcance: extender el limitador local sintético existente a mutaciones públicas autenticadas del gateway.

## Specs

1. **S1 — Issue:** P5 gateway mutation rate limiting (`Closes #7`).
2. **S2 — Límite:** una ventana local por API key, con defaults/configuración actuales, `429`, `Retry-After` y `{error,message}`.
3. **S3 — Orden:** auth/scope se evalúa antes del rate limit; health y lecturas no se limitan accidentalmente.
4. **S4 — Seguridad funcional:** solicitudes rechazadas no mutan estado ni llaman downstream.
5. **S5 — Límites:** sin Redis/Kafka, límites globales/distribuidos, TLS, OAuth, dinero real ni claims productivos.

## Tasks

- T1 [S1-S5] Aplicar limiter a mutaciones públicas autenticadas y cubrir rutas preservadas. Ruta: gateway. Commit: pendiente.
- T2 [S1-S5] Ejecutar tests Docker y aceptación. Ruta: gateway + infra. Commit: pendiente.
- T3 [S1-S5] Review RDD aplicable, commit, PR y CodeRabbit. Ruta: Docker + GitHub. Commit: pendiente.

## Log

- L1. Usuario autorizó continuar con un nuevo slice y una PR por funcionalidad, usando una revisión CodeRabbit por PR.
- L2. El issue será aprobado automáticamente antes de crear rama por tratarse de una funcionalidad ya autorizada.
- L3. El worker extendió el limiter a payment-intent confirm, refunds, bill-payments, webhook endpoint creation y deliveries autenticadas; conservó auth antes del limiter, lecturas/health fuera y no-mutation en 429.
- L4. Verificación: `npm test --prefix gateway` pasó 16/16; `CHOLONET_HMAC_SECRET=local-test-only infra/tests/p5_rate_limiting_acceptance.sh` pasó con `P5 RATE LIMIT PASS: 201,201,429; retry-after; no limited mutation; 403; health=200`.
- L5. El contrato OpenAPI documenta `429`, `Retry-After` y `{error,message}` en todas las mutaciones limitadas de esta fase. El adaptador HTTP de comercio propaga un `429` de creación/confirmación de checkout sin convertirlo en `502`, conserva el pedido y la idempotencia, y mantiene sin cambios el adaptador sintético; las pruebas públicas de comercio cubren ambos reintentos.
