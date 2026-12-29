# Trabajo pendiente de `spec.md`

Este documento registra los diez bloques que todavía no están completamente implementados o demostrados frente a `spec.md`. Se resolverán uno por uno mediante slices revisables, pruebas Docker-only y una review RDD independiente por target.

## Estado y límites

- El proyecto sigue siendo educativo, sintético y exclusivo de Docker.
- No se procesará dinero real ni se conectarán redes financieras externas.
- Una fase o componente parcialmente implementado no se presenta como cumplimiento total del requisito.
- La evidencia de cada punto debe incluir código, pruebas, documentación y las limitaciones que permanezcan.
- La review RDD de Phase 15 fue aprobada para su target; no certifica estos diez puntos.

## Puntos pendientes

### P1. Tres bancos realmente operativos

**Estado:** Completado en el alcance P1 — Phase 16 (`odd/tasks/phase-16-three-independent-banks.md`). La aceptación específica de tres instancias pasó en `job-2`, la suite completa de `bank-core` pasó en `job-3` y el commit es `1b42e9d`. ASSESS clasificó el candidato como riesgo medio pero `reviewDue=false`; no se inició review nativa adicional según la política configurada.

Existen bases PostgreSQL, frontends y configuración para Costa, Sierra y Oriente. La evidencia de Phase 16 registra tres instancias autónomas de `bank-core`, configuración y fixtures por banco, identidades propias, aislamiento entre bases y pruebas públicas de identidad y rechazo cross-token. Routing y transferencia interbancaria permanecen en P2; las APIs bancarias públicas y sus proyecciones permanecen en P3.

### P2. Transferencia interbancaria completa

**Estado:** Parcial completado en Phase 18 y Phase 20 (`odd/tasks/phase-18-interbank-e2e-acceptance.md`, `odd/tasks/phase-20-receiver-outage-recovery.md`). La aceptación Costa→Sierra/Oriente, entrega, replay e idempotencia pasaron; Phase 20 demostró caída breve y prolongada del receptor, retry/backoff, agotamiento de retries, DLQ y recuperación. Permanecen fuera del alcance demostrado la UI completa y cualquier evidencia de ledger receptor no exportada por el banco. Este slice agrega evidencia HTTP pública acotada para la cuenta receptora Sierra, que es la frontera que consumiría una UI.

El recorrido bajo outage prolongada —DLQ observable, replay individual autenticado e idempotente, recuperación y reconciliación posterior— quedó demostrado para las transferencias objetivo en Phase 20. La evidencia no afirma garantías globales de ordering, causalidad, exactly-once ni completitud de la consulta desde UI.

**Evidencia:** Phase 20 slice 2 (`job-4`) demostró outage prolongada, agotamiento en 5 intentos, `FAILED/DELIVERY_DLQ`, replay autenticado e idempotente conservando `delivery_id/event_id`, recuperación `APPLIED`/`COMPLETED`, inbox/journal únicos, balance `125/125` y reconciliación limpia para la transferencia objetivo.

**Evidencia:** Phase 20 slice 3 (`job-2`) demostró dos transferencias independientes liquidadas en orden inverso, recuperación tras reinicio, 2 deliveries, 2 receiver inboxes, 2 journals únicos y totales balanceados `325/325`; los balances observados fueron clearing `998225` y destino `1775`.

**Evidencia:** Phase 20 slice 4 agrega una ejecución interna opcionalmente acotada por `transfer_id`; no cambia la semántica del endpoint sin alcance y la aceptación Docker verifica settlement CholoNet y receiver Sierra exactos para el target.

**Evidencia:** Phase 20 P2 histórico (T32-T33, S25-S27) conserva el `run_id` y `difference_id` de una reconciliación `DELIVERY_DLQ`, recupera el mismo delivery y ejecuta una reconciliación posterior sin alcance limpia; el endpoint GET vuelve a consultar la diferencia original sin mutación. La aceptación compara `transfer_id`, `delivery_id`, `event_id`, conteos de delivery/inbox/journal y PostgreSQL es la fuente autoritativa.

