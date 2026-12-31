# Estructura de la billetera CholoPay

Esta es una estructura mínima de billetera Flutter para la Fase 4 T2/T3. Usa datos sintéticos locales y tipados para una sesión de billetera, cuentas, CholoKeys, cargas útiles QR de CholoPay, transferencias, movimientos y confirmación de pagador/beneficiario.

El formato QR es propiedad de CholoPay y está versionado. **No es compatible con Pix**, y esta estructura no afirma compatibilidad con redes externas.

La aplicación no accede directamente a bases de datos ni contiene secretos. La confirmación es únicamente local: una confirmación repetida reproduce la transferencia existente usando su clave de idempotencia contractual sin crear un segundo identificador de transferencia. Los resultados son proyecciones de UI de solo lectura.

## Obligaciones participant-scoped

`lib/obligations_client.dart` separa la interfaz `ObligationsClient` del transporte HTTP. `HttpObligationsClient` recibe URI configurables para gateway (consulta) y bank-core (inicio de pago), y un transporte inyectable para probar sin red real:

- `GET /v1/participants/{participantId}/obligations`
- `POST /v1/participants/{participantId}/obligations/{obligationId}/payment-intents` (bank-core participant-scoped; envía `service`, `invoiceId`, `amount`, `currency`, `sourceAccountId` UUID sintético y la clave de idempotencia)

La UI usa fixtures sintéticos por defecto y conserva estados explícitos de carga, error y vacío. El cliente solo usa APIs HTTP participant-scoped; no accede a bases, credenciales ni secretos. Las pruebas reemplazan el transporte por un fake o usan `SyntheticObligationsClient`.

## Inicio de sesión OIDC y pagos CholoKey/QR

La wallet usa `flutter_appauth` con Authorization Code y PKCE en el navegador del sistema. No contiene secreto de cliente ni ofrece campos para escribir tokens. El cliente OIDC público `wallet-mobile` debe tener PKCE S256 y el callback `dev.cholopay.wallet:/oauth2redirect`, como en el realm local P24. El access token se conserva únicamente en memoria y se envía a bank-core; el refresh token, si el proveedor lo entrega, también permanece solo en memoria. Al cerrar sesión, ambos se descartan. No se usa el ID token para las APIs bancarias.

Configura un emisor OIDC HTTPS y el API mediante `--dart-define=CHOLONET_OIDC_ISSUER=<issuer>` y `--dart-define=CHOLONET_WALLET_API_BASE_URL=<origen>`. Para usar el Keycloak local compartido con las webs, configura `http://localhost:8180/realms/cholopay-local` como emisor y ejecuta `adb reverse tcp:8180 tcp:8180` para que el navegador del emulador llegue al host. El API y el proxy siguen usando `http://10.0.2.2:3000`. Solo en el perfil local aislado agrega `--dart-define=CHOLONET_OIDC_ALLOW_LOCAL_HTTP=true`. La app limita ese permiso a `localhost`, `127.0.0.1` y `10.0.2.2`; Android permite HTTP solo en el manifiesto de debug y solo para esos hosts. No habilites HTTP para producción. Usa HTTPS fuera del entorno local aislado. El identificador y callback públicos pueden ajustarse con `CHOLONET_OIDC_CLIENT_ID` y `CHOLONET_OIDC_REDIRECT_URL`, sin secretos en el APK.

Un `409` genérico, incompleto o con otro código no resuelve un intento: la wallet conserva el QR, el importe y la clave para repetir la misma solicitud. El problema bancario `409 payload_expired` completo sí permite cerrar ese intento con su clave original: el banco comprueba primero si esa clave ya produjo un pago o una orden recuperable. La wallet debe confirmar el borrado del intento guardado antes de permitir otro pago.

Después de iniciar sesión, la wallet carga automáticamente `GET /api/v1/wallet/accounts` y permite seleccionar una cuenta propia. Si la API rechaza el access token vencido, intenta renovar la sesión con AppAuth; si no puede, solicita iniciar sesión de nuevo. Pega el payload CholoPay QR versionado y solicita la revisión autoritativa con `POST /api/v1/wallet/qr/payment-previews`: la app muestra únicamente destinatario enmascarado y banco devueltos por el servidor. El QR dinámico requiere importe y moneda verificados y fija el importe; el QR estático requiere un importe positivo y moneda verificada. Cambiar payload, cuenta o importe invalida la revisión. La confirmación usa `POST /api/v1/wallet/qr/payments` con `Idempotency-Key`. No se abre la cámara. Si el resultado es incierto, el reintento en la sesión actual conserva cuenta, payload, importe y clave y vuelve a comprobar que la cuenta de origen siga autorizada. Una respuesta definitiva de rechazo permite empezar una solicitud nueva.

