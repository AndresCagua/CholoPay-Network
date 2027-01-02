# Auditoría de especificaciones CholoPay Network

> **Nota de reconciliación (2027-01-01) — borrador histórico, no normativo.** Se conserva como evidencia de la auditoría inicial; su rama, estados de merge, inventario, exclusiones y recomendaciones no describen el checkout vigente ni constituyen aprobación del responsable. Contrastar el estado actual con `docs/traceability-matrix.md`, `docs/spec-pending-work.md` y las tareas ODD. En particular, la frase de §6.9 que clasifica los SLO/SLI productivos fuera de alcance es una conclusión histórica no adoptada: los requisitos de calidad operativa siguen en `spec.md` §14.1; los valores numéricos permanecen pendientes de decisión y ninguna medición sintética es una garantía productiva.

**Fecha:** 2027-01-01  
**Rama:** `feat/p25-integridad-transaccional`  
**Alcance:** Reconciliación y alineación de especificaciones normativas del producto educativo sintético  
**Estado:** Borrador para revisión

## 1. Resumen ejecutivo

Esta auditoría examina las fuentes normativas de CholoPay Network para detectar contradicciones, brechas de trazabilidad y definir un criterio de cierre integral del proyecto. El objetivo es que las especificaciones definan cómo tendría que comportarse, asegurarse, operarse y recuperarse un sistema con calidad de producción, aunque la implementación y las aceptaciones sigan usando exclusivamente datos y servicios sintéticos.

**Hallazgo principal:** El repositorio contiene múltiples fuentes normativas paralelas (spec.md, spec-pending-work.md, traceability-matrix.md, ADRs, tareas ODD) que no están completamente reconciliadas. No existe un criterio documentado que defina cuándo el proyecto completo está terminado; solo existe una definición de terminado para historias individuales (spec.md §18).

## 2. Inventario de fuentes normativas

### 2.1 Fuentes canónicas principales

| Documento | Propósito declarado | Estado actual | Observaciones |
|-----------|-------------------|---------------|----------------|
| `spec.md` | Especificación maestra de ingeniería (v1.1, 2026-11-09) | 765 líneas, 29 secciones | Fuente normativa central según README. Define visión, arquitectura, invariantes, requisitos de seguridad, rendimiento y política FOSS. No define criterio de cierre del proyecto completo. |
| `docs/vision.md` | Visión y límites del producto | 15 líneas | Define claramente el alcance educativo sintético y la separación de responsabilidades. Consistente con spec.md. |
| `docs/spec-pending-work.md` | Registro de trabajo pendiente P1–P10 | 168 líneas | Estados: P1 completado en alcance P1, P2-P10 parcial. No incluye P13-P16 ni P25. |
| `docs/traceability-matrix.md` | Matriz de trazabilidad P1–P9 + P13-P16 | 41 líneas | Cubre P1-P9 y P13-P16. Presenta filas posteriores a P9 (P13-P16) con estado "pendiente hasta merge". Contradice el título que dice "P1–P9". |
| `docs/ledger-invariants.md` | Invariantes del ledger | 13 líneas | 9 invariantes contables. Consistente con spec.md §6.1. |
| `docs/interbank-state-machine.md` | Máquina de estados interbancaria | 35 líneas | Define estados y propiedades. Consistente con spec.md §6.4. |
| `docs/testing-strategy.md` | Estrategia de pruebas | 17 líneas | Define checks de fase 0 y pruebas financieras. Consistente con spec.md. |
| `docs/security-threat-model.md` | Modelo de amenazas STRIDE | 20 líneas | 10 amenazas con mitigaciones. Alcance fase 0. Consistente con spec.md §10. |

### 2.2 ADRs (Architecture Decision Records)

Total: 24 ADRs (0001–0024)