**Evidencia:** El runner Phase 20 consulta por HTTP público el balance y los journals de la cuenta receptora Sierra con un token sintético asociado por `V18__public_receiver_fixture.sql`. `job-105` verificó `transaction_id=transfer_id`, un único `CREDIT` receptor por `125`, balance igual a la suma de créditos públicos, paginación completa mediante `next_cursor` y repetición estable de la consulta; también conservó las comprobaciones internas de settlement `125/125`. El mismo flujo incorpora una exportación CSV paginada y acotada de los journals receptores; `job-4` pasó tras reconstruir `bank-core-sierra`, incluyendo autorización de cliente y rechazo del bearer bancario. La API pública es una frontera de lectura; no se afirma que exponga el débito de la cuenta compensadora.

**Límites:** No se implementan sequence de stream, orden global, causalidad entre transferencias independientes, orden por timestamp/Kafka offset ni exportación completa del ledger receptor. La API CSV exporta únicamente la página solicitada; la UI Sierra compone todas las páginas públicas disponibles de la cuenta autenticada, pero no agrega una vista de débito o de ledger global.

**Evidencia de producto:** La UI Sierra ahora permite ingresar la cuenta y el token sintético de cliente, consultar balance y journals paginados, visualizar los campos receptores y descargar un CSV compuesto recorriendo `next_cursor`. Conserva la sección de transferencias de solo lectura y muestra errores HTTP/problema. La UI es sintética y de cuenta única; no representa autenticación productiva ni expone ledger global.

### P3. APIs bancarias completas

**Estado:** Parcial — superficies T1–T4c demostradas en alcance sintético.

El contrato bancario versionado cubre customers/onboarding, cuentas, balances, movimientos, journals, payment intents públicos, refunds, participantes, CholoKey, QR, paginación cursor y Problem Details para las rutas nuevas. P3 sigue parcial porque no representa autenticación productiva ni dinero real.

**Evidencia:** OpenAPI bank/network actualizado y validador PyYAML Docker-only en el perfil `test`; `job-34` confirma OpenAPI 3.1.0, rutas T3/T4b, lifecycle interno, seguridad, respuestas y referencias de schemas. `job-33` confirma la suite de red después de exigir `DIRECTORY_PORT_TOKEN` en resolución interna.

### P4. CholoKey y QR

**Estado:** Parcial — T4a–T4c completan el lifecycle sintético y el contrato de fachada/QR.

Existe creación pública participant/customer-scoped, bloqueo, suspensión, baja, límites por cuenta, historial append-only, alias sintéticos y QR estático/dinámico; no se ofrece una ruta pública de enumeración. La autenticación sigue siendo bearer sintético y el alcance no es productivo.

**Evidencia:** suites T4b, `network-test` (`job-33`) y validador OpenAPI Docker-only (`job-34`). La resolución interna exige bearer sintético y no existe una ruta pública de enumeración.

### P5. Seguridad de usuario y servicio

**Estado:** Parcial — slice de rate limiting sintético local implementado en `Spec: odd/tasks/phase-5-rate-limiting.md, T1-T2, S1-S5`.

El gateway limita `POST /v1/payment-intents` por API key, en memoria, después de auth/scope y antes de la mutación. Los defaults locales explícitos son 2 solicitudes por 60 segundos (`RATE_LIMIT_MAX_REQUESTS`, `RATE_LIMIT_WINDOW_SECONDS`); son configurables, reinician con el proceso y no son globales ni distribuidos. La aceptación Docker-only verifica `201,201,429`, `Retry-After`, ausencia de mutación, `403` read-only, health y red sin puertos host ni Redis/Kafka.

Siguen pendientes OIDC/OAuth 2.1, PKCE, MFA/step-up, JWT completo, mTLS operativo, TLS, rotación y hash de secretos, CORS/CSRF y autorización exhaustiva por cuenta y participante. Este slice agrega únicamente parsing fail-closed del esquema bearer en endpoints internos de network.