La respuesta se valida antes de actualizar la pantalla: exige identificadores, un importe positivo, `USD` y un estado conocido. Un `COMPLETED` solo se considera pago local completado cuando incluye `journal_id`; `PENDING` y `CREDIT_PENDING` se muestran como pendientes, `UNKNOWN_PENDING_RECONCILIATION` como pendiente de conciliación y `REJECTED` como rechazo, nunca como pendiente. `SETTLED` se muestra como estado informado, sin convertirlo en una afirmación de liquidación. Ningún código HTTP se interpreta como prueba de liquidación. Antes de enviar, la wallet conserva los datos mínimos y la clave original en almacenamiento seguro, con el identificador opaco de `GET /api/v1/wallet/session` como espacio de recuperación. Si no puede guardar el intento, no lo envía. Tras reiniciar, el mismo cliente debe iniciar sesión y la cuenta original debe seguir autorizada para poder reintentar explícitamente. La respuesta inválida, el timeout y un estado pendiente no eliminan el intento. No se guardan tokens ni se reenvía automáticamente el pago. Los QR y tokens de las pruebas son sintéticos; la billetera no accede a PostgreSQL ni incorpora un token administrativo.

### Pagos QR interbancarios en sandbox local

El soporte interbancario está apagado en la configuración base. Para habilitarlo en el entorno sintético, desde la raíz de `CholoPay_Network` inicia los tres bancos con el overlay explícito:

```sh
docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml \
  -f infra/compose.ui.yaml \
  -f infra/compose.qr-interbank.yaml \
  up -d --build network bank-core bank-core-sierra bank-core-oriente
```

Si el stack ya usa otro `--env-file`, conserva ese mismo archivo en los comandos. La migración `V28` crea las cuentas de compensación bancarias y les asigna `$1,000.00 USD` desde el pool sintético de cada banco con asientos balanceados; el overlay solo habilita las reservas locales y no debe usarse en producción.

Antes de reiniciar `network`, revisa las instrucciones QR pendientes: el worker las reanuda y puede liquidar intentos anteriores que ya estén listos.

Las posiciones de liquidación de red de Sierra y Oriente también necesitan float. Antes de fondearlas, registra las redes, participantes y posiciones sintéticas con el seed de Network. El seed se puede repetir: no reemplaza posiciones ni saldos existentes. Este paso solo corresponde al sandbox.

```sh
docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml \
  -f infra/compose.ui.yaml \
  -f infra/compose.qr-interbank.yaml \
  --profile phase18 run --rm phase18-seed
```

Después del seed, emite `$1,000.00 USD` para cada posición mediante emisión sintética de operador, con una clave idempotente fija y su propio diario:

```sh
docker compose --env-file infra/config.env.template \
  -f infra/compose.yaml \
  -f infra/compose.ui.yaml \
  -f infra/compose.qr-interbank.yaml \
  --profile qr-interbank-sandbox run --rm qr-interbank-sandbox-funding
```

Ese comando es seguro de repetir con la misma configuración: no vuelve a emitir fondos ya registrados. Asegúrate de que la cuenta de origen del cliente tenga saldo, inicia el proxy como se indica abajo y usa un QR estático de otro banco con un importe explícito en USD.

### Ejecutar el proxy local para Android Emulator

Mantén la afinidad de tareas predeterminada de Android para `MainActivity`. Un `android:taskAffinity=""` explícito puede impedir que AppAuth complete el retorno desde el navegador, aun con el esquema de callback correcto.

El proxy de desarrollo está en `infra/wallet-proxy.py`. El Compose base mantiene las APIs bancarias privadas. Para que el proxy y las herramientas del host alcancen a Costa en `127.0.0.1:8081`, incluye `infra/compose.wallet.yaml` junto al Compose base; este overlay publica solo Costa en loopback y permite cambiar el puerto mediante `COSTA_BANK_CORE_PORT`. Al seguir el [perfil OIDC local](../../infra/oidc/README.md), añade ese overlay a la invocación de Docker Compose para iniciar Keycloak y los bancos con el mismo emisor público (`http://localhost:8180`). Antes de abrir la app, crea una identidad sintética y vincula su `sub` con el cliente de Costa como indica esa guía. Iniciar Costa sin el perfil OIDC no habilita el inicio de sesión de la wallet.

El proxy escucha en `127.0.0.1:3000` por defecto y reenvía únicamente rutas explícitas de cliente desde `/api/v1/...` a `/v1/...`. La lista por método incluye cuentas y lecturas asociadas, verificación y pagos QR, transferencias y las rutas OIDC de cuentas y pago; rechaza rutas internas, administrativas, de propietario QR y de ciclo de reserva. No registra parámetros de consulta. Las credenciales y la autorización siguen siendo responsabilidad del banco.

