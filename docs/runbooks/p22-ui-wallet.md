# P22 — recorridos de UI bancaria y wallet

## T1: cuentas, saldo y movimientos

Las interfaces de Costa, Sierra y Oriente consultan las APIs bancarias públicas con un bearer de cliente sintético. La UI lista únicamente las cuentas que devuelve el banco, consulta el saldo de una cuenta seleccionada y muestra páginas de movimientos. El cliente no interpreta ni reconstruye `next_cursor`; lo reenvía en la siguiente solicitud. Los tokens administrativos no son tokens de cliente y un token de un banco no devuelve cuentas de otro. Con la implementación actual, una cadena no vacía que no corresponde a un cliente de ese banco puede producir `200` con `accounts: []`; este T1 verifica ausencia de datos y no cambia ese contrato del backend.

No se agregan endpoints financieros, migraciones ni fixtures para habilitar este recorrido. Los clientes sintéticos de Costa y Oriente se pueden crear durante la aceptación mediante el `POST /v1/customers` existente. El token ingresado se mantiene solo en memoria de la página. Las UIs no escriben al ledger ni se conectan a PostgreSQL.

### Proxy y publicación local

El navegador llama a `/api` en el mismo origen. Next.js (Costa) y Nginx (Sierra y Oriente) reenvían las rutas a `bank-core`, `bank-core-sierra` y `bank-core-oriente` por la red privada de Compose. El overlay `infra/compose.ui.yaml` es opt-in y publica solo las interfaces, enlazadas a loopback:

- Costa: `http://127.0.0.1:3001`
- Sierra: `http://127.0.0.1:3002`
- Oriente: `http://127.0.0.1:3003`

```sh
docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml -f infra/compose.ui.yaml --profile ui \
  up -d --build bank-costa-web bank-sierra-web bank-oriente-web
```

El Compose base no publica puertos. Los servicios `bank-core` continúan expuestos solo dentro de la red de Compose.

### Aceptación

```sh
infra/tests/p22_accounts_acceptance.sh
```

El runner crea un proyecto Compose aislado, compila y levanta las tres interfaces y sus dependencias, crea clientes sintéticos por las APIs bancarias y ejercita las rutas same-origin de cuentas, saldo y movimientos. Comprueba además rechazo de token ausente y administrativo, verifica que los tokens cruzados no revelen cuentas, y valida que solo el overlay UI publique los tres puertos de loopback. Al cerrar, elimina únicamente los recursos del proyecto de prueba.

## T2: transferencias locales entre cuentas propias

Las tres interfaces muestran únicamente el historial de la cuenta autenticada mediante `GET /v1/accounts/{accountId}/transfers?limit=25&cursor=...` y envían transferencias locales con `POST /v1/transfers`. Ambas rutas usan el token sintético del cliente y el proxy same-origin `/api`; el backend valida que las cuentas pertenezcan al mismo cliente y participante. Un token ausente o administrativo recibe `401`; una cuenta ajena recibe `404`.

El historial devuelve journals del recorrido público de transferencia, no operaciones de otros tipos del ledger. Cada item informa la transacción, el journal, las dos cuentas propias, importe, moneda USD, dirección respecto de la cuenta consultada, estado local `COMPLETED` y fecha. La paginación es keyset, con límite de 1 a 100 y cursor opaco ligado a cuenta y recurso. La UI genera una clave `Idempotency-Key` por solicitud y conserva la misma solicitud/clave para el reintento cuando el resultado queda incierto; no afirma exactly-once.

La UI necesita una cuenta origen con saldo disponible y una cuenta destino del mismo cliente. La aceptación no fabrica fondos mediante una API pública: verifica por las tres interfaces la lectura del historial vacío y que el proxy de POST preserve la autorización y rechace un destino ajeno antes de modificar el ledger. La integración de backend en `PublicTransferIntegrationTest` cubre el camino completado, replay, aislamiento, paginación y lectura sin cambios de saldo/journals.

```sh
infra/tests/p22_accounts_acceptance.sh
```

La prueba de integración específica de T2 (incluye el camino completado, replay, aislamiento, cursor/límites y lectura sin mutación) se ejecuta en Docker con:

```sh
OPERATOR_CONSOLE_TOKEN=local-test-only CHOLONET_HMAC_SECRET=local-test-only \
  docker compose -f infra/compose.yaml --profile test run --build --rm --entrypoint sh bank-core-test \
  -c 'mvn -Pintegration -Dtest=PublicTransferIntegrationTest -DfailIfNoTests=true test'
```

El contrato de OpenAPI, incluidos `customerBearer`, campos, cursor, límites y errores de `GET /v1/accounts/{accountId}/transfers`, se valida en Docker con:

```sh
docker run --rm -v "$PWD:/contract:ro" -w /contract python:3.13-alpine sh -c \
  'python -m pip install --no-cache-dir --root-user-action=ignore pyyaml && python infra/tests/test_bank_openapi.py'
```

Nota de verificación: la suite completa `mvn -Pintegration test` corre 70 tests, pero actualmente falla en pruebas de otras áreas (`PublicAccountIntegrationTest`, pagos de obligaciones, outbox y limpieza de fixtures); esa ejecución no se considera evidencia verde de T2.

### Límites

La aceptación demuestra comportamiento local con datos sintéticos, no dinero real ni operación productiva. No implica ordering global, exactly-once, alta disponibilidad, RPO/RTO, TLS/mTLS productivo ni una API de ledger público. CholoKey/QR se verifica en el slice posterior de P22.
