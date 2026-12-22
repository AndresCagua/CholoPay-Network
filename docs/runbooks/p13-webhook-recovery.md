# Recuperación P13 de webhooks

1. Consultar `/v1/webhook-endpoints/{id}/deliveries/metrics`.
2. Consultar la DLQ antes de mutar.
3. Usar `retry` solo para estados permitidos y con `Idempotency-Key`.
4. Usar `recover` para una entrega `dead_lettered` con una cabecera `Idempotency-Key` única y conservar su auditoría.
5. Repetir el acceptance Docker P9/P11/P12/P13.

La recuperación es sintética y local; no reemplaza un runbook productivo ni afirma ordering global.