1. En otra terminal, desde la raíz del repositorio `CholoPay_Network`, inicia el proxy:

   ```sh
   python3 infra/wallet-proxy.py
   ```

   Déjalo corriendo mientras uses la wallet. Si elegiste otro puerto para bank-core, configúralo explícitamente, por ejemplo `WALLET_BANK_CORE_URL=http://127.0.0.1:8082 python3 infra/wallet-proxy.py`. El proxy queda limitado a loopback por defecto; no lo expongas a la red local salvo en un entorno de prueba aislado.
2. En otra terminal, desde `mobile/wallet`, inicia la app en el emulador Android:

   ```sh
   adb reverse tcp:8180 tcp:8180
   flutter run -d emulator-5554 \
    --dart-define=CHOLONET_WALLET_API_BASE_URL=http://10.0.2.2:3000 \
    --dart-define=CHOLONET_OIDC_ISSUER=http://localhost:8180/realms/cholopay-local \
     --dart-define=CHOLONET_OIDC_ALLOW_LOCAL_HTTP=true
   ```

   `adb reverse` permite que Android Emulator use el issuer canónico `localhost`; `10.0.2.2` permanece como dirección del host para el proxy de API. Si tu emulador tiene otro ID, consúltalo con `flutter devices` y reemplaza `emulator-5554`. Para detener el proxy, presiona `Ctrl+C` en la primera terminal.

## Comprobaciones únicamente mediante Docker

Ejecuta desde `mobile/wallet` (el equipo anfitrión no necesita un SDK de Flutter):

```sh
docker build -t cholopay-wallet:test .
docker run --rm cholopay-wallet:test flutter test
docker run --rm cholopay-wallet:test flutter analyze
```

La imagen usa `ghcr.io/cirruslabs/flutter:3.38.9` y ejecuta todas las comprobaciones de Flutter dentro de Docker. Para ejecución local se requiere Flutter 3.38.1 o posterior con Dart 3.10 o posterior dentro de la serie 3.x.

## Desarrollo Local con Emulador Android

Para desarrollo con hot reload y cambios en tiempo real, necesitas Flutter SDK instalado en tu máquina.

### Verificar instalación de Flutter

```sh
flutter --version
flutter doctor
```

### Listar emuladores disponibles

```sh
flutter emulators
```

### Lanzar un emulador

```sh
# Lanzar emulador específico (ejemplo: Pixel 7)
flutter emulators --launch Pixel_7

# O lanzar Medium Phone API 36.1
flutter emulators --launch Medium_Phone_API_36.1
```

### Ejecutar la app en modo debug con hot reload

Una vez que el emulador esté corriendo:

```sh
cd mobile/wallet
flutter run
```

Esto compilará la app en modo debug y la instalará en el emulador. La app quedará corriendo con el Dart VM Service activo.

### Comandos de hot reload (mientras flutter run está activo)

Cuando `flutter run` está corriendo, puedes usar estos comandos en la terminal:

- `r` - **Hot reload** 🔥🔥🔥 - Actualiza la UI sin reiniciar la app (preserva el estado)
- `R` - **Hot restart** - Reinicia la app completamente (pierde el estado)
- `h` - Lista todos los comandos disponibles
- `d` - Desconecta pero deja la app corriendo
- `c` - Limpia la pantalla
- `q` - Quit (cierra la app en el emulador)

### DevTools

Cuando la app corre en modo debug, Flutter DevTools está disponible en la URL que se muestra en la terminal (ejemplo: `http://127.0.0.1:42169/.../devtools/`).

Desde DevTools puedes:
- Ver el widget tree
- Depurar performance
- Ver logs en tiempo real
- Inspect de UI
- Ver timeline de animaciones

### Flujo de trabajo típico

1. Lanzar el emulador: `flutter emulators --launch Pixel_7`
2. Correr la app: `flutter run`
3. Editar archivos en `mobile/wallet/lib/`
4. Presionar `r` en la terminal para hot reload
5. Los cambios aparecen instantáneamente en el emulador

### Ejecutar en un solo comando

```sh
cd mobile/wallet && flutter emulators --launch Pixel_7 && flutter run
```

### Ejecutar en otras plataformas

```sh
# Linux desktop
flutter run -d linux

# Chrome (web)
flutter run -d chrome

# Especificar dispositivo después de listar
flutter devices
flutter run -d <device-id>
```

### Notas importantes

- El emulador debe estar corriendo antes de ejecutar `flutter run`
- Hot reload (`r`) preserva el estado de la app
- Hot restart (`R`) reinicia completamente la app
- Los warnings de "Skipped frames" son normales al cargar inicialmente
- Para cambios en archivos nativos (Android/Kotlin), necesitas hot restart (`R`)
