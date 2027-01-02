# Trabajo pendiente de `spec.md`

Este documento conserva el backlog P1–P10 y registra aparte las extensiones y decisiones de cierre. La relación de un punto con P1–P10, su merge o su aceptación sintética no determina automáticamente si pertenece al cierre integral del proyecto.

## Extensiones con tareas ODD existentes

P13–P21 cubren ciclo durable de webhooks, recuperación de tránsito, exportación de evidencia, lectura de ledger, checkout y disputas; P25 cubre una aceptación acotada de integridad/recuperación QR. Son puntos distintos de P1–P10, pero su inclusión en el cierre integral sigue pendiente de aprobación humana. No todos están completamente aceptados: P20 conserva hallazgos de revisión cuya verificación falta. Los merges, marcadores de aceptación y acciones siguientes se detallan por separado en `docs/traceability-matrix.md` y en cada tarea existente; no se crean tareas duplicadas.

## Decisiones necesarias para clasificar el cierre

| ID | Decisión pendiente | Alternativas que se conservan | Estado / efecto |
|---|---|---|---|
| D1 | ¿P17–P21 pertenecen al alcance de cierre actual? | Incluir las fases como alcance aprobado; clasificarlas como fases futuras; posponer la decisión. | Pendiente. No se declaran incluidas ni fuera de alcance por inferencia. |
| D2 | ¿Cómo se clasifica P25 respecto de P1–P10? | Sub-slice de P4; corrección de P2; punto independiente P25. | Pendiente. La tarea y evidencia existen; la clasificación no. |
| D3 | ¿Cuál es el criterio de cierre integral aprobado por el responsable? | Aprobar/adaptar `spec.md` §18.1; mantener el proyecto abierto hasta una decisión expresa. | El criterio está documentado como propuesta normativa; aún no consta aprobación humana. |
| D4 | ¿Qué valores operativos se aprueban? | Definir objetivos por entorno para disponibilidad/SLI, RPO, RTO, latencia, throughput/capacidad y retención; o mantenerlos como parámetros por decidir mientras se publican solo mediciones descriptivas. | Pendiente. No se inventan números ni se convierten métricas locales en garantías. |
| D5 | ¿La verificación independiente de T17 es un gate necesario para aceptar ese control y se autoriza un intento nuevo y específico? | Requerir verificación independiente; conservar el gap sin tratarlo como gate; autorizar una verificación futura delimitada. | Pendiente de decisión/autorización. La review nativa consta aprobada en L42/L44; la ejecución independiente hizo cero probes en L43. No se reintenta ni se presenta esa verificación como aprobada. |

Una decisión pendiente no es evidencia ni una clasificación. Si impide establecer el alcance aprobado o el criterio de aceptación de un requisito, no se puede afirmar el cierre global.

## Acciones abiertas registradas (sin tareas duplicadas)

