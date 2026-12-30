# P24: proveedor OIDC local de desarrollo

Esta configuración es **solo para un entorno local aislado**. No implementa todavía el inicio de sesión de Flutter o de las aplicaciones web y no debe utilizarse en producción. `compose.p24-oidc.yaml` es un overlay opt-in: no cambia el stack base ni contiene contraseñas. Usa Keycloak `26.4.7`, un realm efímero y clientes públicos con Authorization Code y PKCE S256. La aplicación nunca recibe la contraseña administrativa del proveedor ni un secreto de cliente.

## Preparar el proveedor

1. Elige la URL pública que usará **el navegador que realiza el login**. Para el navegador del emulador Android, el valor predeterminado es `http://10.0.2.2:8180`. Para un navegador en el host, establece `P24_OIDC_PUBLIC_URL=http://localhost:8180`. El `issuer` de Keycloak y la configuración del banco deben coincidir exactamente; `localhost` y `10.0.2.2` no son intercambiables. Para usar ambos simultáneamente, configura un nombre que ambos puedan resolver y enrutar, y registra sus orígenes y callbacks exactos. Si cambias `P24_OIDC_PORT`, ajusta también el puerto en `P24_OIDC_PUBLIC_URL`.
2. Proporciona `P24_KEYCLOAK_ADMIN` y `P24_KEYCLOAK_ADMIN_PASSWORD` mediante tu gestor local de secretos o una entrada privada del terminal. Son credenciales temporales del proveedor, **no** credenciales de cliente ni del banco. No las agregues a archivos del repositorio, al APK ni a los logs.
3. Desde la raíz, con las variables anteriores disponibles, inicia el overlay junto con el Compose base:

   ```sh
   docker compose --env-file infra/config.env.template -f infra/compose.yaml -f infra/compose.p24-oidc.yaml up -d keycloak bank-core
   ```

Keycloak se publica solo en `127.0.0.1:${P24_OIDC_PORT:-8180}`. Los tres bancos validan el issuer público, pero obtienen las claves desde `http://keycloak:8080` dentro de la red de Compose. El comando solo inicia Costa; si necesitas pruebas web con Sierra y Oriente, agrega los servicios `bank-core-sierra` y `bank-core-oriente` al comando de arranque correspondiente. El perfil `local` permite HTTP únicamente para esta configuración de desarrollo. El puerto base `127.0.0.1:8081` de Costa se conserva. El proxy de wallet no debe exponer las rutas administrativas de Keycloak o del banco.

## Clientes y vínculos

El realm importa `wallet-mobile` con callback `dev.cholopay.wallet:/oauth2redirect` y `wallet-web` con callbacks `http://localhost:3001/oidc/callback`, `:3002/oidc/callback` y `:3003/oidc/callback`. Esos callbacks deben implementarse en los clientes antes de probar el flujo. El access token incluye la audiencia `bank-api` y `token_use=access`; el ID token no recibe esas marcas. Ninguno de los clientes tiene secreto ni permite flujo implícito o contraseña directa.

Crea dos usuarios de prueba distintos desde la administración local de Keycloak, con contraseñas temporales fuera del repositorio. Crea o identifica dos clientes distintos del banco mediante el canal administrativo existente. Vincula cada `sub` del proveedor con su `customer_id` usando `POST /internal/v1/customer-identity-bindings`, el issuer exacto y la credencial administrativa del banco. Esta operación es interna: no se hace desde la app ni mediante el proxy de wallet. No relaciones identidades por correo ni número de cuenta. Las identidades de operador requieren una configuración y autorización separadas; este overlay no las provisiona.

El almacenamiento de Keycloak de este overlay es efímero. Si se recrea el contenedor, pueden cambiar usuarios, claves y `sub`; vuelve a crear los usuarios y sus vínculos. No uses identidades ni credenciales reales. El arranque y la integración real con el banco deben verificarse antes de considerar completado T1; las pruebas estructurales por sí solas no prueban PKCE, callback ni aislamiento de usuarios.
