# CholoPay Network

CholoPay Network es un ecosistema educativo y completamente simulado de pagos interoperables. No mueve dinero real, no se conecta con Pix/SPI/DICT, no representa a un banco ni a una autoridad pública y no almacena datos personales reales.

Este repositorio contiene especificaciones, ADRs, contratos, servicios sintéticos y evidencia de distintas tareas ODD. Que un componente o fase aparezca aquí o esté fusionado no implica que todo su alcance esté aceptado ni que el proyecto esté cerrado; consulta la matriz de trazabilidad y el registro de decisiones pendientes.

## Arquitectura del Sistema

```mermaid
flowchart TB
    subgraph "External Actors"
        Customer["👤 Synthetic Customer"]
        Merchant["🏪 Synthetic Merchant"]
        Operator["👨‍💼 Operator Console"]
    end

    subgraph "Public Gateway Layer"
        Gateway["🟢 Gateway<br/>Node.js/TypeScript<br/>cholopay-gateway"]
    end

    subgraph "CholoPay Network"
        Network["🐹 CholoNet<br/>Go<br/>Directory & Settlement"]
    end

    subgraph "Bank Participants"
        BankCosta["🍃 Bank Costa<br/>Spring Boot<br/>bank-core"]
        BankSierra["🍃 Bank Sierra<br/>Spring Boot<br/>bank-core"]
        BankOriente["🍃 Bank Oriente<br/>Spring Boot<br/>bank-core"]
    end

    subgraph "Synthetic Billers"
        Utilities["🐍 CholoServicios<br/>Python<br/>Utilities Biller"]
        Transit["🐹 CholoTránsito<br/>Go<br/>Transit Authority"]
    end

    subgraph "Supporting Services"
        Commerce["🛒 Commerce<br/>Checkout Sandbox"]
        Disputes["⚖️ Disputes<br/>Claims Lab"]
        WebhookWorker["📨 Webhook Worker<br/>Delivery Processing"]
    end

    subgraph "Data Layer"
        NetworkDB["🐘 PostgreSQL<br/>Network DB"]
        CostaDB["🐘 PostgreSQL<br/>Costa DB"]
        SierraDB["🐘 PostgreSQL<br/>Sierra DB"]
        OrienteDB["🐘 PostgreSQL<br/>Oriente DB"]
        GatewayDB["🐘 PostgreSQL<br/>Gateway DB"]
        CommerceDB["🐘 PostgreSQL<br/>Commerce DB"]
        DisputesDB["🐘 PostgreSQL<br/>Disputes DB"]
        UtilitiesDB["🐘 PostgreSQL<br/>Utilities DB"]
        TransitDB["🐘 PostgreSQL<br/>Transit DB"]
    end

    subgraph "Infrastructure"
        Redis["🔴 Redis<br/>Cache/Ephemeral"]
        Kafka["⚡ Kafka<br/>Optional Events"]
    end

    Customer -->|Opens accounts & authorizes| BankCosta
    Customer -->|Opens accounts & authorizes| BankSierra
    Customer -->|Opens accounts & authorizes| BankOriente
    Merchant -->|Creates payment intents| Gateway
    Operator -->|Supervises & reconciles| Network

    Gateway -->|Requests coordination| Network
    Gateway -->|Publishes obligations| Utilities
    Gateway -->|Publishes obligations| Transit
    Gateway -->|Sends webhooks| WebhookWorker

    BankCosta <-->|mTLS / signed messages| Network
    BankSierra <-->|mTLS / signed messages| Network
    BankOriente <-->|mTLS / signed messages| Network

    Network -->|Settlement coordination| BankCosta
    Network -->|Settlement coordination| BankSierra
    Network -->|Settlement coordination| BankOriente

    Gateway --> Commerce
    Gateway --> Disputes

    BankCosta --> CostaDB
    BankSierra --> SierraDB
    BankOriente --> OrienteDB
    Network --> NetworkDB
    Gateway --> GatewayDB
    Commerce --> CommerceDB
    Disputes --> DisputesDB
    Utilities --> UtilitiesDB
    Transit --> TransitDB

    Network --> Redis
    Network --> Kafka
    Kafka -->|"Audit / Notification<br/>Projections"| Network

    classDef external fill:#e1f5fe,stroke:#01579b,stroke-width:2px
    classDef gateway fill:#fff3e0,stroke:#e65100,stroke-width:2px
    classDef network fill:#f3e5f5,stroke:#4a148c,stroke-width:2px
    classDef bank fill:#e8f5e9,stroke:#1b5e20,stroke-width:2px
    classDef biller fill:#fce4ec,stroke:#880e4f,stroke-width:2px
    classDef support fill:#fff9c4,stroke:#f57f17,stroke-width:2px
    classDef database fill:#e0f2f1,stroke:#004d40,stroke-width:2px
    classDef infra fill:#f5f5f5,stroke:#616161,stroke-width:2px

    class Customer,Merchant,Operator external
    class Gateway gateway
    class Network network
    class BankCosta,BankSierra,BankOriente bank
    class Utilities,Transit biller
    class Commerce,Disputes,WebhookWorker support
    class NetworkDB,CostaDB,SierraDB,OrienteDB,GatewayDB,CommerceDB,DisputesDB,UtilitiesDB,TransitDB database
    class Redis,Kafka infra
```