1. **P20 — verificar aceptación y findings posteriores a la review:** la tarea existente `odd/tasks/phase-39-p20-commerce-checkout.md` mantiene T4 abierta. El README de PR #38 ya coincide con el contrato; el ejemplo actual hace explícita la diferencia JSON/CSV, pero L2 no preserva la ruta ni el comentario literal. Faltan resultados de aceptación focalizados para los otros siete findings; usar la tabla de T4 sin asumir falta de implementación.
2. **P23 / protocolo QR — verificación independiente:** `odd/tasks/p23-issue-43.md` registra PR #45 fusionada y aceptación de los recorridos QR, pero T10 sigue bloqueada tras cero probes. El seguimiento residual de P22 T5 se consolida aquí para no duplicar tareas. No reintentar sin autorización humana nueva.
3. **P24 T4/T5 — aceptación de wallet y sesiones web:** PR #48/#47 e issue #46 están cerrados, pero `odd/tasks/p24-wallet-auth-qr-directo.md` mantiene T4 abierta y T5 parcial. Completar los criterios pendientes de Android QR/recovery y la aceptación web de roles/expiración allí definidos; un merge no los cierra.
4. **P10 T4 — validación OpenAPI actual:** checker, pruebas negativas sintéticas y fingerprints de rutas/métodos están implementados en `infra/tests/`; `test_bank_openapi.py` pasó en Docker con 3.1.2 y unión explícita con `null`. El último wrapper procesó nueve contratos (5 válidos, 4 rechazados); T4 sigue abierta. `bank`, `network` y `gateway` tienen propiedades YAML inesperadas en respuestas; `bank-public-ledger` tiene un parámetro de ruta `accountId` no resuelto. No se editaron YAML; obtener autorización/alcance para corregir estos contratos y volver a ejecutar el wrapper. El checker estructural P10 también reportó `ports` en Compose renderizado, un hallazgo separado de T4.
5. **Issue #49 T17 — brecha de evidencia independiente:** el código tiene RED/GREEN local y review nativa registrada, pero el verificador independiente ejecutó cero probes. Mantener el límite explícito; el responsable debe decidir si esta verificación es gate y autorizar un nuevo intento, si corresponde. No lanzar review ni atribuir aprobación en esta reconciliación.
6. **P13–P19, P21 y P25 — evidencia del alcance sintético:** conservar las aceptaciones registradas en sus tareas. P25 T4 está respaldada por L20/L26-L29 y merge local PR #56; la clasificación D2 sigue pendiente. Si el responsable decide incluir estos slices en el cierre, comprobar que la evidencia rastreable satisface `spec.md` §18.1; no ejecutar aceptación de implementación durante esta reconciliación documental.

## Requisitos sin evidencia suficiente: clasificación

| Requisito / fuente | Clasificación actual | Evidencia que sí existe | Qué falta / condición de cierre |
|---|---|---|---|
| P13–P16: webhooks y tránsito durable | Falta evidencia de reproducibilidad independiente, no una brecha de implementación confirmada | PR #24/#26/#28/#30 fusionadas; tareas ODD registran runners y marcadores PASS. | Si D1 los incluye, localizar la salida archivada/run ID o ejecutar posteriormente el runner correspondiente con evidencia completa. Los marcadores no se describen como reejecución actual. |
| P17–P19: directorio, conciliación y lectura de ledger | Falta evidencia de reproducibilidad independiente, no una brecha de implementación confirmada | PR #32/#34/#36 fusionadas; tareas registran cuatro marcadores PASS cada una y runner/contrato. | Si D1 los incluye, recuperar el artefacto/ID de ejecución o repetir aceptación autorizada y rastreable. |
| P20: checkout durable | Falta aceptación de siete findings; el finding de paginación no se reproduce en la documentación actual, pero no puede trazarse a una ruta/línea específica | PR #38 (`845ed78`) ya contenía el README coherente con la API; el ejemplo actual explicita JSON con offset y CSV completo. No hay resultados focalizados posteriores a L2 para restauración, error DB, rollback, offset, replay/lectura/exportación, autorización y separación de roles DB. | T4 de `phase-39-p20-commerce-checkout.md` conserva las siete aceptaciones runtime faltantes y la limitación de trazabilidad del finding editorial. No se clasifica como código faltante ni aceptación completa hasta obtener resultados. |
| P21: disputas sintéticas | Aceptación sintética registrada; revisión documental, no reejecutada | PR #40 (`f605a03`); nueve pruebas de contrato y siete marcadores PASS registrados tras T4. | Si D1 incluye P21, enlazar el artefacto/ID del runner o repetir la aceptación; no atribuir garantías productivas. |
| P25: integridad y recuperación QR | Aceptación sintética registrada; clasificación de alcance pendiente | PR #56 (`20ad7e7`); tarea registra 5/5, reinicios y dos reconciliaciones persistidas sin diferencias, T4 completada. | Resolver D2 antes de clasificar su pertenencia al cierre; no duplicar implementación. |
| Nueve contratos OpenAPI | Validación automatizada implementada; aceptación integral no demostrada: 5/9 válidos y 4 con fallas estructurales | `bash infra/tests/p10_traceability_check.sh` procesó los nueve contratos y confirmó 109 operaciones; la suite negativa pasó 5/5 y `test_bank_openapi.py` pasó. Errores: `bank`, `network` y `gateway` contienen propiedades inesperadas en respuestas; `bank-public-ledger` no resuelve `accountId` para `GET /v1/accounts/{accountId}/journals/export`. | Mantener P10 T4 abierta. Resolver esos cuatro hallazgos mediante una tarea/alcance autorizado sin cambios silenciosos, conservar fingerprints de rutas/métodos y repetir el wrapper hasta que los nueve pasen. El wrapper también falló el control Compose preexistente por `ports`; no se cambiaron YAML ni configuración aquí. |
| P23 T10: verificación independiente de QR | Falta verificar; bloqueada por una condición humana real | PR #45 fusionada; la tarea registra que el intento autorizado terminó en setup con cero probes. | Requiere autorización humana nueva para otro intento; no reusar autorizaciones agotadas. |
| P24 T4/T5: QR Android y sesiones web | Falta aceptación; las partes implementadas no equivalen a recorrido completo | Issue #46 cerrada y PRs #48/#47 fusionadas; la tarea registra callback/cuenta y pruebas/builds web, pero conserva T4 abierta/T5 parcial. | Ejecutar más adelante la aceptación descrita en la tarea: QR Android, recuperación/segunda identidad y roles/expiración web. No asumir falta de implementación antes de esa verificación. |
| Issue #49 T17: verificación independiente | Falta evidencia independiente; no se confirma un defecto de implementación | L40/L42 registra RED/GREEN local y review nativa; L43 confirma setup fallido del verificador y cero probes. | Decidir si esa verificación es gate y, solo con nueva autorización, planificar un intento independiente específico. No reintentar ni afirmar que pasó. |
| Operación: SLO/SLI, disponibilidad, RPO/RTO, latencia, capacidad/throughput y retención | Falta decisión humana, no un número ni una garantía | `spec.md` §14.1 exige necesidades de operación, medición, detección y recuperación. Hay mediciones sintéticas locales P8/P9. | Aprobar objetivos por entorno o mantener mediciones descriptivas; hasta entonces no usar cifras como umbral de cierre ni garantía. |

