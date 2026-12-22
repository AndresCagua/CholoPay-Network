# CholoPay gateway sandbox

Pasarela pública de Node.js/TypeScript exclusiva para Docker (`cholopay-gateway`). Proporciona claves API sintéticas con alcances y un flujo de intenciones de pago en memoria, únicamente para el comportamiento del entorno aislado.

## Ejecución

Construye y ejecuta la imagen desde la raíz del repositorio:

```sh
docker build -f gateway/Dockerfile -t cholopay-gateway ./gateway
docker run --rm -p 8090:8090 cholopay-gateway
```

La compilación de Docker ejecuta la suite de pruebas focalizadas antes de producir la etapa de ejecución. No se requiere instalar Node.js en el host.

## Autenticación sintética

Envía `X-Api-Key` en cada ruta protegida. Estas claves, exclusivas de desarrollo, son deliberadamente sintéticas y no son credenciales:

| Key | Scopes |
| --- | --- |
| `sk_sandbox_merchant_rw` | `payment:read`, `payment:write`, `webhook:read`, `webhook:write` |
| `sk_sandbox_merchant_ro` | `payment:read`, `webhook:read` |

Las claves ausentes o desconocidas devuelven `401`; una clave conocida sin el alcance de la ruta devuelve `403`. Las claves se conservan en memoria y no deben usarse fuera del entorno aislado. Las mutaciones públicas autenticadas (`POST`, incluidas facturación, confirmaciones, reembolsos y webhooks) comparten un límite local por API key; las lecturas y los endpoints de salud quedan fuera. El límite usa `RATE_LIMIT_MAX_REQUESTS` (por defecto `2`) y `RATE_LIMIT_WINDOW_SECONDS` (por defecto `60`), responde `429` con `{error,message}` y `Retry-After`, y no es distribuido ni una protección productiva.

## Intenciones de pago sintéticas

`POST /v1/payment-intents` (`payment:write`) crea en memoria una intención a partir de `amount_minor`, la `currency` en mayúsculas de tres letras, `merchant_order_id` y `description` opcional. Las intenciones nuevas comienzan en `requires_confirmation` y reciben el identificador sintético `pi_sandbox_...`.

Cada solicitud de creación y confirmación requiere una cabecera `Idempotency-Key`. Repetir la misma clave con la misma carga JSON reproduce la respuesta original; reutilizarla con una carga diferente devuelve `409 idempotency_key_conflict`.

