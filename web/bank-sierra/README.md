# Panel web de Banco Sierra

Panel sintético autenticado del receptor. Lee `GET {RECEIVER_API_BASE_URL}/v1/accounts/{accountId}/balance` y journals paginados con el token de cliente configurado en `globalThis.__env.RECEIVER_ACCESS_TOKEN`; la cuenta puede configurarse con `RECEIVER_ACCOUNT_ID`. El adaptador predeterminado `synthetic://receiver-read` ejercita dos páginas y muestra cuenta, balance, journals y errores.

El botón CSV genera la descarga en el navegador a partir de todas las páginas recorridas mediante `next_cursor`. El alcance es únicamente la cuenta receptora autenticada: no representa un ledger global, ordering global ni dinero real. La sección existente de transferencias permanece como lectura limitada.

Verificación de Docker: `docker build -t cholopay-bank-sierra-web ./web/bank-sierra`.