| Rango | Tema | Estado inferido |
|-------|------|-----------------|
| 0001–0014 | Núcleo financiero (ledgers, settlement, outbox, Kafka) | Referenciados en P1-P9 |
| 0015–0018 | Ciclo de vida de webhooks (P13-P15) | Pendientes de merge según matriz |
| 0019 | Tránsito durable (P16) | Pendiente de merge según matriz |
| 0020–0024 | Exportación de directorio, reconciliación, ledger público, commerce, disputas (P17-P21) | No aparecen en spec-pending-work.md ni en matriz P1-P9 |

**Observación:** Los ADRs 0020–0024 definen funcionalidades (P17-P21) que no están rastreadas en spec-pending-work.md ni en la matriz principal P1-P9. Esto sugiere una brecha de trazabilidad.

### 2.3 Contratos OpenAPI

Total: 9 archivos YAML

| Archivo | Alcance | Estado |
|---------|---------|--------|
| `bank.openapi.yaml` | API bancaria principal | Referenciado en P3 |
| `bank-public-ledger.openapi.yaml` | API pública de lectura de ledger | ADR 0022 (P19) |
| `network.openapi.yaml` | API de red central | Referenciado en P2 |
| `network-directory.openapi.yaml` | API de directorio | ADR 0020 (P17) |
| `gateway.openapi.yaml` | API pública gateway | Referenciado en P5 |
| `commerce.openapi.yaml` | API de comercio | ADR 0023 (P20) |
| `disputes.openapi.yaml` | API de disputas | ADR 0024 (P21) |
| `reconciliation.openapi.yaml` | API de reconciliación | ADR 0021 (P18) |
| `transit.openapi.yaml` | API de tránsito | Referenciado en P6 |

**Observación:** Los contratos OpenAPI para P17-P21 existen pero no están rastreados en spec-pending-work.md.

### 2.4 Tareas ODD

Total: 60+ archivos en `odd/tasks/`

| Rango | Tema | Estado |
|-------|------|--------|
| phase-0–phase-6 | Fases 0–6 del proyecto | Parcialmente implementadas |
| phase-16–phase-40 | P1-P25 y fases posteriores | Mezcla de estados |
| p25-integridad-transaccional | P25 (QR payments) | PR #56 fusionada, evidencia registrada |

**Observación:** Existen tareas ODD para fases posteriores (P17-P21) que no están consolidadas en una vista común de alcance con spec-pending-work.md.

### 2.5 Documentos de arquitectura

Total: 7 archivos en `docs/architecture/`

- `p19-ledger-read.md`, `p19-ledger-read-security.md`, `p19-public-ledger-read.md`: Lectura pública de ledger (P19)
- `p20-commerce-checkout.md`: Checkout de comercio (P20)
- `p21-disputes.md`: Ciclo de disputas (P21)
- `p22-qr-interbank-protocol.md`: Protocolo QR interbancario
- `payment-security-transport.md`: Seguridad de transporte

### 2.6 Runbooks

Total: 26 archivos en `docs/runbooks/`

Cubren P5-P16, P17-P21, operador console, recuperación, rotación de credenciales y ciclo completo de webhooks.

### 2.7 Planes de prueba

Total: 12 archivos en `docs/testing/`

Cubren P13-P21 con ejemplos y planes de prueba detallados.

## 3. Jerarquía de fuentes propuesta

Basado en el análisis, se propone la siguiente jerarquía de autoridad para resolver conflictos:

1. **`spec.md`** — Fuente normativa central de requisitos del sistema. Define visión, arquitectura, invariantes, seguridad, rendimiento y política FOSS. Cualquier contradicción debe resolverse a favor de spec.md o documentada explícitamente como brecha.

2. **`docs/vision.md`** — Define el alcance del producto (educativo sintético) y los límites de confianza. Ninguna otra fuente puede contradecir la naturaleza sintética del sistema.

3. **ADRs aceptados** — Registran decisiones arquitectónicas. Pueden concretar spec.md, pero una contradicción entre un ADR y spec.md debe identificarse y resolverse explícitamente.

