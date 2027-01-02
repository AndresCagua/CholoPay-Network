# Ejemplos P20

`GET /v1/orders?limit=25&offset=0` con `Authorization: Bearer <COMMERCE_READ_TOKEN>` devuelve una página. El valor se provee por entorno local y no se versiona ni se reutiliza fuera del laboratorio; no es una credencial productiva. `limit=101` devuelve 400. `GET /v1/orders/export` responde `text/csv` con la exportación completa disponible y `X-Has-More: false`; no acepta `limit` ni `offset`.