**Evidencia:** `network-test` Docker pasó con casos de headers vacíos, token crudo, esquema alternativo, bearer vacío, whitespace y tokens con contenido adicional; `bank-openapi-test` y la aceptación P5 existente también pasaron. El cambio preserva cuerpos `http.Error` y no afirma autenticación productiva.

**Límite:** Las implementaciones seguirán siendo educativas y no se presentarán como certificación de cumplimiento normativo. Este slice no afirma protección productiva, precisión global/distribuida ni modifica el runtime ledger.

### P6. Facturadores persistentemente respaldados

**Estado:** Parcial — slice P6 (T1-T2, S1-S5) implementado para las cuatro facturas sintéticas.

`utilities` persiste las facturas `invoice-elec-2025-001`, `invoice-water-2025-001`, `bill-internet-2025-001` y `bill-mobile-2025-001`, payment intents/idempotencia y eventos aplicados en el PostgreSQL aislado `utilities-db`, con volumen propio y aceptación Docker `p6`. Se conservan rutas, payloads, estados, firma HMAC y semántica sintética existentes; settlement/ledgers bancarios siguen fuera del alcance. Tránsito sintético tiene su slice P6 propio documentado en `docs/runbooks/p6-transit-recovery.md`.

**Evidencia:** `docs/runbooks/p6-utilities-recovery.md`, `infra/tests/p6_utilities_recovery.py` y Compose con `utilities-db` sin puertos host y dependencia `service_healthy`. La aceptación recrea solo `utilities`, conserva el volumen y verifica internet, mobile y agua durables junto con electricidad y los cuatro billers visibles.

**Tránsito sintético (T1-T2, S1-S5):** `transit` persiste registros, multas, obligaciones, intents, fingerprints, eventos firmados, receipts y constancias en `transit-db`, con transacciones para creación de pares, reserva de intent y aplicación de eventos. `infra/tests/p6_transit_recovery.sh` recrea solo `transit` y verifica identidad, estados, replay y receipts sobre el volumen PostgreSQL.

**Límites:** esta evidencia no afirma durabilidad de producto, gateway/bank/global settlement, dinero real ni certificados oficiales. La aceptación no demuestra recuperación del gateway, de todas las bases, settlement global ni garantías productivas.

### P7. Outbox, Kafka y recuperación completa

**Estado:** Parcial; el slice HTTP del outbox (T1-T2, S1-S5) ya tiene wrapper externo y probe Docker-only para interrupción de network, reinicio de `bank-core`, reclaim/publicación y deduplicación durable de la frontera; Kafka recovery y backup/restore mantienen su evidencia acotada.

Existe outbox bancario durable, retries y DLQ HTTP. El slice Kafka demostró en Docker un evento versionado, key `event_id`, recuperación tras reinicio, replay at-least-once y deduplicación en el boundary PostgreSQL sin sustituir el ledger. El slice actual verifica backup/restore de un solo `network-db` sintético con `pg_dump`/`psql`, baseline, mutación controlada e invariantes restauradas. La aceptación `phase20_backup_restore.sh` pasó con identidad, payload hash, idempotencia, constraint y readiness restaurados. No certifica consistencia entre bases, RPO/RTO, PITR/WAL, cifrado, retención, rotación, backup de Kafka ni garantías productivas.

**Evidencia:** `infra/tests/p7_http_outbox_recovery.sh` fuerza `OUTBOX_ENABLED=true` y `OUTBOX_TRANSPORT=http`, interrumpe `network` antes de publicar, reinicia externamente `bank-core` con el outbox `PENDING`/`IN_FLIGHT`, restaura la red y verifica `event_id`, `aggregate_id`, `payload_hash`, envelope, `PUBLISHED`, readiness y exactamente un mensaje durable de frontera/idempotencia para la ejecución sintética. No usa socket Docker dentro del contenedor.

**Límite:** La ejecución demuestra deduplicación durable local bajo reintento, no exactly-once universal; Kafka no sustituirá a los ledgers PostgreSQL como fuente de verdad. No cubre RPO/RTO, disponibilidad productiva, orden global, consistencia cross-database ni otros bancos.

### P8. Observabilidad