4. **Contratos OpenAPI** — Son contratos normativos dentro de su alcance y deben poder rastrearse a requisitos de spec.md o ADRs.

5. **`docs/spec-pending-work.md`** — Registra estado de trabajo pendiente P1–P10. No debe redefinir requisitos; solo documentar evidencia de implementación. Su estado de "completado" significa evidencia sintética demostrada, no cumplimiento regulatorio ni productivo.

6. **`docs/traceability-matrix.md`** — Matriz de trazabilidad que vincula requisitos con código, pruebas y evidencia. Es un registro de estado, no una fuente de requisitos. No debe contradecir spec.md ni spec-pending-work.md sin explicación.

7. **Tareas ODD, runbooks y planes de prueba** — Documentan trabajo en curso, procedimientos operativos y planes de verificación. Son fuentes de evidencia, no de requisitos normativos.

## 4. Contradicciones y brechas identificadas

### 4.1 Contradicción: alcance de traceability-matrix.md

**Fuentes implicadas:**
- `docs/traceability-matrix.md` (título: "Matriz de trazabilidad P1–P9")
- Contenido del archivo (filas P13-P16)

**Descripción:**
El título declara que la matriz cubre P1–P9, pero el contenido incluye filas para P13, P14, P15, P16 y el ciclo completo P9–P15. Esto crea una discrepancia entre el nombre del documento y su contenido real.

**Efecto práctico:**
Un lector que confíe en el título puede asumir que P13-P16 no están rastreados, cuando en realidad sí tienen filas en la matriz. Esto afecta la claridad del estado del proyecto.

**Recomendación:**
Cambiar el título a "Matriz de trazabilidad P1–P9, P13–P16" o "Matriz de trazabilidad de especificaciones principales" para reflejar el contenido real.

**Decisión requerida:** Ninguna (corrección documental de bajo riesgo).

### 4.2 Brecha: P17-P21 no rastreadas en spec-pending-work.md

**Fuentes implicadas:**
- `docs/spec-pending-work.md` (registra P1–P10)
- ADRs 0020–0024
- OpenAPI: `network-directory.openapi.yaml`, `reconciliation.openapi.yaml`, `bank-public-ledger.openapi.yaml`, `commerce.openapi.yaml`, `disputes.openapi.yaml`
- Tareas ODD: phase-36–phase-40
- Documentos de arquitectura: `p19-ledger-read.md`, `p20-commerce-checkout.md`, `p21-disputes.md`
- Runbooks: `p17-directory-audit-export.md`, `p18-reconciliation-evidence.md`, `p19-ledger-read-evidence.md`, `p20-commerce-checkout.md`, `p21-disputes.md`
- Planes de prueba: `p17-directory-audit-test-plan.md`, `p18-reconciliation-test-plan.md`, `p19-ledger-read-test-plan.md`, `p20-commerce-test-plan.md`, `p21-disputes-test-plan.md`

**Descripción:**
Existe evidencia sustancial de especificación para P17-P21 (exportación de auditoría de directorio, evidencia de reconciliación, lectura pública de ledger, checkout de comercio, ciclo de disputas). Sin embargo, `spec-pending-work.md` solo registra P1–P10, y `traceability-matrix.md` no incluye filas para P17-P21 (solo las traza en documentos separados).

**Efecto práctico:**
No existe una vista consolidada del estado de P17-P21 en las fuentes principales. Un revisor que solo lea spec-pending-work.md y traceability-matrix.md desconocerá la existencia de estas fases posteriores.

**Recomendación:**
1. Agregar filas P17-P21 a `docs/traceability-matrix.md` para consolidar la vista de estado.
2. Opcionalmente, agregar una sección a `docs/spec-pending-work.md` que mencione P17-P21 como "trabajo posterior no incluido en P1–P10".

**Decisión requerida:** Determinar si P17-P21 son parte del alcance actual del proyecto o fases futuras fuera del alcance de esta auditoría.

### 4.3 Brecha: criterio de cierre del proyecto no definido

