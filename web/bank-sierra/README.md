# Panel web de Banco Sierra

El panel autentica con el token de cliente sintético ingresado en la pantalla y consulta `GET /v1/accounts`, saldos y páginas de movimientos. La cuenta se selecciona desde la lista devuelta por el banco; el cursor se reenvía opacamente. El token queda solo en memoria. La ruta same-origin `/api` es proxied por Nginx a `bank-core-sierra` dentro de la red privada de Compose.

La sección existente de journals sigue limitada a la cuenta autenticada y usa el mismo token. `createReceiverApi` conserva el adaptador `synthetic://receiver-read` como valor predeterminado para compatibilidad; la interfaz real le pasa explícitamente `/api`. El CSV se genera en el navegador a partir de las páginas recorridas para esa cuenta, no representa un ledger global. El historial de transferencias usa `GET /v1/accounts/{accountId}/transfers` y el formulario usa `POST /v1/transfers` vía `/api`; el bearer y la clave de idempotencia se conservan para reintentos de la misma solicitud. El estado local `COMPLETED` no representa liquidación interbancaria.

Para levantar las tres interfaces con publicación opcional y solo en loopback:

```sh
CHOLONET_HMAC_SECRET=p22-local-test-only docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml -f infra/compose.ui.yaml --profile ui \
  up -d --build bank-costa-web bank-sierra-web bank-oriente-web
```

Abre `http://127.0.0.1:3002` para Sierra. El Compose base no publica puertos; el proxy no agrega CORS ni expone los servicios bancarios al host. La aceptación Docker-only del recorrido es `infra/tests/p22_accounts_acceptance.sh`.