## Estructura del Proyecto

```
CholoPay_Network/
├── 📋 adr/                          # Architecture Decision Records
├── 📐 api/                          # OpenAPI specifications
├── 📝 backlog/                      # Phase backlogs (0, 1, 2)
├── 🏦 bank-core/                    # Spring Boot bank core (Costa, Sierra, Oriente)
├── 🧪 chololab/                     # Testing laboratory
├── 🔧 ci/                           # CI scripts
├── 🛒 commerce/                     # Checkout sandbox (Python)
├── 💾 db/                           # Shared database migrations
├── ⚖️ disputes/                     # Disputes lab (Python)
├── 📚 docs/                         # Documentation (architecture, runbooks, security)
├── 🟢 gateway/                      # Public gateway (Node.js/TypeScript)
├── 🏗️  infra/                        # Docker Compose, observability, scripts
├── 📱 mobile/                       # Flutter wallet app
├── 🐹 network/                      # CholoNet - Go network service
├── 📋 odd/                          # Open Design Documentation tasks
├── 📦 sbom/                         # Software Bill of Materials
├── 🚌 transit/                      # Transit authority (Go)
├── 🔌 utilities/                    # Utilities biller (Python)
├── 🌐 web/                          # Web panels (Next.js, Angular, Vite)
│   ├── bank-costa/                  # Costa bank web panel
│   ├── bank-oriente/                # Oriente bank web panel
│   ├── bank-sierra/                 # Sierra bank web panel
│   └── operator/                    # Operator console
├── 📨 webhook-worker/               # Webhook delivery worker (Node.js/TypeScript)
├── 📄 CODE_OF_CONDUCT.md
├── 🤝 CONTRIBUTING.md
├── ⚖️ LICENSE
├── 🔨 Makefile
├── ⚠️  NOTICE
├── 📖 README.md
├── 🔒 SECURITY.md
└── 📋 spec.md                       # Complete specification
```

## Patrones de Arquitectura por Componente

| Componente | Tecnología | Arquitectura | Descripción |
|------------|------------|--------------|-------------|
| 🏦 **bank-core** | 🍃 Spring Boot (Java) | **Layered con Dominio Rico** | Separación en capas: `domain/` (entidades de dominio: Account, Journal, LedgerEntry), `api/` (controllers REST), `service/` (servicios de aplicación con JDBC), `security/` (autenticación), `outbox/` (pattern para eventos). El dominio encapsula lógica de negocio con invariantes de saldo y reserva. |
| 🐹 **network** | 🐹 Go | **Modular Monolith** | Estructura modular bajo `internal/` con dominios separados: `directory/`, `instruction/`, `message/`, `orchestration/`, `routing/`, `settlement/`, `transfer/`. Cada módulo tiene su propio `store.go`, `http.go` y tests. Comunicación interna entre módulos via interfaces. |
| 🟢 **gateway** | 🟢 Node.js/TypeScript | **Layered Simple** | HTTP handler (`server.ts`) + store (`webhook-store.ts`) para persistencia. Arquitectura en capas simple con separación de rutas, middleware y lógica de negocio in-memory. |
| 🛒 **commerce** | 🐍 Python (std lib) | **Monolito Simple** | Aplicación monolítica con `app.py` usando `http.server` (biblioteca estándar), migraciones PostgreSQL y tests. Persistencia vía snapshot JSONB transaccional. |
| ⚖️ **disputes** | 🐍 Python (std lib) | **Monolito Simple** | Servicio aislado con `app.py` usando `http.server` (biblioteca estándar), migraciones y tests. Máquina de estados de disputas con eventos inmutables en JSONB. |
| 🚌 **transit** | 🐹 Go | **Monolito Simple** | API HTTP con `app.py`, migraciones PostgreSQL y scripts de migración. Lógica de dominio para registros, multas y obligaciones. |
| 🔌 **utilities** | 🐍 Python (std lib) | **Monolito Simple** | API REST simple con `app.py` usando `http.server` (biblioteca estándar) y tests. Gestión de facturas y payment intents sintéticos. |
| 📨 **webhook-worker** | 🟢 Node.js/TypeScript | **Worker Pattern** | Worker que consume filas `webhook_outbox` con `FOR UPDATE SKIP LOCKED`, aplica timeout/backoff y persiste estado en PostgreSQL. |
| 🌐 **web/bank-costa** | ⚛️ Next.js | **SPA con Server Components** | Panel web bancario con Next.js App Router y Server Components. |
| 🌐 **bank-oriente** | ⚛️ Vite + React | **SPA** | Panel web bancario con Vite y React. |
| 🌐 **bank-sierra** | 🅰️ Angular | **SPA** | Panel web bancario con Angular standalone components. |
| 🌐 **operator** | ⚛️ Vite + React | **SPA** | Consola de operador para monitoreo y proyecciones. |
| 📱 **mobile/wallet** | 🦎 Flutter | **Mobile App** | Aplicación móvil wallet con arquitectura capas (UI, Logic, Data). |