**Falta implementar:** esta reconciliación no confirma una brecha de comportamiento nueva en P13–P21/P25. Los findings P20 no se clasifican como código faltante porque T4 aún debe comprobar si el comportamiento existe o solo falta evidencia. La desactualización de la validación OpenAPI es una tarea de test/contrato P10 T4, no una brecha runtime demostrada. Las dos brechas P4 destacadas en la auditoría histórica sí tienen evidencia actual: phase-19 L9/L10 registra límites 5/20 y tests Docker; phase-11 L3–L7 registra portabilidad/transición con suite `network-test`.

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

**Evidencia:** `job-34` valida históricamente el contrato de bank/network de la época de P3/P4; `job-33` confirma la suite de red después de exigir `DIRECTORY_PORT_TOKEN`. Los nueve contratos actuales declaran OpenAPI 3.1.2. La conversión de `nullable: true` a tipos unión explícitos con `'null'` mantiene la posibilidad del valor nulo en los campos afectados; no se cambiaron operaciones, seguridad, requeridos, enums ni restricciones de negocio. En Docker, `test_bank_openapi.py` pasó para bank/network y los nuevos fingerprints confirmaron 109 operaciones; la validación completa procesó nueve archivos y rechazó cuatro por errores estructurales específicos, por lo que P10 T4 sigue abierta. No se modificaron contratos ni se afirma aceptación integral.

### P4. CholoKey y QR

**Estado:** Parcial — T4a–T4c completan el lifecycle sintético y el contrato de fachada/QR.

Existe creación pública participant/customer-scoped, bloqueo, suspensión, baja, límites por cuenta, historial append-only, alias sintéticos y QR estático/dinámico; no se ofrece una ruta pública de enumeración. La autenticación sigue siendo bearer sintético y el alcance no es productivo.

**Evidencia:** `phase-19` L9/L10 registra lifecycle con límites 5/20, unicidad e historial append-only; `job-26` pasó `network-test`. `phase-11` L3–L7 registra portabilidad atómica, replay, resolución durante suspensión/transición y suite Docker `network-test` PASS. `phase-19` T4b/T4c y `job-33`/`job-34` registran facade QR y validación de contrato. Todo es sintético; P4 permanece parcial.

