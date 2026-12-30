# Núcleo bancario de CholoPay — Fase 1

Núcleo bancario Spring Boot parametrizado para Banco Costa, Banco Sierra y Banco Oriente. Este primer corte implementa cuentas sintéticas, saldos en centavos enteros, diarios inmutables equilibrados, reservas y transferencias internas idempotentes. No implementa liquidación interbancaria.

P19 agrega lecturas públicas de movimientos y journals con cursor por cuenta, autorización del cliente sintético, exportación CSV por página y `X-Has-More`. Todos los datos siguen siendo sintéticos.

## Compilación y pruebas exclusivas para Docker

El host solo necesita Docker Engine y el complemento Compose. Java, Maven, Gradle y PostgreSQL los proporcionan los contenedores del proyecto y no deben instalarse ni invocarse en el host.

From the repository root:

```bash
docker compose --env-file infra/config.env.template -f infra/compose.yaml --profile test run --rm bank-core-test
```

La imagen de pruebas se construye desde `bank-core/Dockerfile` usando Maven y JDK 21 dentro del contenedor. La imagen de ejecución solo contiene el JRE y la aplicación empaquetada.

Para ejecutar el servicio con la base de datos de Costa completamente dentro de Compose:

```bash
docker compose --env-file infra/config.env.template -f infra/compose.yaml up -d network-db costa-db bank-core
```

Costa es accesible para otros servicios Compose en `http://bank-core:8080`; los bancos no publican puertos al host por defecto.

`POST /internal/v1/inter-network/transfers` es una interfaz entre servicios, no para clientes. Requiere `Idempotency-Key`, `X-CholoPay-Request-Timestamp` (segundos Unix), `X-CholoPay-Request-Id` (UUID) y `X-CholoPay-Signature`. La firma es HMAC-SHA256 en Base64 con `NETWORK_ADAPTER_SECRET` sobre `timestamp.requestId.canonical`. La cadena canónica une con `:` los valores codificados individualmente en Base64 UTF-8, en este orden: `sourceAccountId`, `destinationAccountId`, `sourceParticipantId`, `destinationParticipantId`, `sourceNetworkId`, `destinationNetworkId`, `amountMinor`, `currency`, clave de idempotencia, `correlationId`, `causationId`, `traceId`, `occurredAt`; un valor nulo se representa por `-`. La firma del outbox hacia la red usa otro contrato y no cambia con esta interfaz.

La reserva interna legacy `POST /internal/v1/inter-network/transfers/reserve` rechaza temporalmente los campos `protocolVersion`, `paymentFingerprint`, `paymentFingerprintVersion` y `sourceBindingVersion` (también sus alias snake case): todavía no forman parte del contrato firmado. Este rechazo no autentica al participante ni implementa la reserva QR versionada.

## Identidad de cliente para cuentas de wallet

`GET /v1/wallet/accounts` requiere un access token JWT verificado y un vínculo activo `(participante, issuer, subject)` con un cliente del banco. El banco valida firma mediante JWKS, emisor, audiencia y vigencia; rechaza ID tokens y tokens sin una marca reconocible de access token (`token_use=access` o encabezado `typ=at+jwt`). Los bearer sintéticos de `/v1/accounts` no se usan como alternativa si falla esta validación. La respuesta solo contiene cuentas del cliente vinculado.

La integración se habilita configurando `CHOLOPAY_OIDC_ISSUER`, `CHOLOPAY_OIDC_AUDIENCE` y `CHOLOPAY_OIDC_JWK_SET_URI`; sin los tres valores, la ruta responde `503`. Ambos endpoints de identidad requieren HTTPS. HTTP solo se admite al activar el perfil `local` y establecer explícitamente `CHOLOPAY_OIDC_ALLOW_INSECURE_LOCAL=true` en un entorno aislado; nunca en producción. El proveedor debe emitir access tokens con una de las marcas indicadas y una audiencia propia del banco distinta de la del cliente OIDC. No se incluyen credenciales productivas.

