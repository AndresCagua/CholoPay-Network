# Pruebas de aceptación Docker-only

Todos los runners de esta página se ejecutan dentro de Docker o son wrappers externos que orquestan `docker compose`. No requieren runtimes, clientes PostgreSQL ni sockets Docker dentro de contenedores. Los resultados históricos no sustituyen una ejecución fresca.

## P24 — Android host prerequisites

The Android acceptance runner requires Flutter installed and available on `PATH`, Docker, GNU `timeout` (to bound ADB cleanup), and Android SDK command-line tools. Install the Android 36.1 Google APIs Play Store x86_64 system image plus `emulator`, `adb`, `avdmanager`, and `sdkmanager`; set `ANDROID_SDK_ROOT` (or `ANDROID_HOME`) to that SDK. The runner creates its own disposable AVD and uses a dedicated ADB server port. It waits for Android Package Manager, builds a debug x86_64 APK, and installs it explicitly without ADB streaming before launching the wallet. These prerequisites are for host setup; do not run the runner against a shared emulator or service.

The bank acceptance wrapper defaults to `10.255.30.0/24`. If that subnet conflicts with an existing Docker network or host route, set `P24_BANK_ACCEPTANCE_SUBNET` to an unused RFC 1918 IPv4 CIDR. The wrapper refuses overlapping networks without changing them.

Host-side wallet tools that target `localhost:8081` require `infra/compose.wallet.yaml` alongside the base Compose file; the base stack intentionally publishes no bank API ports. The P24 Android acceptance runner is independent of that overlay: it creates an isolated bank and assigns its own ephemeral loopback port.

## P22 — T1

- Para ejecutar el recorrido P24 con un QR dinámico local en el emulador, usa `P24_RUN_ANDROID_QR=1 bash infra/tests/run_p24_oidc_bank_acceptance.sh`. El recorrido Android reutiliza únicamente el directorio desechable del runner bancario. Crea dos cuentas sintéticas, comprueba que la vista previa no cambie los saldos y verifica el estado `COMPLETED` y el débito/crédito después de confirmar en la wallet. Para probar también la reapertura, el aislamiento de una segunda identidad y el reintento tras una respuesta perdida, añade `P24_ANDROID_QR_RECOVERY=1` a ese comando. Un proxy desechable oculta la primera respuesta de pago local `COMPLETED`. El recorrido comprueba que la segunda identidad no retome el pago y que la identidad original recupere el mismo pago sin otro débito o crédito.
- `p22_accounts_acceptance.sh`: aceptación Docker-only de cuentas, saldos y movimientos en Costa/Sierra/Oriente; verifica onboarding sintético por las APIs existentes, proxy same-origin, bearer customer-scoped, rechazo de tokens administrativos, ausencia de datos con tokens cruzados y publicación UI solo en loopback. Los demás recorridos P22 se documentan al completar sus slices.

## P20 — checkout durable de Commerce

`bash infra/tests/p20_commerce_acceptance.sh` ejecuta la aceptación T4 en Docker: primero una base nueva con pruebas HTTP y después una base V1 sintética ya poblada. Cada ejecución crea su propio proyecto, volumen y red privados, no publica puertos y genera credenciales desechables. `P20 T4 ACCEPTANCE PASS` se emite solo si pasan ambos recorridos y su limpieza. Para aislar el diagnóstico de recuperación, usa `bash infra/tests/p20_commerce_recovery_acceptance.sh` o añade `--upgrade` para partir de un estado V1.

La recuperación verifica que Commerce rechaza el arranque si no puede cargar el estado durable y vuelve a leerlo al recuperar PostgreSQL. No es una prueba de restore desde backup ni de objetivos RPO/RTO.

## P19

- `p19_ledger_read_acceptance.sh`: aceptación Docker-only de lecturas, paginación, autorización, CSV y recuperación.
- `p19_ledger_schema_check.sh`: contrato estático de índices y headers.

## P18

- `p18_reconciliation_acceptance.sh`: aceptación Docker-only de evidencia durable, autorización, exportación y recuperación.
- `p18_reconciliation_schema_check.sh`: contrato estático de índices y rutas P18.

## P17

- `p17_directory_audit_acceptance.sh`: aceptación Docker-only del historial durable, autorización fail-closed y exportación del directorio.
- `p17_directory_schema_check.sh`: contrato estático del índice de auditoría y rutas HTTP.

## Inventario

- `p13_webhook_integral_acceptance.sh`: wrapper Docker para las regresiones P9/P11/P12/P13.
- `p13_webhook_migration_check.py`: comprueba el registro versionado de migraciones.
- `p13_webhook_regression.sh`: ejecuta el conjunto integral P9/P11/P12/P13 y P10.
- `p14_webhook_backup_restore.sh`: crea, valida, restaura y rechaza backups corruptos de webhook-db.
- `p15_webhook_continuity_acceptance.sh`: verifica backup aislado con fingerprints y esquema V1–V3, recuperación/fencing de leases y health/readiness/métricas de continuidad; conserva el estado previo del worker.
- `p16_transit_durable_acceptance.sh`: aceptación Docker-only de persistencia, reinicio, replay, outage y observabilidad de tránsito.
- `p16_transit_schema_check.sh`: contrato estático de migraciones de tránsito.
- `webhook_full_lifecycle_acceptance.sh`: ejecuta cada suite P13, P14 y P15 en un proceso independiente fail-closed y emite `WEBHOOK FULL LIFECYCLE PASS`.

