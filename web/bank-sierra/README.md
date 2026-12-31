# Panel web de Banco Sierra

La sesión de cliente usa OIDC Authorization Code con PKCE S256. El cliente público `wallet-web` usa el callback exacto `http://localhost:3002/oidc/callback`. La interfaz no pide pegar tokens: el access token queda en memoria y los datos del cliente se limpian al salir o al vencer la sesión.

Nginx reenvía `/api` al banco dentro de Compose. El CSV de journals corresponde solo a la página solicitada. Las cuentas, sus lecturas, las transferencias entre cuentas propias y los pagos usan las rutas `/v1/wallet/*`. La vista previa QR requiere datos verificables del banco propietario y no modifica el saldo. Un estado pendiente no confirma el pago; los reintentos inciertos conservan la misma clave mientras el intento siga disponible en la sesión.

Para desarrollo, sigue la [configuración OIDC de P24](../../infra/oidc/README.md) y usa `P24_OIDC_PUBLIC_URL=http://localhost:8180`. Proporciona las variables obligatorias del stack, incluidas `CHOLONET_HMAC_SECRET` y `OPERATOR_CONSOLE_TOKEN`, mediante el entorno local. Desde la raíz:

```sh
docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml -f infra/compose.ui.yaml -f infra/compose.p24-oidc.yaml --profile ui \
  up -d --build keycloak bank-sierra-web
```

Abre `http://localhost:3002`, no `http://127.0.0.1:3002`, para que coincida el callback registrado. Aprovisiona el vínculo del usuario de prueba con el banco correspondiente antes de iniciar sesión.
