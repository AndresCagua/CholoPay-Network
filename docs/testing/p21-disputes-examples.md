# Ejemplos P21

Crear con `POST /v1/disputes`, bearer e `Idempotency-Key: case-a`:

```json
{"checkout_reference":"co_synthetic_a","reason":"duplicate","description":"synthetic case A"}
```

Transicionar a revisión:

```json
{"target":"UNDER_REVIEW","actor":"operator-demo","reason":"evidence checked","evidence":[{"kind":"receipt","reference":"fixture-1"}]}
```

`GET /v1/disputes?limit=1&offset=0` devuelve `items`, `has_more` y `next_offset`. La exportación CSV usa las mismas páginas y expone `X-Has-More` y, cuando corresponde, `X-Next-Offset`.