### P5. Seguridad de usuario y servicio

**Estado:** Parcial — slice de rate limiting sintético local implementado en `Spec: odd/tasks/phase-5-rate-limiting.md, T1-T2, S1-S5`.

El gateway limita `POST /v1/payment-intents` por API key, en memoria, después de auth/scope y antes de la mutación. Los defaults locales explícitos son 2 solicitudes por 60 segundos (`RATE_LIMIT_MAX_REQUESTS`, `RATE_LIMIT_WINDOW_SECONDS`); son configurables, reinician con el proceso y no son globales ni distribuidos. La aceptación Docker-only verifica `201,201,429`, `Retry-After`, ausencia de mutación, `403` read-only, health y red sin puertos host ni Redis/Kafka.

El perfil mTLS/ciclo de certificados sintético opcional tiene aceptación aislada documentada en `odd/tasks/issue-49-payment-security.md` (T3/T14/T15, jobs registrados allí); no demuestra despliegue productivo ni mTLS en el Compose base. El guard durable contra replay de adaptadores también tiene evidencia sintética en `odd/tasks/p24-adapter-replay-protection.md` y se integró mediante PR #54. Issue #49 T17 conserva evidencia RED/GREEN local y review nativa aprobada (L42/L44), pero la verificación independiente hizo cero probes tras fallar su preparación (L43); esta brecha es distinta de la review nativa aprobada y no se presenta como verificación independiente completada. Siguen parciales OIDC/OAuth 2.1 como política integral, PKCE, MFA/step-up, validación JWT exhaustiva, TLS en todos los límites, gestión/rotación de secretos fuera del perfil probado, CORS/CSRF y autorización exhaustiva por cuenta y participante. El parsing bearer fail-closed de Network es evidencia acotada y no sustituye esos controles.

**Evidencia:** `network-test` Docker pasó históricamente con casos de headers vacíos, token crudo, esquema alternativo, bearer vacío, whitespace y tokens con contenido adicional; las aceptaciones de perfil están acotadas a los escenarios ODD referenciados. `test_bank_openapi.py` pasó con assertions actuales para bank/network, pero eso no acepta los otros siete contratos: la validación 3.1.2 registró cuatro fallas estructurales bajo P10 T4. No afirma autenticación productiva.

**Límite:** Las implementaciones seguirán siendo educativas y no se presentarán como certificación de cumplimiento normativo. Los perfiles de autenticación, aislamiento y replay documentados no prueban protección productiva ni una propiedad de seguridad global; no modifican el runtime ledger de este slice.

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

**Límite:** La extensión `costa-db` es evidencia local Docker-only del banco Costa sintético: no afirma HA, RPO/RTO, disponibilidad productiva ni recuperación de otros servicios. Los requisitos operativos de calidad permanecen vigentes; los valores de SLO/SLI y otros objetivos numéricos están pendientes de aprobación y no se infieren de healthchecks locales. La correlación P8.2 solo observa que `bank-core live=200`, `ready=503` y el scrape Prometheus permanece consultable durante la detención externa de `costa-db`, y que vuelve a `ready=200` tras reiniciarla; no afirma que Prometheus detecte la salud de la base ni añade métricas de negocio.

**Evidencia P2 histórica:** Phase 20 T32-T33 conserva y vuelve a consultar el primer run `DELIVERY_DLQ` después de replay, recuperación y reconciliación unscoped limpia; el test de settlement verifica persistencia append-only de `run_id`, `difference_id`, transfer y delivery. La identidad `event_id` y los conteos delivery/inbox/journal se comprueban desde PostgreSQL. No se agregaron garantías de orden o evidencia de ledger receptor fuera del contrato existente.

**Evidencia P8.2 extendida:** `infra/tests/p8_observability_acceptance.sh` conserva el baseline de targets, métrica sintética, datasource y dashboard; detiene únicamente `costa-db`, verifica live/readiness de `bank-core`, target `up` y consultas de métricas de proceso/aceptación, y repite scrape/métricas tras recovery. El contenedor no accede al socket Docker y no se publican puertos.

