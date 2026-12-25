# P22 — Recorridos de cuentas, transferencias y QR
Issue #41 · Branch `feat/p22-ui-wallet-journeys` · Slice cohesivo de interfaces web bancarias y wallet.
Lee este documento hasta `## Log` antes de trabajar.

## Specs

1. **S1 — Tres recorridos:** "Los 3 que me planteaste me interesan asi que haga los 3". Los tres recorridos seleccionados son: "Cuentas, saldo y movimientos", "Transferencias desde UI" y "Pago con CholoKey/QR".
2. **S2 — Separación de commits:** "bien separaditos en commits diferentes". Mantener los tres recorridos en unidades de trabajo distintas, cada una con sus pruebas y documentación junto al comportamiento.
3. **S3 — Entrega única:** "una sola PR". Los tres commits se entregan juntos en una PR.
4. **S4 — Revisión final manual:** "al final disparas el revisor manual". Tras crear la PR, disparar manualmente una única review de CodeRabbit y detener el ciclo.
5. **S5 — Alcance de interfaz:** las interfaces consumen APIs existentes, mantienen aislamiento/auth sintética de cada participante y no acceden directamente a PostgreSQL ni modifican ledger o semántica financiera.
6. **S6 — Docker:** "Ejecutar builds, migraciones, servicios y acceptance dentro de Docker." No requerir toolchains del host.
7. **S7 — Puertos:** "no publicar puertos por defecto". El Compose base no publica puertos; el overlay UI solo expone las interfaces bajo perfil opcional y en loopback.

## Tasks
- T1 S1, S5-S7: Cuentas, saldo y movimientos en las tres interfaces bancarias, mismo origen hacia APIs privadas y overlay UI local opcional; tests y docs en el mismo commit. Ruta: inline. Commit: pendiente de registro tras finalizar el hash.
- T2 S1-S2, S5-S7: Inicio/consulta de transferencias desde interfaces existentes, replay de UI con la misma clave y estado según APIs; tests y docs en el mismo commit. Ruta: inline. Commit: pending.
- T3 S1, S3-S7: Pago CholoKey/QR desde wallet, integración de aceptación de los tres recorridos, docs y pruebas Docker finales; tests y docs en el mismo commit. Ruta: inline. Commit: pending.

## Log
- L1: `Los 3 que me planteaste me interesan asi que haga los 3, eso si bien separaditos en commits diferentes pero una sola PR y al final disparas el revisor manual. De hecho con los 3 para mi ahí sería una issue grande`.
- L2: Issue #41 creada en https://github.com/AndresCagua/CholoPay-Network/issues/41; `status:approved` agregado por autorización explícita de la persona usuaria. El alcance quedó limitado a las tres interfaces bancarias y wallet, sin operador.
- L3: El mapa de T1 confirmó `GET /v1/accounts`, `GET /v1/accounts/{accountId}/balance` y `/movements` existentes (`api/bank.openapi.yaml:15-58`). Solo Sierra tiene cliente público fixture (`bank-core/src/main/resources/db/migration/V18__public_receiver_fixture.sql:4-17`). La aceptación creará clientes sintéticos de Costa/Oriente mediante el endpoint existente `POST /v1/customers`, y el navegador recibirá únicamente el access token sintético del cliente; no se agregarán fixtures, migraciones ni acceso directo al ledger. Los cursores de movimientos se tratan como opacos (`next_cursor`).
- L4: El issue #41 se editó para eliminar la superficie de operador no seleccionada; los tres recorridos siguen agrupados en una issue y una PR, en commits separados.
- L5: Los browsers de host no pueden resolver DNS Docker ni acceder a puertos `expose`; no hay CORS ni proxies existentes (`infra/compose.yaml:155-242,700-702`, `web/bank-costa/next.config.mjs:1-5`, nginx de Sierra/Oriente). Decisión técnica: rutas same-origin con proxy por frontend y overlay `compose.ui.yaml` opcional que publica solo interfaces en `127.0.0.1`; el Compose base queda sin puertos host. No se exponen tokens admin ni se modifica el backend para CORS.
- L6: T1 implementó clientes/UI de cuenta, saldo y movimientos en los tres bancos, proxies same-origin, overlay UI y aceptación Docker-only. Los primeros builds aprobaron, pero la aceptación reveló healthchecks rotos: Costa necesitó `HOSTNAME=0.0.0.0`; Nginx de Sierra/Oriente necesitó `root`/`index` explícitos. La aceptación final pasó (`P22 ACCOUNTS ACCEPTANCE PASS`): Docker compiló las tres imágenes, ejecutó las suites de adapters (Costa 5/5, Sierra 7/7, Oriente 5/5), ejercitó cuentas/saldo/movimientos por proxy, rechazó tokens ausentes/admin, verificó aislamiento de datos con token cruzado y confirmó puertos loopback opcionales. El token Costa frente a Sierra devuelve HTTP 200 con lista vacía; la consulta existente filtra por participant y hash (`JdbcPublicAccountService.java:53-68`). El runbook documenta que el OpenAPI anuncia 401 para tokens inválidos, pero T1 no modifica el contrato backend.
- L7: T1 quedó como un único commit (`20261225: conecta cuentas y movimientos bancarios`). La unidad contiene las tres interfaces bancarias, sus pruebas/docs y el proxy/acceptance de Docker; el diff de más de 1.050 líneas queda por encima de la referencia aproximada de 400. Se mantiene un solo commit para este recorrido porque las tres variantes cumplen el mismo S1 y el alcance de una PR única fue solicitado; tenerlo presente al preparar la revisión final.