**Fuentes implicadas:**
- `spec.md` §18 define "Definición de terminado" para historias individuales
- Ningún documento define cuándo el proyecto completo está terminado

**Descripción:**
spec.md §18 establece cuándo una historia está terminada (código compilable, pruebas, documentación, etc.), pero no existe un criterio equivalente para declarar que el proyecto CholoPay Network en su totalidad está completo.

**Efecto práctico:**
No es posible afirmar objetivamente que el proyecto está terminado basándose únicamente en las especificaciones existentes. Esto podría llevar a confusiones sobre el estado de entregas o hitos.

**Recomendación:**
Agregar una sección a spec.md (por ejemplo, §19 o §30) que defina el criterio de cierre del proyecto completo. El criterio debería ser:
- Todos los requisitos normativos de spec.md están implementados o documentados como fuera de alcance
- Todas las fases planificadas (P1–P10, P13–P16, P17–P21 según corresponda) tienen evidencia de aceptación
- Todos los invariantes contables están verificados con pruebas
- La matriz de trazabilidad muestra un estado coherente
- Los límites sintéticos están documentados claramente

**Decisión requerida:** El responsable humano debe aprobar el criterio de cierre del proyecto.

### 4.4 Contradicción potencial: PR #56 (P25) no rastreada

**Fuentes implicadas:**
- PR #56 fusionada: "feat: verifica integridad transaccional y recuperación de pagos QR"
- `odd/tasks/p25-integridad-transaccional.md`
- `docs/spec-pending-work.md` (no menciona P25)
- `docs/traceability-matrix.md` (no menciona P25)

**Descripción:**
PR #56 fusionó evidencia de integridad transaccional para pagos QR (P25). La tarea ODD `p25-integridad-transaccional.md` documenta S1–S6 con aceptación completa. Sin embargo, ni spec-pending-work.md ni traceability-matrix.md mencionan P25.

**Efecto práctico:**
La evidencia de P25 existe pero no está consolidada en las vistas principales de estado del proyecto. Esto sugiere que P25 fue un slice de trabajo paralelo o una corrección que no fue integrado en el registro P1–P10.

**Recomendación:**
Determinar si P25 es:
1. Un sub-slice de P4 (CholoKey y QR) que debería integrarse en la evidencia de P4
2. Una corrección de integridad que pertenece a P2 (transferencia interbancaria)
3. Un punto independiente que debería agregarse como P25 a la matriz de trazabilidad

**Decisión requerida:** Clarificar la relación de P25 con P1–P10 y actualizar la documentación de estado accordingly.

### 4.5 Inconsistencia: estados de P13-P16 en traceability-matrix.md

**Fuentes implicadas:**
- `docs/traceability-matrix.md` (filas P13-P16 con estado "pendiente hasta merge")
- ADRs 0015–0019 (existen y están aceptados)
- Runbooks y planes de prueba para P13-P16 (existen)

**Descripción:**
La matriz marca P13-P16 como "pendiente hasta merge", pero los ADRs correspondientes (0015–0019) ya existen. Los runbooks y planes de prueba también existen. Esto sugiere que la especificación está escrita pero la implementación/evidencia no está fusionada en main.

**Efecto práctico:**
Un lector podría inferir que la especificación de P13-P16 no existe, cuando en realidad sí está documentada. El estado "pendiente hasta merge" se refiere a evidencia de implementación, no a la especificación.

**Recomendación:**
Clarificar en la matriz que:
- Columna "Estado" se refiere a estado de evidencia de implementación
- Columna "Código" indica dónde está la especificación/contrato
- Agregar una nota explicativa que diferencie "especificación escrita" de "evidencia de implementación fusionada"

**Decisión requerida:** Ninguna (clarificación documental).

## 5. Tabla de requisitos obligatorios con aceptación verificable

Basado en spec.md, se identifican los siguientes requisitos obligatorios para el producto sintético. La columna "Estado de evidencia" indica si existe evidencia observable en el repositorio actual.