**Estado:** Parcial; P8.1 health/readiness operacional local y P8.2 observabilidad local implementados y demostrados en Docker (`odd/tasks/phase-20-receiver-outage-recovery.md`, T24-T30, S18-S24). El contrato de cuerpos health/readiness queda reforzado en `Spec: odd/tasks/phase-8-health-contract.md, T1-T2, S1-S4`; la aceptación parsea JSON y conserva las comprobaciones de recuperación. La aceptación P8.2 extendida queda especificada en `odd/tasks/phase-8-observability-resilience.md`, T1-T2, S1-S4.

Los cinco servicios exponen `/health/live` y `/health/ready`, Compose tiene healthchecks HTTP y `infra/tests/p8_health_acceptance.sh` verifica estado sano, parseando cuerpos JSON: `network`/`bank-core` exigen `status=UP`, y `gateway`/`transit`/`utilities`, `status=ok`. La caída externa de `network-db` exige `network live=200/status=UP` y `ready=503/status=DOWN`, seguida de recuperación HTTP 200 healthy; la extensión P8.1 de `costa-db` aplica el mismo contrato a `bank-core`, sin puertos publicados. `network` y `bank-core` comprueban PostgreSQL; gateway, transit y utilities no tienen una base propia en este Compose sintético. P8.2 añade `/metrics` acotado en `network` y `bank-core`, y un profile Compose explícito `observability` con Prometheus/Grafana, scrape y provisioning verificables mediante `infra/tests/p8_observability_acceptance.sh`. El runbook está en `docs/runbooks/p8-observability.md` y `docs/runbooks/p8-metrics.md`. Siguen fuera de alcance OpenTelemetry, Jaeger, métricas de negocio/ledger/settlement/outbox/DLQ, correlación distribuida y runbooks productivos basados en métricas.

**Límite:** La extensión `costa-db` es evidencia local Docker-only del banco Costa sintético: no afirma HA, SLO/SLI, RPO/RTO, disponibilidad productiva ni recuperación de otros servicios. No se afirmarán SLO/SLI ni disponibilidad productiva a partir de healthchecks locales. La correlación P8.2 solo observa que `bank-core live=200`, `ready=503` y el scrape Prometheus permanece consultable durante la detención externa de `costa-db`, y que vuelve a `ready=200` tras reiniciarla; no afirma que Prometheus detecte la salud de la base ni añade métricas de negocio.

**Evidencia P2 histórica:** Phase 20 T32-T33 conserva y vuelve a consultar el primer run `DELIVERY_DLQ` después de replay, recuperación y reconciliación unscoped limpia; el test de settlement verifica persistencia append-only de `run_id`, `difference_id`, transfer y delivery. La identidad `event_id` y los conteos delivery/inbox/journal se comprueban desde PostgreSQL. No se agregaron garantías de orden o evidencia de ledger receptor fuera del contrato existente.

**Evidencia P8.2 extendida:** `infra/tests/p8_observability_acceptance.sh` conserva el baseline de targets, métrica sintética, datasource y dashboard; detiene únicamente `costa-db`, verifica live/readiness de `bank-core`, target `up` y consultas de métricas de proceso/aceptación, y repite scrape/métricas tras recovery. El contenedor no accede al socket Docker y no se publican puertos.

### P9. Pruebas de carga

**Estado:** Parcial — primer slice P9 (T5-T6, S6-S8) implementado como lectura financiera sintética Docker-only.

`infra/tests/p9_performance_acceptance.sh` crea previamente un cliente/cuenta mediante la interfaz pública `POST /v1/customers`, carga `GET /v1/accounts/{account_id}/balance` con el token emitido y no escribe directamente en ledgers. CholoLab registra target, requests, concurrencia, duración, commit, seed lógico, estado esperado, errores y latencias min/mediana/p95/p99/max. La aceptación verifica puertos privados, identidad del fixture antes/después, respuestas esperadas, `errors=0`, readiness posterior y emite PASS. El commit `fe9da02` fija el perfil baseline `p9-financial-read-v1` en `1000/20` y el perfil explícito `p9-financial-read-v2-2k` en `2000/20`, ambos con seed correspondiente. `job-114` pasó ambos perfiles; para el perfil 2k observó `2000` respuestas exitosas, `errors=0`, readiness `200` y métricas locales registradas únicamente como evidencia de esa ejecución.

