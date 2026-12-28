# Panel web de Banco Oriente

El panel usa el token de cliente sintético ingresado en pantalla para consultar `GET /v1/accounts`, `GET /v1/accounts/{accountId}/balance` y páginas de `GET /v1/accounts/{accountId}/movements`. El token queda en memoria y no se persiste. El cursor de movimientos se reenvía como valor opaco.

El navegador llama a `/api` en el mismo origen. Nginx reenvía esa ruta a `bank-core-oriente` dentro de Compose y conserva el bearer de cliente; no hay acceso directo a PostgreSQL ni a nombres DNS privados desde el navegador. La autorización sigue siendo customer-scoped y fail-closed. El historial usa `GET /v1/accounts/{accountId}/transfers` y el formulario usa `POST /v1/transfers`; el cliente conserva la clave de idempotencia al reintentar una solicitud incierta. `COMPLETED` describe el estado local de esta transferencia intra-bancaria sintética, no settlement interbancario.

Para levantar las tres interfaces con publicación opcional y solo en loopback:

```sh
CHOLONET_HMAC_SECRET=p22-local-test-only docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml -f infra/compose.ui.yaml --profile ui \
  up -d --build bank-costa-web bank-sierra-web bank-oriente-web
```

Abre `http://127.0.0.1:3003` para Oriente. El Compose base no publica puertos; la aceptación Docker-only del recorrido es `infra/tests/p22_accounts_acceptance.sh`.