| ID | Requisito (de spec.md) | Aceptación verificable | Estado de evidencia | Fuente de evidencia |
|----|----------------------|----------------------|---------------------|---------------------|
| R1 | Partida doble en ledger bancario y ledger de liquidación (§6.1) | Pruebas de invariantes que demuestren suma cero por asiento | Parcial | docs/ledger-invariants.md, pruebas de bank-core |
| R2 | Importes enteros en centavos USD, nunca float/double (§6.1) | Validación de tipo y pruebas de overflow | Parcial | docs/ledger-invariants.md, código de bank-core |
| R3 | Invariante A: suma de débitos/créditos = 0 (§6.1) | Pruebas concurrentes sin violaciones | Parcial | docs/ledger-invariants.md |
| R4 | Invariante B: cuentas restringidas sin saldo negativo (§6.1) | Pruebas de fondos insuficientes | Parcial | docs/ledger-invariants.md, P25 evidencia |
| R5 | Invariante C: una instrucción no crea dos liquidaciones (§6.1) | Pruebas de idempotencia y reconciliación | Parcial | P25 evidencia (idempotencia QR) |
| R6 | Invariante D: posiciones de liquidación conservadas (§6.1) | Conciliación interbancaria | Parcial | P2 evidencia |
| R7 | Invariante E: pago liquidado no se borra ni desliquida (§6.1) | Pruebas de devoluciones como operaciones nuevas | No verificado | No se encontró evidencia específica |
| R8 | Estados de transferencia interbancaria (§6.4) | Máquina de estados implementada y probada | Parcial | docs/interbank-state-machine.md, P2 evidencia |
| R9 | Protocolo de reserva/liquidación/abono (§6.3) | Evidencia de cada transición con recuperación | Parcial | P2 evidencia (outage recovery) |
| R10 | Directorio CholoKey con límites 5/20 (§23.2) | Pruebas de límites por cuenta | No verificado | No se encontró evidencia específica |
| R11 | Portabilidad de CholoKey (§23.2) | Flujo de portabilidad atómico | No verificado | No se encontró evidencia específica |
| R12 | Autenticación OIDC/OAuth 2.1 (§10) | Implementación de OIDC | No implementado | spec-pending-work.md P5 marca como pendiente |
| R13 | mTLS entre instituciones (§10) | Certificados y mTLS operativo | No implementado | spec-pending-work.md P5 marca como pendiente |
| R14 | Rate limiting (§10) | Implementación de rate limiting | Parcial | P5 evidencia (rate limiting sintético local) |
| R15 | Outbox transaccional (§11) | Outbox durable con deduplicación | Parcial | P7 evidencia |
| R16 | Kafka para eventos (§11) | Kafka recovery y deduplicación | Parcial | P7 evidencia |
| R17 | Backup/restore testados (§11) | Scripts de backup/restore con pruebas | Parcial | P7 evidencia (network-db único) |
| R18 | Health/readiness endpoints (§14) | /health/live y /health/ready con contratos | Parcial | P8 evidencia |
| R19 | Métricas Prometheus (§14) | /metrics con scrape Grafana | Parcial | P8 evidencia |
| R20 | Pruebas de carga 1k/10k/100k (§13) | CholoLab con resultados publicados | Parcial | P9 evidencia (lectura financiera sintética) |
| R21 | 100% FOSS (§22) | SBOM y escaneo de licencias | Parcial | sbom/dependencies.spdx.json existe |
| R22 | Tres bancos autónomos (P1) | Tres instancias con bases separadas | Completado en alcance P1 | P1 evidencia |
| R23 | Transferencia interbancaria completa (P2) | Costa→Sierra/Oriente con recovery | Parcial | P2 evidencia |
| R24 | APIs bancarias completas (P3) | Contrato OpenAPI validado | Parcial | P3 evidencia |
| R25 | CholoKey y QR (P4) | Lifecycle sintético | Parcial | P4 evidencia |
| R26 | Seguridad de usuario y servicio (P5) | Rate limiting + parsing bearer | Parcial | P5 evidencia |
| R27 | Facturadores persistentemente respaldados (P6) | Utilities y transit con recovery | Parcial | P6 evidencia |
| R28 | Outbox, Kafka y recuperación (P7) | HTTP outbox + Kafka + backup/restore | Parcial | P7 evidencia |
| R29 | Observabilidad (P8) | Health/readiness + métricas | Parcial | P8 evidencia |
| R30 | Pruebas de carga (P9) | Lectura financiera sintética | Parcial | P9 evidencia |
| R31 | Trazabilidad documental (P10) | Matriz + validador | Parcial | P10 evidencia |
| R32 | Ciclo durable de webhooks (P13) | Migraciones V1-V3 + worker | Pendiente de merge | ADR 0015, runbook existe |
| R33 | Backup/restore webhooks (P14) | Scripts custom + pruebas | Pendiente de merge | ADR 0017, runbook existe |
| R34 | Continuidad webhooks (P15) | Recovery de leases + métricas | Pendiente de merge | ADR 0018, runbook existe |
| R35 | Tránsito durable (P16) | Migración V2 + recovery | Pendiente de merge | ADR 0019, runbook existe |

