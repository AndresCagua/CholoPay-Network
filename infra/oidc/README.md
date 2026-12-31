# P24: proveedor OIDC local de desarrollo

Esta configuración es **solo para un entorno local aislado** y no debe utilizarse en producción. `compose.p24-oidc.yaml` es un overlay opt-in: no cambia el stack base ni contiene contraseñas. Usa Keycloak `26.4.7`, un realm local para datos sintéticos persistido en un volumen, el tema de login CholoPay y clientes públicos con Authorization Code y PKCE S256. La aplicación nunca recibe la contraseña administrativa del proveedor ni un secreto de cliente.

## Preparar el proveedor

1. El issuer local predeterminado es `http://localhost:8180`, accesible desde un navegador del host. Para usar la misma identidad desde Android Emulator, ejecuta `adb reverse tcp:8180 tcp:8180` y configura la app con ese mismo issuer; conserva `http://10.0.2.2:3000` para alcanzar el proxy de la API. Keycloak, los tres bancos y el cliente OIDC deben usar el issuer idéntico. Si cambias `P24_OIDC_PORT`, ajusta también el puerto en `P24_OIDC_PUBLIC_URL` y en la regla `adb reverse`.
2. Proporciona `P24_KEYCLOAK_ADMIN`, `P24_KEYCLOAK_ADMIN_PASSWORD` y el secreto local requerido `CHOLONET_HMAC_SECRET` mediante tu gestor local de secretos o una entrada privada del terminal. Son credenciales de infraestructura, **no** credenciales de cliente ni del banco. No las agregues a archivos del repositorio, al APK ni a los logs.
3. Desde la raíz, crea el volumen local de Keycloak (es idempotente y conserva sus datos al repetirlo):

   ```sh
   docker volume create "${COMPOSE_PROJECT_NAME:-cholopay_phase1}_keycloak_data"
   ```

   Al migrar un contenedor existente, detén el proveedor, respalda sus datos y copia el contenido de `/opt/keycloak/data/h2` a este volumen conservando sus permisos. Keycloak corre como UID `1000`: el directorio y los archivos H2 existentes deben ser escribibles por ese usuario. Al arrancar, `keycloak-volume-init` prepara el propietario de un volumen vacío; no cambia los permisos ni los datos si el volumen ya contiene archivos. Si una copia existente no es escribible, corrige sus permisos con el proveedor detenido y el respaldo verificado; no borres el volumen para recuperar acceso.

   Con las variables anteriores disponibles, inicia el overlay junto con el Compose base:

   ```sh
   docker compose --env-file infra/config.env.template \
     -f infra/compose.yaml -f infra/compose.ui.yaml -f infra/compose.p24-oidc.yaml \
     -f infra/compose.qr-interbank.yaml \
     --profile ui up -d keycloak bank-core bank-core-sierra bank-core-oriente \
     bank-costa-web bank-sierra-web bank-oriente-web
   ```

Keycloak se publica solo en `127.0.0.1:${P24_OIDC_PORT:-8180}` y persiste el H2 local en el volumen externo `keycloak-data`, por lo que recrear el contenedor conserva el realm y sus usuarios; borrar ese volumen elimina los datos. Usa preferentemente `http://localhost:3001`, `:3002` y `:3003`; si abres un banco como `http://127.0.0.1:<puerto>`, su frontend redirige a la URL equivalente `localhost` antes de iniciar OIDC. El realm permite ambos callbacks exactos para instalaciones nuevas. Los tres bancos validan el issuer público, pero obtienen las claves desde `http://keycloak:8080` dentro de la red de Compose. El perfil `local` permite HTTP únicamente para esta configuración de desarrollo. La configuración base no publica la API de Costa. Si una herramienta del host necesita acceder a ella en `127.0.0.1:8081`, agrega explícitamente el overlay `infra/compose.wallet.yaml`. El proxy de wallet no debe exponer las rutas administrativas de Keycloak o del banco.

