# Commerce sandbox P20

Servicio sintético de checkout, sin dinero real, persistido en PostgreSQL para demostrar recuperación. Todo se ejecuta con Docker:

```sh
docker compose -f compose.yaml up --build commerce
docker compose -f compose.yaml --profile test run --rm commerce-test
docker compose -f compose.yaml down -v
```

La API no publica puertos por defecto. Configura `COMMERCE_READ_TOKEN`, `COMMERCE_DB_ADMIN_PASSWORD`, `COMMERCE_DB_MIGRATOR_PASSWORD` y `COMMERCE_DB_APP_PASSWORD` en un archivo de entorno local no versionado; Compose falla cerrado si faltan. El rol runtime solo recibe `SELECT`, `INSERT` y `UPDATE` sobre `commerce_state`; el administrador inicializa PostgreSQL y el migrador aplica el esquema. `GET /v1/orders?limit=1&offset=0` devuelve `items`, `has_more` y `next_offset`; `GET /v1/orders/export` exporta todas las órdenes disponibles en una sola respuesta CSV; no admite `limit` ni `offset` y siempre devuelve `X-Has-More: false`. Las respuestas de error usan `{error,message}`. `GET /health/ready` devuelve 503 si PostgreSQL no está disponible. La persistencia usa un snapshot JSONB transaccional; no afirma exactly-once, ordering global, HA, PITR/WAL, RPO/RTO, TLS/mTLS ni dinero real.

Endpoints heredados: `/health/live`, `/v1/catalog`, carritos, órdenes, checkout y confirmación sintéticos. El adaptador de gateway continúa siendo sintético por defecto.

### Transición de un entorno Commerce V1

Antes de recrear los servicios de un entorno sintético existente, conserva el volumen y su respaldo y configura tres contraseñas distintas en el archivo de entorno local. Mantén la contraseña con la que se inicializó el administrador del volumen. Usa `COMMERCE_DB_APP_PASSWORD` para la cuenta runtime; no se hereda la del migrador. El contenedor de migración usa el administrador solo para preparar los roles y transferir al migrador la propiedad de la tabla V1 si ya existe. Después aplica V1/V2 como `commerce_migrator`; Commerce arranca como `commerce_app` solo si la migración terminó correctamente. No elimines el volumen para actualizar.