**Nota:** "Parcial" indica que existe evidencia para el alcance sintético demostrado, pero no necesariamente para el requisito completo definido en spec.md. "No verificado" indica que no se encontró evidencia específica en el repositorio actual.

## 6. Lista de fuera de alcance

Basado en spec.md y docs/vision.md, los siguientes elementos están explícitamente fuera de alcance:

1. **Dinero real** — Todas las operaciones, cuentas, balances y claves son sintéticas (spec.md §1, docs/vision.md)
2. **Conexión a Pix/SPI/DICT reales** — No se implementa el protocolo oficial ni se afirma interoperabilidad real (spec.md §2, §23.2)
3. **Certificación regulatoria** — No se afirma cumplimiento PCI DSS, ISO 27001 ni regulación ecuatoriana sin auditoría formal (spec.md §10, §22)
4. **Datos personales reales** — No se almacenan cédulas, teléfonos ni cuentas reales (spec.md §10, docs/vision.md)
5. **Infraestructura de tarjetas PAN/CVV** — No se capturan ni procesan datos de tarjetas reales (spec.md §16)
6. **Dependencias pagas o cerradas** — Todos los componentes deben ser FOSS (spec.md §22)
7. **Servicios SaaS obligatorios** — El sistema debe ser autohospedable sin suscripciones (spec.md §22)
8. **OpenTelemetry/tracing distribuido** — Los metadatos `trace_id` son contractuales sintéticos, no spans W3C (traceability-matrix.md)
9. **SLO/SLI productivos** — Las métricas locales no se presentan como garantías de producción (spec-pending-work.md P8, P9)
10. **Kubernetes/Cloud** — K8s es opcional y posterior a las fases 0–1 (spec.md §15, §16)

## 7. Decisiones humanas necesarias

