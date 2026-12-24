# Runbook P19

Las rutas `/v1/accounts/{id}/movements`, `/journals` y `/journals/export` son privadas al cliente sintético. `limit` acepta 1–100 y `cursor` no puede cruzar cuenta o recurso. La exportación CSV incluye `X-Has-More`.