### P9. Pruebas de carga

**Estado:** Parcial — primer slice P9 (T5-T6, S6-S8) implementado como lectura financiera sintética Docker-only.

`infra/tests/p9_performance_acceptance.sh` crea previamente un cliente/cuenta mediante la interfaz pública `POST /v1/customers`, carga `GET /v1/accounts/{account_id}/balance` con el token emitido y no escribe directamente en ledgers. CholoLab registra target, requests, concurrencia, duración, commit, seed lógico, estado esperado, errores y latencias min/mediana/p95/p99/max. La aceptación verifica puertos privados, identidad del fixture antes/después, respuestas esperadas, `errors=0`, readiness posterior y emite PASS. El commit `fe9da02` fija el perfil baseline `p9-financial-read-v1` en `1000/20` y el perfil explícito `p9-financial-read-v2-2k` en `2000/20`, ambos con seed correspondiente. `job-114` pasó ambos perfiles; para el perfil 2k observó `2000` respuestas exitosas, `errors=0`, readiness `200` y métricas locales registradas únicamente como evidencia de esa ejecución.

**Evidencia pendiente:** capacidad/TPS por perfil y hardware aprobado, locks, contención, outbox, DLQ, reconciliación, recuperación y CPU/memoria. Los objetivos 1k/2k de esta ejecución describen volumen de requests del perfil, no tasa objetivo ni capacidad. Los valores de SLO/SLI/capacidad siguen pendientes de decisión; este slice no afirma 1M TPS ni garantías no observadas.

### P10. Trazabilidad documental completa

**Estado:** Parcial — documentación y validador P10 agregados en el alcance `Spec: odd/tasks/phase-10-documentation-traceability.md, T1-T2, S1-S6`.

**Evidencia del slice:**

- [`docs/traceability-matrix.md`](traceability-matrix.md) cubre P1-P9 con requisito, tarea ODD, ADR, código, prueba, evidencia Docker, commit, estado y limitación.
- [`adr/README.md`](../adr/README.md) indexa 24 ADRs registrados.
- [`README.md`](../README.md) enlaza la matriz, el índice ADR, los nueve contratos OpenAPI y runbooks relevantes.
- [`infra/tests/README.md`](../infra/tests/README.md) inventaría los runners Docker-only P6-P10 y Phase 20, diferenciando evidencia histórica de ejecuciones frescas y límites explícitos.
- [`infra/tests/p10_traceability_check.sh`](../infra/tests/p10_traceability_check.sh) ejecuta el checker dentro de Docker; [`p10_traceability_check.py`](../infra/tests/p10_traceability_check.py) comprueba cobertura P1-P9, enlaces, índice ADR, existencia/enlaces README de `api/bank.openapi.yaml`, `api/network.openapi.yaml` y `api/gateway.openapi.yaml`, exclusiones de tracing y Compose sin puertos publicados por defecto. No parsea OpenAPI ni valida esquemas, y no cubre automáticamente P13–P21/P25.
- La matriz documenta como metadatos contractuales sintéticos `event_id`, `transfer_id`, `correlation_id`, `causation_id` y `trace_id`; no los presenta como spans ni tracing distribuido.

**Límites explícitos:** este slice no implementa OpenTelemetry, W3C `traceparent`, collectors, Jaeger ni monitoreo productivo. Los valores SLO/SLI, RPO/RTO y otros objetivos operativos no se inventan y permanecen sujetos a decisión; la necesidad operativa sigue vigente en `spec.md` §14.1. Los commits sin hash confirmado no se inventan.

**Evidencia de reconciliación:** la matriz se amplió con P13–P21 y P25, y este tracker registra decisiones abiertas, P20 T4, P10 T4 y verificaciones relacionadas. El validador Docker P10 no se ejecutó por el límite documental y no cubre las filas nuevas ni los nueve contratos actuales; `git diff --check` es la comprobación documental permitida. No se afirma que todas las especificaciones estén alineadas ni que el proyecto esté cerrado.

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