- `GET /v1/payment-intents/{id}` (`payment:read`) consulta el estado sintético actual.
- `POST /v1/payment-intents/{id}/confirm` (`payment:write`) transiciona de `requires_confirmation` a `succeeded`.
- `POST /v1/refunds` (`payment:write`) acepta `{ "payment_intent_id": "pi_sandbox_...", "amount_minor": 2500, "currency": "USD"` }` solo después de que la intención esté en `succeeded`. Este entorno aislado acotado admite un reembolso completo por intención, devuelve `201` con `status: succeeded`, y nunca escribe un diario. Reutilizar una clave de idempotencia con otra carga devuelve `409`; un segundo reembolso para la misma intención devuelve `409 refund_conflict`.

## Proyección y flujo de obligaciones sintéticas

`GET /v1/participants/{participantId}/obligations` (`payment:read`) agrega obligaciones de utilities y tránsito mediante sus APIs HTTP internas. La pasarela no accede a bases de datos; devuelve únicamente una proyección delimitada por el participante solicitado y responde `502` si algún facturador no está disponible.

`POST /v1/bill-payments` acepta obligaciones de utilities (`electricity`, `water`, `internet`, `mobile`) o tránsito (`biller: transit`, `obligation_id`) mediante URLs internas configurables. Conserva idempotencia, aplicación eventual, firma HMAC y la frontera sin escritura de ledger.

## Flujo de facturación eléctrica de Banco Costa

`POST /v1/bill-payments` es el corte vertical público acotado. Requiere la clave de escritura del comerciante, una `Idempotency-Key` y `{ "participant_id": "BANCO_COSTA", "invoice_id": "invoice-elec-2025-001", "service": "electricity", "amount": "42.50", "currency": "USD" }`. La pasarela valida el límite explícito del llamador de Banco Costa, solicita a CholoServicios una intención pendiente y envía un evento `payment.settled` firmado para su aplicación idempotente. `201 APPLIED` significa que terminó la aplicación del facturador sintético; `202 PENDING_BILLER` o `PENDING_APPLICATION` no es prueba de liquidación. `POST /v1/bill-payments/{id}/apply` reintenta la aplicación eventual y `GET /v1/bill-payments/{id}` lee el estado.

Este es tráfico sintético exclusivo para Docker: no intervienen dinero real, infraestructura externa ni escrituras en los diarios de la pasarela o de servicios públicos.

## Webhooks sintéticos

`POST /v1/webhook-endpoints` (`webhook:write`) registra en PostgreSQL un endpoint a partir de una URL HTTP(S) sintética y devuelve un secreto de firma exclusivo del entorno aislado `whsec_...`. El worker procesa entregas de forma desacoplada; la URL es un dato educativo controlado y no se realiza tráfico HTTP real. El secreto devuelto firma el cuerpo exacto de la solicitud con HMAC-SHA256 usando el formato `${timestamp}.${raw_body}`; envíalo como `Webhook-Signature: t=<unix_seconds>,v1=<hex_digest>` a `POST /v1/webhook-endpoints/{id}/events`. Las marcas de tiempo de más de cinco minutos, las firmas malformadas y las discrepancias devuelven `401`; un par de marca de tiempo y firma ya aceptado devuelve `409 replay_detected`.

Para simular entregas locales, `POST /v1/webhook-endpoints/{id}/deliveries` (`webhook:write`) acepta `{ "event": { "id": "..." }, "outcome": "success" | "fail" }`. La identidad es la pareja endpoint-evento y tiene una restricción única durable: no se crea otra entrega al repetirla. El outbox transaccional publica trabajo al `webhook-worker`, que aplica timeout, backoff y hasta tres intentos; el tercero termina en una DLQ durable. La entrega es at-least-once: la deduplicación e idempotencia reducen duplicados, pero no prometen exactly-once ni ordering global.

`GET /v1/webhook-endpoints/{id}/deliveries/{eventId}` (`webhook:read`) expone el estado de una entrega sin mutarlo y contiene una auditoría inmutable, acotada a las últimas 20 transiciones, en orden determinista. `POST /v1/webhook-endpoints/{id}/deliveries/{eventId}/retry` requiere `Idempotency-Key` y programa un único reintento para una entrega pendiente; repetir la misma clave reproduce la respuesta y conserva el identificador.

`GET /v1/webhook-endpoints/{id}/deliveries` (`webhook:read`) lista solo entregas del endpoint indicado. Acepta `status`, `event_id` y `event_type`, además de `limit` entre 1 y 100 y un `cursor` numérico; devuelve `data`, `has_more` y `next_cursor` en orden de creación estable. Los filtros, el cursor y sus límites se validan antes de leer cualquier estado y las lecturas nunca consumen el límite de mutaciones ni cambian contadores.

`GET /v1/webhook-endpoints/{id}/deliveries/dlq-summary` devuelve el tamaño local, el máximo de 100 y los identificadores de eventos en la cola de mensajes muertos del endpoint. `GET /v1/webhook-endpoints/{id}/deliveries/metrics` devuelve conteos sintéticos por estado, total y tamaño de DLQ. Estos recursos leen PostgreSQL y son observabilidad sintética educativa: no son métricas productivas, no entregan webhooks reales y no acceden a saldos ni diarios. `POST /v1/webhook-endpoints/{id}/deliveries/{eventId}/recover` requiere otra `Idempotency-Key`, solo acepta mensajes muertos y los retira como `recovered`, sin incrementar el contador ni habilitar nuevos intentos por encima del máximo. La recuperación es una extracción controlada de la DLQ, no una nueva autorización de entrega; una continuación requiere crear otra entrega con una identidad de evento nueva. Las operaciones inválidas o conflictivas responden `{ "error", "message" }` sin mutar el estado.

`GET /health/live` no requiere autenticación y devuelve `200`.

## Límite explícito del diario

Las intenciones de pago solo se almacenan en la memoria del proceso de la pasarela. Este servicio no tiene cliente de diario, base de datos, almacén de saldos, procesador de pagos, estado comercial ni entrega de webhooks, y nunca lee ni modifica saldos. La confirmación es sintética y no crea asientos ni mueve dinero.