**Evidencia pendiente:** capacidad/TPS de producción, locks, contención, outbox, DLQ, reconciliación, recuperación, CPU/memoria y metodología con hardware. Este slice no mide ni afirma 1M TPS, SLO/SLI ni garantías no observadas.

### P10. Trazabilidad documental completa

**Estado:** Parcial — documentación y validador P10 agregados en el alcance `Spec: odd/tasks/phase-10-documentation-traceability.md, T1-T2, S1-S6`.

**Evidencia del slice:**

- [`docs/traceability-matrix.md`](traceability-matrix.md) cubre P1-P9 con requisito, tarea ODD, ADR, código, prueba, evidencia Docker, commit, estado y limitación.
- [`adr/README.md`](../adr/README.md) indexa los 14 ADR existentes.
- [`README.md`](../README.md) enlaza la matriz, el índice ADR, los tres contratos OpenAPI (`api/bank.openapi.yaml`, `api/network.openapi.yaml`, `api/gateway.openapi.yaml`) y runbooks relevantes.
- [`infra/tests/README.md`](../infra/tests/README.md) inventaría los runners Docker-only P6-P10 y Phase 20, diferenciando evidencia histórica de ejecuciones frescas y límites explícitos.
- [`infra/tests/p10_traceability_check.sh`](../infra/tests/p10_traceability_check.sh) ejecuta el checker dentro de Docker; [`p10_traceability_check.py`](../infra/tests/p10_traceability_check.py) verifica cobertura P1-P9, referencias actuales P7/P8, ADRs, OpenAPI, exclusión de tracing/OpenTelemetry y Compose sin puertos publicados por defecto.
- La matriz documenta como metadatos contractuales sintéticos `event_id`, `transfer_id`, `correlation_id`, `causation_id` y `trace_id`; no los presenta como spans ni tracing distribuido.

**Límites explícitos:** este slice no implementa OpenTelemetry, W3C `traceparent`, collectors, Jaeger, SLO/SLI, monitoreo productivo ni evidencia de rendimiento no medida. Los commits de filas sin un hash existente permanecen como `Pendiente`; no se inventan commits ni pruebas.

**Evidencia de reconciliación:** la matriz y este documento fueron actualizados para reflejar `job-105` en la consulta pública receptora de P2 y `fe9da02`/`job-114` en los perfiles P9 baseline/2k. La ejecución Docker del validador debe volver a observarse para este candidato; no convierte P1-P9 en cumplimiento total ni implementa tracing distribuido.

## Orden de ejecución

Se resolverán en este orden, salvo que una dependencia técnica obligue a reordenar un slice:

1. P1 — Tres bancos realmente operativos.
2. P2 — Transferencia interbancaria completa.
3. P3 — APIs bancarias completas.
4. P4 — CholoKey y QR.
5. P5 — Seguridad de usuario y servicio.
6. P6 — Facturadores persistentemente respaldados.
7. P7 — Outbox, Kafka y recuperación completa.
8. P8 — Observabilidad.
9. P9 — Pruebas de carga.
10. P10 — Trazabilidad documental completa y cierre de brechas.

Cada punto se marcará como `Pendiente`, `En progreso`, `Parcial`, `Bloqueado` o `Completado`, con referencias a sus tareas, commits y pruebas. `Completado` solo significa que existe evidencia suficiente para el alcance sintético definido; no implica liquidación real, cumplimiento normativo ni despliegue productivo.

## Registro de progreso