| Runner | Perfil/prerrequisitos | Qué verifica | Evidencia/limitación |
|---|---|---|---|
| `p6_utilities_recovery.sh` | `p6`; `utilities-db` y `utilities` | Recovery de las cuatro facturas utilities sintéticas, intents/eventos idempotentes y volumen retenido | Local/sintético; no bancos, settlement ni durabilidad productiva |
| `p6_transit_recovery.sh` | `p6`; `transit-db` y `transit` | Recovery de registros, multas, obligaciones, intents, eventos, receipts y constancias transit | Local/sintético; no gateway, ledger ni certificados oficiales |
| `p7_http_outbox_recovery.sh` | `p7`; red, Costa bank-core y databases | Outbox HTTP pending/leased, reinicio de productor, publicación y deduplicación durable | At-least-once local; no exactly-once universal, RPO/RTO ni ordering global |
| `p8_health_acceptance.sh` | `p8`; servicios P8 | Health/readiness, cuerpos JSON UP/ok/DOWN y recovery de `network-db`/`costa-db` | Contrato local; no HA, SLO/SLI ni disponibilidad productiva |
| `p8_observability_acceptance.sh` | `observability`; Prometheus/Grafana y servicios P8 | Targets, métricas, datasource/dashboard y scrape durante outage/recovery de Costa | Observabilidad local/efímera; no alertas, retención ni monitoreo productivo |
| `p9_performance_acceptance.sh` | perfil P9/CholoLab según el runner | Lecturas financieras sintéticas, concurrencia y latencias registradas | No mide 1M TPS ni capacidad productiva; target P9 quedó sin review por decisión explícita |
| `p10_traceability_check.sh` | Docker; checker documental y contratos OpenAPI | Matriz P1-P9, referencias actuales P6-P8, ADRs, límites y Compose privado; pruebas contractuales y validación de los nueve OpenAPI 3.1.2 | Valida sintaxis, estructura, esquemas, referencias y métodos/rutas documentados; un fallo contractual identifica el archivo. No acredita implementación ni cumplimiento total |
| `phase20_receiver_outage.sh` | profile Phase 20; test-only overlay `infra/compose.p22-test-network.yaml` | Outage receiver, DLQ, replay, recovery, reconciliación e idempotencia | El overlay usa `10.254.0.0/24` y `10.254.1.0/24` tras comprobar el host actual; cambiar con `P22_TEST_DEFAULT_SUBNET`/`P22_TEST_INTERNAL_SUBNET` si otro host o VPN los ocupa. No publica puertos. No implica ordering global ni garantías productivas |
| `phase20_kafka_acceptance.sh` | profile `events`/Phase 20 | Transporte Kafka versionado, restart, replay at-least-once y deduplicación | Kafka es transporte, no ledger; no backup Kafka ni exactly-once universal |
| `phase20_backup_restore.sh` | Phase 20 y PostgreSQL Docker | Backup/restore lógico de un `network-db` sintético | No PITR/WAL, RPO/RTO, cifrado, retención ni consistencia cross-database |
| `t7_obligations_e2e.py` | profile `acceptance`; `obligations-e2e` | Matrícula/multa, pagos sintéticos, idempotencia y conflictos vía APIs HTTP | `APPLIED`/`PAID` no implican ledger real ni constancia oficial |

## Ejecución del runner legacy

```sh
docker compose --env-file infra/config.env.template -f infra/compose.yaml --profile acceptance up --build --abort-on-container-exit --exit-code-from obligations-e2e obligations-e2e
```

La prueba crea matrícula y multa sintéticas por HTTP, exige las seis clases en la proyección participant-scoped, repite cada pago con la misma clave y comprueba conflicto con una carga distinta.

## Evidencia

Cada runner documenta su alcance en el runbook o task ODD correspondiente. Una línea `PASS` de un runner es evidencia del escenario ejecutado, no una afirmación de producción, dinero real, SLO/SLI, RPO/RTO, HA, exactly-once u ordering global.

La validación de contratos OpenAPI se ejecuta con `bash infra/tests/p10_traceability_check.sh`. El wrapper instala versiones fijadas dentro de un contenedor Python y monta el repositorio en solo lectura; las pruebas negativas usan únicamente documentos sintéticos temporales. El checker procesa los nueve archivos de `api/` en orden fijo e informa cada fallo por ruta.

## P23 — aceptación QR web en navegador

Ejecutá `bash infra/tests/run_p23_qr_browser_acceptance.sh` para levantar un proyecto Compose efímero y único. El runner provisiona redes y participantes sintéticos por el API de operador, crea clientes y QR por las APIs reales, prueba los proxies de Costa, Sierra y Oriente en Chromium sin interceptar `/api/**`, y verifica los saldos publicados después de un pago local. El token de operador queda en el contenedor de aceptación y no se pasa al navegador. El funding sandbox queda habilitado solo dentro del overlay P23 de prueba. El wrapper configura además un token interno sintético para el directorio CholoKey; podés sobreescribirlo con `P23_QR_TEST_DIRECTORY_PORT_TOKEN`. Para no depender de los pools default agotados, usa `10.255.30.0/24` y `10.255.31.0/24` para sus redes; podés sobreescribirlas con `P23_QR_TEST_DEFAULT_SUBNET` y `P23_QR_TEST_INTERNAL_SUBNET` si se superponen en tu host. El wrapper no publica puertos y elimina únicamente su propio proyecto y volúmenes al terminar; no uses `docker system prune`.
