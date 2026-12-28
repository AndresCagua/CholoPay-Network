# Panel web de Banco Costa

El panel usa el token de cliente sintético ingresado en pantalla para consultar `GET /v1/accounts`, `GET /v1/accounts/{accountId}/balance` y páginas de `GET /v1/accounts/{accountId}/movements`. El token queda en memoria de la página y no se escribe en almacenamiento persistente. El cliente web llama a `/api`; Next.js reenvía la ruta desde el servidor al `BANK_API_ORIGIN` de Docker. El navegador no necesita resolver nombres DNS de Compose ni acceder a PostgreSQL.

Las lecturas mantienen el alcance del cliente que presenta el bearer: un token administrativo o de otro banco no habilita las cuentas. Los cursores se reenvían sin interpretarlos. La sección de transferencias usa `GET /v1/accounts/{accountId}/transfers` y `POST /v1/transfers` por el proxy `/api`, con clave de idempotencia estable para reintentos inciertos; el backend exige ambas cuentas del mismo cliente. El historial muestra el estado local `COMPLETED`, no interbank ni settlement. La interfaz no accede a PostgreSQL ni modifica directamente el ledger.

Para levantar las tres interfaces con publicación opcional y solo en loopback:

```sh
CHOLONET_HMAC_SECRET=p22-local-test-only docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml -f infra/compose.ui.yaml --profile ui \
  up -d --build bank-costa-web bank-sierra-web bank-oriente-web
```

Abrí `http://127.0.0.1:3001` para Costa. `infra/compose.yaml` permanece sin puertos publicados; `infra/compose.ui.yaml` es el overlay local opcional. La aceptación Docker-only de este recorrido es `infra/tests/p22_accounts_acceptance.sh`.