- 2026-11-25: La tanda funcional posterior añadió control-plane operator de redes/participantes, funding sintético auditable, consultas de settlement, replay auditado, reconciliación protegida, incidencias de deliveries, lectura/claim de mensajes inter-network, transición explícita `FUNDS_RESERVED → READY_FOR_SETTLEMENT`, coordinador `READY_FOR_SETTLEMENT → SETTLED` y reserva bancaria sintética con endpoint HMAC. Los commits funcionales son `77b671f`, `843a4e8`, `8806fe6`, `60c86d0`, `222f362`, `01fee55` y `b934dd3`. `network-test` y `bank-core-test` pasaron en Docker. Los límites siguen siendo sintéticos: no se afirma dinero real, ordering global, exactly-once universal, OAuth productivo, RPO/RTO ni ledger receptor no exportado. El acknowledgement automático banco→network permanece fuera de este slice por falta de un transporte/contrato adicional definido.

- 2026-11-25: Phase 6 T1-T2 (T1-T2, S1-S5) extendió la persistencia PostgreSQL aislada a `bill-internet-2025-001` junto con electricidad, agua y mobile; intents/idempotencia y eventos HMAC deduplicados sobreviven la recreación de `utilities`. El probe verifica identidad post-reinicio, estado `paid/APPLIED`, unicidad durable, catálogo completo y los cuatro billers visibles. Settlement/ledgers bancarios, gateway y dinero real siguen fuera del alcance. T3 (checks, work unit y RDD) queda pendiente.
- 2026-11-25: Phase 6 tránsito (T1-T2, S1-S5) agregó `transit-db`, repositorio PostgreSQL transaccional para el aggregate sintético, aceptación de recreación/replay y runbook. T3 (checks, work unit y RDD) queda pendiente; no se agregan conexiones a bancos/utilities ni claims productivos.