El banco vincula una identidad existente mediante `POST /internal/v1/customer-identity-bindings`, usando únicamente su credencial administrativa `BANK_API_TOKEN`; el participante siempre proviene de la configuración del banco. Esta ruta es interna y no debe exponerse por los proxies de clientes. No registra ni devuelve access tokens. `POST /v1/wallet/qr/payments` acepta el access token OIDC del cliente y una `Idempotency-Key`, sin aceptar el bearer legacy como alternativa de autenticación. El banco comprueba la propiedad de la cuenta; conserva el espacio histórico de idempotencia del cliente para reconocer replays aun al renovar el access token o pasar entre rutas OIDC y legacy. `PENDING` no confirma liquidación. En ambas rutas de pago QR, el banco verifica cada intento interbancario estático nuevo con el propietario antes de reservar fondos. La preview y el claim del propietario usan HTTPS por defecto; HTTP solo se permite con `CHOLOPAY_QR_OWNER_ALLOW_INSECURE_LOCAL=true` en el overlay de sandbox sobre la red Docker local, nunca en producción; fuera de ese perfil, el valor predeterminado es false. Un QR inválido se rechaza; si el propietario no está disponible, se devuelve `503 preview_unavailable` sin reservar, y el cliente puede reintentar con la misma clave. Un intento ya registrado conserva su ruta de recuperación aunque el propietario no responda a una nueva consulta. Las demás rutas de pago y los clientes aún no están integrados con este mecanismo; esta pieza por sí sola no completa el inicio de sesión ni la aceptación P24.

## Corte local de reservas QR

`POST /v1/qr/reservations` y `GET /v1/qr/reservations/{transfer_id}` son recursos bank-locales separados de `/v1/transfers` y `/v1/qr/payments`. Si se habilita el corte de reserva, exige un bearer de cliente y comprueba que la cuenta origen pertenece al cliente del participante configurado. El participante UUID se deriva de `PARTICIPANT_UUID`; no se acepta una identidad de participante en el body ni se usa `BANK_API_TOKEN` o HMAC de adapter como autorización de titularidad.

El gate `QR_PROTOCOL_RESERVATIONS_ENABLED` vale `false` por defecto. Al activarlo, el POST requiere `Idempotency-Key` y fija `protocol_version`, `transfer_id`, cuenta origen, importe, USD y un fingerprint SHA-256 opaco. Persiste una reserva local ACTIVE y un registro append-only de operación. Un replay exacto devuelve la reserva existente; una carga distinta entra en conflicto. La consulta GET no muta estado. Este corte no verifica ni consume el QR, no crea instrucción de transferencia, no emite outbox y no prueba liquidación ni entrega.

`POST /v1/qr/reservations/{transfer_id}/capture` y `/release` aceptan exclusivamente solicitudes del adaptador autenticadas por HMAC. La firma incluye el `Idempotency-Key`, la operación y la identidad económica; el UUID de participante origen debe coincidir con `PARTICIPANT_UUID`. Capture exige `SETTLED_JOURNAL_COMMITTED`, referencia igual al journal central y un hash de evidencia; debita la reserva y registra un journal bancario equilibrado contra `BANK_QR_INTERBANK_CLEARING_ACCOUNT_ID`. Release exige `REJECTED_TERMINAL_EVIDENCE`, una referencia de decisión y `central_journal_id: null`; solo libera la reserva, sin crear journal. Los replays exactos devuelven los IDs persistidos y los conflictos no aplican un segundo efecto. Estos endpoints no consultan ni despachan automáticamente la evidencia de CholoNet y el hash no constituye prueba criptográfica independiente del ledger bancario. Mantener el gate de nuevas reservas en `false` hasta integrar routing, prueba de titularidad y reconciliación recuperable extremo a extremo. Nunca liberar fondos por timeout o ausencia de evidencia.

## Comportamiento financiero

- Las cantidades son centavos de USD enteros positivos.
- Un diario debe contener asientos de débito/crédito equilibrados.
- Los diarios publicados son inmutables en el modelo de dominio.
- Las transferencias internas reservan, capturan, adeudan y abonan dentro de una única sección crítica del servicio.
- Reutilizar una clave de idempotencia con la misma cantidad devuelve la transacción original; una cantidad diferente se rechaza.
- Una transferencia interna exitosa no es una liquidación interbancaria.