El tema `cholopay` extiende el tema de login `keycloak.v2`, conserva sus formularios y aplica la paleta violeta oscura de la wallet. Se monta en modo solo lectura; el realm nuevo lo selecciona mediante `loginTheme`. Keycloak importa el JSON del realm solo cuando ese realm todavía no existe: volver a crear el contenedor con el volumen persistente no agrega clientes que falten a un realm existente. Si el realm persistido no tiene `operator-web`, actualízalo en la consola de administración (no borres el volumen): crea el cliente público `operator-web` siguiendo el objeto del mismo nombre en `infra/oidc/realm-cholopay-local.json`, habilita Standard Flow, deshabilita los flujos implícito y de contraseña, exige PKCE S256, copia exactamente sus redirect URI y web origin, y agrega sus mappers `operator-api-audience` y `access-token-use` con los valores del archivo. Confirma además la audiencia `operator-api` y asigna el rol `operator` solo a la identidad autorizada. Si no puedes aplicar y verificar esa configuración, no habilites el acceso del operador. Para un realm activo, selecciona **Realm settings → Themes → Login theme → cholopay** en la consola administrativa después de que el contenedor tenga montado el tema. El volumen `keycloak-data` conserva los usuarios y configuración local al recrear el contenedor; no lo borres mientras uses ese realm.

## Clientes y vínculos

El realm importa `wallet-mobile` con callback `dev.cholopay.wallet:/oauth2redirect` y `wallet-web` con callbacks `http://localhost:3001/oidc/callback`, `:3002/oidc/callback` y `:3003/oidc/callback`. Esos callbacks deben implementarse en los clientes antes de probar el flujo. El access token incluye la audiencia `bank-api` y `token_use=access`; el ID token no recibe esas marcas. Ninguno de los clientes tiene secreto ni permite flujo implícito o contraseña directa.

Crea dos usuarios de prueba distintos desde la administración local de Keycloak, con contraseñas temporales fuera del repositorio. Crea o identifica dos clientes distintos del banco mediante el canal administrativo existente. Vincula cada `sub` del proveedor con su `customer_id` usando `POST /internal/v1/customer-identity-bindings`, el issuer exacto y la credencial administrativa del banco. Esta operación es interna: no se hace desde la app ni mediante el proxy de wallet. No relaciones identidades por correo ni número de cuenta. Las identidades de operador requieren el cliente separado `operator-web` y la audiencia `operator-api`. Asigna explícitamente el rol de realm `operator` solo al usuario de prueba autorizado y arranca `keycloak p24-operator-proxy` con `--profile p24-operator` y `P24_OIDC_PUBLIC_URL=http://localhost:8180`. El panel se abre en `http://localhost:3004`; el proxy publica en `127.0.0.1:8181` únicamente `/oidc/v1/operator/session`, sin publicar las rutas heredadas de red. Si la importación anterior no incluye el cliente de operador, sigue el procedimiento de reparación de arriba. Reiniciar o recrear el contenedor no agrega el cliente a un realm que ya existe.

El comando de arranque anterior incluye `infra/compose.qr-interbank.yaml`, el overlay opt-in local que habilita reservas QR y permite HTTP solo para la consulta al banco propietario dentro de la red aislada de Compose. La configuración base debe aportar `QR_OWNER_ROUTES` (con UUID, URL interna y bearer autorizado por banco) y los `*_QR_OWNER_CLAIM_TOKEN` correspondientes; el overlay no inventa ni reemplaza esos valores. CholoPay usa ese canal solo para consulta; `/v1/qr/owner-previews` no se publica por el proxy. La ruta de clientes es `POST /v1/wallet/qr/payment-previews`. Sin rutas o si el propietario no valida el QR/no está disponible, el preview falla cerrado y no se debe habilitar la confirmación.

El volumen de Keycloak persiste mientras no se elimine manualmente; sigue siendo un entorno local sintético, no uses identidades ni credenciales reales. Si borras el volumen o el realm, vuelve a crear los usuarios y sus vínculos, ya que el `sub` podría cambiar. El arranque y la integración real con el banco deben verificarse antes de considerar completado T1; las pruebas estructurales por sí solas no prueban PKCE, callback ni aislamiento de usuarios.