- 2026-11-25: Phase 5 T1-T2 implementó el rate limiting local por API key del gateway y la aceptación Docker-only `p5`; la documentación queda en `docs/runbooks/p5-rate-limiting.md`. Defaults explícitos: 2 solicitudes por ventana de 60 segundos, configurables solo para ejecución local; no se agregan Redis/Kafka ni puertos host y el runtime ledger permanece intacto.
- 2026-11-17: se registran los diez bloques pendientes después de cerrar Phase 15. La repetición T7 posterior a `cdc1fce` queda como evidencia no disponible debido al agotamiento del pool de redes Docker; la T7 previa y la suite `bank-core` permanecen documentadas por separado.
- 2026-11-25: P10 T3 cerró el slice documental: `infra/tests/p10_traceability_check.sh` pasó en Docker verificando P1-P9, 14 ADRs, 3 OpenAPI, límites de tracing y Compose privado. Commit `a98284a`; review `review-dde11eef11f9ea1d` aprobada y burned. P10 sigue parcial porque la matriz debe reconciliarse cuando cambien P1-P9 y no implementa OpenTelemetry.
- 2026-11-17: Usuario: "Los 10 puntos que me marcó me parecen importantes, anótelos en la parte donde documenta que esos son los puntos pendientes y procedamos resolviendo uno por uno". Se crea este registro como fuente de seguimiento y se selecciona P1 como siguiente slice.
- 2026-11-17: La exploración de P1 confirma que existen `costa-db`, `sierra-db` y `oriente-db`, pero `infra/compose.yaml` solo ejecuta una instancia `bank-core` conectada a Costa. El siguiente slice debe añadir las tres instancias parametrizadas, identidades y secretos independientes, routing de receiver credits por participante, fixtures diferenciados y una prueba Docker de aislamiento. Las webs quedan fuera de P1 porque sus proyecciones reales pertenecen a la brecha de APIs/web.
- 2026-11-17: Phase 16 añadió las instancias Sierra y Oriente, fixtures V9 y una identidad interna protegida por token. La aceptación `job-2` pasó con tres identidades correctas y rechazo de todos los tokens cruzados. La suite completa `bank-core-test` pasó en Docker como `job-3`. ASSESS clasificó el candidato como riesgo medio con `reviewDue=false`, por lo que no se inició review nativa adicional. El routing completo por participante y la transferencia interbancaria permanecen en P2.
- 2026-11-18: Usuario: "listo dale con el siguiente pendiente". Se inicia Phase 17 para enrutar entregas de settlement por participante hacia Costa, Sierra u Oriente, conservando at-least-once, retries, leases, `delivery_id`, `event_id` e idempotencia. Las APIs bancarias de lectura permanecen en P3.
- 2026-11-18: Phase 17 completó el routing configurable por `receiver_participant_id`, con URLs y secretos sintéticos independientes para Costa, Sierra y Oriente. `job-4` pasó toda la suite de red Docker. P2 permanece parcial porque aún no existe una aceptación E2E que cree una liquidación y observe inbox, journal, retry y replay en Sierra/Oriente; las APIs públicas de lectura se mantienen en P3.
- 2026-11-18: Usuario: "continua porfa". Se inicia Phase 18 para construir esa aceptación E2E dentro de Compose, sin convertir todavía las consultas de balances/journals en APIs públicas de P3.
- 2026-11-18: Phase 18 pasó `job-11`: settlement y entrega idempotente completados para Sierra y Oriente, con delivery persistente, replay y un único inbox/journal por entrega. El dispatcher ahora usa Base64, compatible con bank-core. La caída real de un receptor no se inyectó en este slice y las APIs públicas de lectura permanecen en P3.
- 2026-11-18: El work unit de Phase 18 es `499377c 20261118: acepta entrega interbancaria E2E`; `job-12` pasó nuevamente la suite Docker de red. ASSESS sobre `f25851d..499377c` reportó riesgo medio y `reviewDue=false`, por lo que no se inició review nativa adicional.
- 2026-11-18: La review `review-5232591bb22a1a4c` detectó `R3-cross-bank-fixtures`: V9/V10 sembraban cuentas cruzadas en cada base. La autoridad terminó `corrected_candidate_unavailable`; la corrección nueva condiciona las migraciones con `PARTICIPANT_ID` y `job-13` confirmó aislamiento. Requiere una review nueva.
- 2026-11-18: Se inicia Phase 19 / P3 en `odd/tasks/phase-19-banking-public-apis.md`. T1 añade onboarding sintético, cuentas participant/customer-scoped y balances públicos fail-closed en bank-core, con V12, OpenAPI y pruebas de autorización/aislamiento. `job-2` pasó la suite bancaria estándar y `job-4` pasó la suite Docker de integración (`mvn -Pintegration test`). Refunds, movimientos/journals, participantes, CholoKey y Problem Details uniforme permanecen pendientes.
- 2026-11-18: T2 añade movimientos/journals públicos con cursor Base64URL opaco, orden estable por timestamps persistidos, aislamiento por cliente/cuenta y Problem Details `application/problem+json` para las rutas nuevas. `job-12` pasó la suite estándar y `job-13` pasó `mvn -Pintegration test` tras normalizar mensajes al español. Payment intents completos, refunds, participantes y CholoKey siguen pendientes.
- 2026-11-18: T3 añade consulta pública de payment intents, refunds sintéticos full-only idempotentes con `ledger_boundary: not_claimed` y consulta administrativa del participante configurado. La cancelación se excluyó porque `PENDING_APPLICATION` ya tiene débito/journal local y no se puede cambiar de estado sin compensación. `job-17` y `job-18` pasaron las suites bancaria estándar e integración; `job-20` validó `api/bank.openapi.yaml` en Docker. CholoKey permanece pendiente.
- 2026-11-18: T4a completa el lifecycle interno de CholoKey en `network`: creación, suspensión, bloqueo, baja/tombstone, autorización por participante, límites 5/20, unicidad activa e historial append-only mediante V9. `job-26` pasó la suite completa `network-test` en Docker; T4b (facade bancaria/QR) y T4c (contrato OpenAPI/protección contra enumeración) siguen pendientes.
- 2026-11-18: T4b añade facade bancaria participant/customer-scoped, delegación autenticada al directorio, lifecycle público y QR sintético estático/dinámico con expiración y replay durable mediante V15. `job-28` y `job-29` pasaron las suites bancaria estándar e integración; `job-30` pasó `network-test`. T4c debe actualizar los contratos OpenAPI y validar las rutas dentro de Docker.