Las migraciones de PostgreSQL están en `src/main/resources/db/migration`. El adaptador receptor interno se expone en `POST /internal/v1/receiver-credits`; aplica un abono sintético de compensación de red a una cuenta de cliente en una transacción local y reproduce la misma entrega sin un segundo diario. No demuestra la liquidación central ni sustituye el protocolo de confirmación de la red.

## Fondeo de sandbox para pruebas de wallet

`POST /internal/v1/sandbox/funding` permite acreditar cuentas de cliente USD con un pool sintético finito de `$10,000`. Cada operación debita el pool y acredita la cuenta en una única transacción con un journal de dos asientos; no modifica el saldo del cliente sin movimiento contable. El máximo por solicitud es `$1,000` y los reintentos exactos requieren reutilizar `Idempotency-Key`.

La función está deshabilitada por defecto. En el entorno local, configura `SANDBOX_FUNDING_ENABLED=true` y establece un valor local secreto para `SANDBOX_OPERATOR_TOKEN` en el archivo de entorno usado por Compose. Recrea solo el servicio bancario para cargar la configuración:

```bash
docker compose --env-file infra/config.env.template -f infra/compose.yaml up -d --build --force-recreate bank-core
```

El ejemplo ejecuta `curl` en un contenedor temporal conectado a la red privada de Compose y acredita `$10.00` (1000 centavos) a la cuenta indicada. Sustituye el token por el valor configurado; no reutilices el token del cliente ni `BANK_API_TOKEN`:

```bash
docker run --rm --network cholopay_phase1_default curlimages/curl:8.12.1 \\
  --fail-with-body --request POST http://bank-core:8080/internal/v1/sandbox/funding \\
  --header 'Authorization: Bearer <SANDBOX_OPERATOR_TOKEN>' \\
  --header 'Idempotency-Key: wallet-demo-85c6aef8-10usd-v1' \\
  --header 'Content-Type: application/json' \\
  --data '{"account_id":"85c6aef8-2ea4-4f0c-b4fc-f11d145a5f75","amount_minor":1000}'
```

La primera aplicación devuelve `201`; el mismo body con la misma clave devuelve `200` y los IDs originales. Reutilizar la clave con otro importe o cuenta devuelve `409`. No habilites esta ruta ni uses tokens locales en producción; el fondo de pruebas es limitado y pertenece al participante configurado.

## Pago persistente de electricidad desde el banco

`POST /v1/obligations/{obligationId}/payment-intents` requiere `Authorization: Bearer $BANK_API_TOKEN`, `Idempotency-Key` y un cuerpo con `participantId`, `sourceAccountId`, `biller`, `service`, `amount` y `currency`. Este corte acepta exclusivamente `biller=utilities`, `service=electricity` y `currency=USD`.

El banco valida el importe en centavos, bloquea de forma determinista la cuenta de origen y la cuenta sintética configurada en `BILLER_UTILITIES_CLEARING_ACCOUNT_ID`, y registra el débito, crédito, diario, intento y outbox en una sola transacción. Un replay de la misma clave y carga útil devuelve el mismo intento; una carga útil distinta produce conflicto y no cambia saldos. La aplicación al facturador debe ocurrir mediante el contrato `BILL_PAYMENT_REQUESTED` del outbox: el servicio no llama HTTP ni encola fuera de la transacción.

El estado inicial es `PENDING_APPLICATION`; si el gateway sintético confirma la aplicación después de completar el commit financiero, el intento pasa a `APPLIED` y conserva la respuesta de aplicación. Si la aplicación queda incierta, se usa `UNKNOWN_PENDING_RECONCILIATION`; el débito no se revierte automáticamente. Ningún estado representa liquidación real. Este proyecto sigue siendo sintético y no procesa dinero real.

La API bancaria versión 0.2.0 conserva códigos estables en `error` y entrega el texto humano en español en `message`; los estados `PENDING_APPLICATION` y `UNKNOWN_PENDING_RECONCILIATION` requieren reconciliación antes de volver a intentar o informar una aplicación definitiva.

Las cuentas `synthetic-electricity-source` y `synthetic-utilities-clearing` son fixtures deterministas de laboratorio para la aceptación Docker; no representan alta de clientes ni fondeo productivo. Su UUID y alcance están documentados en `infra/compose.yaml` y no deben reutilizarse como cuentas de usuarios reales.
