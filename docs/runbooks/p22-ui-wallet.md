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

### Límites

La aceptación demuestra comportamiento local con datos sintéticos, no dinero real ni operación productiva. No implica ordering global, exactly-once, alta disponibilidad, RPO/RTO, TLS/mTLS productivo ni una API de ledger público. Los recorridos de transferencias y CholoKey/QR se verifican en sus slices posteriores de P22.
