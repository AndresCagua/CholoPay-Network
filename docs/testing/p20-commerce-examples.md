# Ejemplos P20

`GET /v1/orders?limit=25&offset=0` con `Authorization: Bearer commerce-local-read-token` devuelve una página. `limit=101` devuelve 400. La exportación responde `text/csv` y `X-Has-More`.