| Pregunta | Opciones razonables | Recomendación | Impacto | Documentos/requisitos bloqueados |
|----------|---------------------|---------------|---------|----------------------------------|
| ¿P17-P21 (exportación directorio, reconciliación, ledger público, commerce, disputas) son parte del alcance actual del proyecto? | Opción A: Sí, son fases posteriores planificadas<br>Opción B: No, son conceptos futuros fuera de alcance<br>Opción C: Decidir más tarde | Opción A — La evidencia (ADRs, OpenAPI, runbooks, planes de prueba) sugiere que estas fases están planificadas. Deberían integrarse en la vista de estado. | Si se elige A: agregar filas a traceability-matrix.md y actualizar spec-pending-work.md. Si se elige B: documentar explícitamente como fuera de alcance. | traceability-matrix.md, spec-pending-work.md, criterio de cierre del proyecto |
| ¿Cuál es la relación de P25 (integridad transaccional QR) con P1–P10? | Opción A: Es un sub-slice de P4 (CholoKey y QR)<br>Opción B: Es una corrección de P2 (transferencia interbancaria)<br>Opción C: Es un punto independiente P25 | Opción A — P25 demuestra integridad de pagos QR, que es parte de P4. La evidencia debería integrarse en la fila P4 de la matriz. | Si se elige A: actualizar fila P4 en traceability-matrix.md con referencia a PR #56. Si se elige C: agregar fila P25. | traceability-matrix.md, spec-pending-work.md |
| ¿Cuál es el criterio de cierre del proyecto completo? | Opción A: Todos los requisitos normativos de spec.md implementados + P1–P10 + P13–P16<br>Opción B: Todos los requisitos normativos de spec.md implementados + P1–P10 + P13–P16 + P17–P21<br>Opción C: Definir por el responsable humano con base en objetivos de portafolio | Opción C — El criterio de cierre debería definirse por el responsable humano considerando objetivos de portafolio, tiempo y recursos. Esta auditoría proporciona el inventario para informar esa decisión. | Una vez definido, documentar en spec.md y usar como referencia para hitos futuros. | spec.md, criterio de cierre del proyecto |
| ¿Debería agregarse una sección de "Definición de terminado del proyecto" a spec.md? | Opción A: Sí, agregar §19 o §30<br>Opción B: No, mantener solo definición de terminado de historias | Opción A — Agregar una sección que defina el criterio de cierre del proyecto completo clarificaría el estado de entregas. | Mejora claridad del estado del proyecto. Ayuda a evitar confusiones sobre cuándo el trabajo está completo. | spec.md |
| ¿Debería actualizarse el título de traceability-matrix.md para reflejar P13-P16? | Opción A: Sí, cambiar a "Matriz de trazabilidad P1–P9, P13–P16"<br>Opción B: No, mantener el título actual | Opción A — El título actual es incorrecto. Cambiarlo mejora la precisión documental. | Cambio cosmético de bajo riesgo. Mejora búsqueda y comprensión. | traceability-matrix.md |

## 8. Archivos modificados

Esta auditoría es **exclusivamente de especificaciones y documentación normativa**. No se han modificado:

- Código de aplicación
- Pruebas o fixtures
- Migraciones ni datos
- Compose, Dockerfiles, CI/CD, scripts operativos o configuración
- Secretos, credenciales, certificados o archivos generados
- Issues, PRs, ramas o commits

**Archivo creado:**
- `docs/spec-audit-2027-01-01.md` (este documento)

## 9. Validaciones documentales ejecutadas

| Validación | Comando/Herramienta | Resultado |
|------------|-------------------|-----------|
| Estado de rama Git | `git branch --show-current` | `feat/p25-integridad-transaccional` |
| Historial reciente | `git log --oneline -5` | 5 commits relacionados con P25 |
| Estado PR #56 | `gh pr view 56` | MERGED el 2027-01-02T01:53:47Z |
| Lectura de archivos normativos | Herramienta `read` | 15 archivos leídos completamente |
| Inventario de archivos | `find_file_by_name` | ADRs (24), OpenAPI (9), tareas ODD (60+), docs/architecture (7), docs/runbooks (26), docs/testing (12) |
| Verificación de memoria | `mem_current_project` | Proyecto detectado: `cholopay_network` |

No se ejecutaron pruebas de implementación, servicios Docker ni comandos que muten el entorno.

## 10. Conclusión

### 10.1 Qué quedó alineado en las especificaciones

1. **Jerarquía de fuentes propuesta** — Se definió una jerarquía clara para resolver conflictos: spec.md > vision.md > ADRs > OpenAPI > spec-pending-work.md > traceability-matrix.md > tareas ODD/runbooks.