### Patrones Transversales

- **Outbox Pattern**: Usado en `bank-core` y `network` para garantizar entrega at-least-once de eventos.
- **Double-Entry Bookkeeping**: Implementado en `bank-core` con journals equilibrados.
- **Idempotency**: Implementado en todos los endpoints de mutación vía `Idempotency-Key`.
- **Skip Locked**: Usado en `webhook-worker` para procesamiento concurrente seguro.
- **Domain Events**: Eventos de dominio persistidos para outbox/inbox pattern.

## Regla de uso exclusivo de Docker

El proyecto está diseñado para que un checkout nuevo necesite únicamente **Docker Engine y el complemento Compose**. No instales Java, Maven, Gradle, Node, Go, PostgreSQL, Redis, Kafka, Python ni clientes de bases de datos en el host para compilar, probar o ejecutar CholoPay. Las imágenes de compilación y prueba contienen sus propias cadenas de herramientas.

La pila Compose predeterminada no vincula ninguna base de datos, Redis, Kafka ni puerto de aplicación al host. Los servicios se comunican en una red Docker privada, por lo que el flujo normal no puede colisionar con puertos del host:

```bash
docker compose --env-file infra/config.env.template -f infra/compose.yaml config
docker compose --env-file infra/config.env.template -f infra/compose.yaml up -d network-db costa-db sierra-db oriente-db bank-core
docker compose --env-file infra/config.env.template -f infra/compose.yaml --profile test run --rm bank-core-test
./infra/scripts/smoke.sh
docker compose --env-file infra/config.env.template -f infra/compose.yaml down
```

`make` es solamente un envoltorio opcional de conveniencia; no es un prerrequisito del proyecto. Usa `docker compose` directamente en un checkout exclusivo de Docker. La compilación de la imagen usa varias etapas y ejecuta Maven dentro de `bank-core/Dockerfile`.

## Límites

- `cholopay-architecture`: este repositorio: ADR, diagramas, contratos, modelo de amenazas, runbooks y backlog.
- `cholopay-infra`: entorno FOSS local; el primer diseño Compose está en `infra/` mientras se completa la separación de repositorios.
- `cholopay-network`: red central en Go y ledger de liquidación (repositorio futuro).
- `cholopay-bank-core`: núcleo bancario parametrizado en Java/Spring Boot, desplegado de forma independiente para Costa, Sierra y Oriente (repositorio futuro).

Las tres instancias bancarias tienen bases PostgreSQL, credenciales, claves y ledgers separados. La red nunca escribe directamente en una base bancaria. Kafka es un transporte opcional de eventos; los ledgers PostgreSQL siguen siendo la fuente de verdad.

## Documentación

- [Visión y límites](docs/vision.md)
- [Contexto C4](docs/c4-context.md) y [contenedores C4](docs/c4-containers.md)
- [Protocolo de transferencias y máquina de estados](docs/transfer-protocol.md)
- [Invariantes del ledger](docs/ledger-invariants.md)
- [Modelo de amenazas](docs/security-threat-model.md)
- [Estrategia de pruebas](docs/testing-strategy.md)
- [Trabajo pendiente de `spec.md`](docs/spec-pending-work.md)
- [Matriz de trazabilidad y evidencia](docs/traceability-matrix.md)
- [Índice de ADRs](adr/README.md)
- Contratos OpenAPI 3.1.2: [banco](api/bank.openapi.yaml), [ledger público](api/bank-public-ledger.openapi.yaml), [red](api/network.openapi.yaml), [directorio](api/network-directory.openapi.yaml), [gateway](api/gateway.openapi.yaml), [comercio](api/commerce.openapi.yaml), [disputas](api/disputes.openapi.yaml), [conciliación](api/reconciliation.openapi.yaml) y [tránsito](api/transit.openapi.yaml)
- Runbooks: [fase 0 local](docs/runbooks/phase-0-local.md), [P8 observabilidad](docs/runbooks/p8-observability.md), [P8 métricas](docs/runbooks/p8-metrics.md), [P9 rendimiento](docs/runbooks/p9-performance.md), [P13 webhooks integrales](docs/runbooks/p13-webhook-integral.md), [P14 backup/restore webhook](docs/runbooks/p14-webhook-backup-restore.md), [P15 continuidad webhook](docs/runbooks/p15-webhook-continuity.md) y [ciclo completo P9–P15](docs/runbooks/webhook-full-lifecycle.md)
- [Inventario FOSS](sbom/dependencies.spdx.json)
- [Backlog de la fase 0](backlog/phase-0.md)
- [Núcleo bancario de la fase 1](bank-core/README.md)
- [Máquina de estados interbancaria](docs/interbank-state-machine.md)
- [Esqueleto de red de la fase 2](network/README.md)
- [Backlog de la fase 2](backlog/phase-2.md)

## Licencia

El código está bajo Apache-2.0 salvo que un repositorio futuro indique lo contrario. La documentación está bajo CC BY 4.0. Todos los datos de demostración deben ser sintéticos. Consulta `LICENSE`, `NOTICE` y `SECURITY.md`.