2. **Inventario completo de fuentes normativas** — Se catalogaron 24 ADRs, 9 contratos OpenAPI, 60+ tareas ODD, 7 documentos de arquitectura, 26 runbooks y 12 planes de prueba.

3. **Contradicciones identificadas** — Se documentaron 5 contradicciones/brechas:
   - Título de traceability-matrix.md no coincide con contenido (P13-P16)
   - P17-P21 no rastreadas en spec-pending-work.md ni matriz principal
   - Criterio de cierre del proyecto no definido
   - P25 no rastreada en vistas principales
   - Estados de P13-P16 en matriz necesitan clarificación

4. **Requisitos obligatorios con estado de evidencia** — Se mapearon 35 requisitos obligatorios de spec.md con su estado de evidencia actual (completado, parcial, no verificado, pendiente de merge).

5. **Lista de fuera de alcance** — Se documentaron 10 elementos explícitamente fuera de alcance (dinero real, Pix real, certificación regulatoria, etc.).

6. **Decisiones humanas necesarias** — Se presentaron 5 decisiones pendientes con opciones, recomendaciones e impacto.

### 10.2 Qué todavía impide afirmar que el proyecto completo está terminado

1. **Criterio de cierre no definido** — No existe un criterio documentado que defina cuándo el proyecto CholoPay Network en su totalidad está completo. La definición de terminado en spec.md §18 se aplica solo a historias individuales.

2. **Brecha de trazabilidad P17-P21** — Las fases P17-P21 tienen especificación (ADRs, OpenAPI, runbooks, planes de prueba) pero no están integradas en las vistas principales de estado (spec-pending-work.md, traceability-matrix.md). No es posible afirmar el estado completo del proyecto sin consolidar esta información.

3. **P25 no integrada** — La evidencia de P25 (integridad transaccional QR) existe y está fusionada, pero no está rastreada en spec-pending-work.md ni traceability-matrix.md. Su relación con P1–P10 necesita clarificación.

4. **Requisitos no verificados** — Varios requisitos de spec.md no tienen evidencia verificada en el repositorio actual:
   - Invariante E (pago liquidado no se desliquida)
   - Límites 5/20 de CholoKey
   - Portabilidad de CholoKey
   - OIDC/OAuth 2.1
   - mTLS operativo
   - Pruebas de carga 10k/100k/1M (solo 1k/2k demostrados)

5. **P13-P16 pendientes de merge** — Aunque la especificación existe (ADRs, runbooks), la evidencia de implementación está marcada como "pendiente hasta merge" en la matriz. No es posible afirmar que estas fases están completadas sin verificar el estado de main.

6. **Decisiones humanas pendientes** — Las 5 decisiones identificadas en la sección 7 necesitan resolución por parte del responsable humano antes de poder afirmar un estado completo del proyecto.

### 10.3 Recomendaciones prioritarias

1. **Definir criterio de cierre del proyecto** — Agregar una sección a spec.md que establezca cuándo el proyecto completo está terminado. Esto debería incluir:
   - Lista de requisitos normativos que deben estar implementados o documentados como fuera de alcance
   - Lista de fases planificadas con evidencia de aceptación requerida
   - Verificación de invariantes contables
   - Estado coherente de la matriz de trazabilidad

2. **Consolidar P17-P21 en vistas principales** — Agregar filas para P17-P21 en traceability-matrix.md y opcionalmente mencionarlas en spec-pending-work.md como "trabajo posterior".

3. **Clarificar relación de P25** — Determinar si P25 es un sub-slice de P4, una corrección de P2, o un punto independiente, y actualizar la documentación de estado accordingly.

4. **Corregir título de traceability-matrix.md** — Cambiar el título para reflejar que cubre P1–P9, P13–P16.

5. **Resolver decisiones humanas** — El responsable humano debería revisar las 5 decisiones en la sección 7 y proporcionar dirección.

Una vez completadas estas acciones, las especificaciones estarán alineadas y será posible afirmar objetivamente el estado del proyecto con base en un criterio de cierre documentado.
