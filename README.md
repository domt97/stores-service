# stores-service

Store Management microservice for the **Order Management System (OMS)** — a multi-merchant marketplace.

[![Java](https://img.shields.io/badge/Java-17-blue)](https://openjdk.org/projects/jdk/17/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.3-brightgreen)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-blue)](https://www.postgresql.org/)

---

## System Context

`stores-service` is the owner of the **Store Management Bounded Context** within the OMS. It manages the full lifecycle of merchant stores, their product catalog, and merchandising. Other services consume its events or query it via REST.

```
┌──────────────────────────── Order Management System ────────────────────────────┐
│                                                                                 │
│   ┌───────────────────┐   ProductCreated     ┌──────────────────────────────┐   │
│   │                   │ ──── (Kafka) ──────► │                              │   │
│   │  stores-service   │                      │  inventory-service           │   │
│   │  [this service]   │ ◄──── REST ─────────►│                              │   │
│   │                   │                      └──────────────────────────────┘   │
│   └─────────┬─────────┘                                                         │
│             │  owns merchants (Postgres)                                        │
│             ▼                                                                   │
│   ┌──────────────────┐     ┌──────────────────────────────┐                     │
│   │  Postgres        │     │  promotion-service           │                     │
│   │  (DB store)      │     │  (ACL via PromotionClient)   │                     │
│   └──────────────────┘     └──────────────────────────────┘                     │
│                                                                                 │
└─────────────────────────────────────────────────────────────────────────────────┘
```

---

## Architecture

The service follows **Domain-Driven Design (DDD)** with **Hexagonal Architecture** (Ports & Adapters). Business logic is isolated in the domain layer with zero framework dependencies. Infrastructure concerns are adapters that implement outbound ports defined in the application layer.

```
┌──────────────────────────────────────────────────────────────────┐
│  PRIMARY ADAPTERS  (Driving Side)                                │
│  REST Controllers @WebAdapter · Import/Job Adapters              │
└───────────────────────────┬──────────────────────────────────────┘
                            │ calls inbound ports (Use Case interfaces)
┌───────────────────────────▼──────────────────────────────────────┐
│  APPLICATION LAYER                                               │
│                                                                  │
│  Inbound Ports     Use Case interfaces                           │
│  Use Cases         @UseCase services — orchestrate domain        │
│  Outbound Ports    Repository & Client interfaces                │
│  Mappers           Command ↔ Domain ↔ DTO (MapStruct)            │
└───────────────────────────┬──────────────────────────────────────┘
                            │ depends on
┌───────────────────────────▼──────────────────────────────────────┐
│  DOMAIN LAYER  (pure Java — no framework dependencies)           │
│                                                                  │
│  Aggregates        Store · StoreProduct · StoreCollection        │
│                    StoreAvailability                             │
│  Value Objects     StoreConfig · Address · typed IDs            │
│  Domain Events     ProductCreatedEvent · OutboxEvent             │
│  Invariants        Business rules enforced inside aggregates     │
└──────────────────────────────────────────────────────────────────┘
                            ▲ implemented by
┌──────────────────────────────────────────────────────────────────┐
│  SECONDARY ADAPTERS  (Driven Side)                               │
│  JPA Persistence · S3 · REST Clients                             │
└──────────────────────────────────────────────────────────────────┘
```

### Architecture Annotations

Custom stereotype annotations (from `oms-core`) make layer intent explicit:

| Annotation | Role |
|---|---|
| `@UseCase` | Application service / use case implementation |
| `@WebAdapter` | REST controller (primary adapter) |
| `@PersistenceAdapter` | Repository adapter (secondary adapter) |

---

## Domain Model

```
Store (Aggregate Root)
├── StoreConfig (Value Object)     — immutable, operational settings
├── Address (Value Object)         — from oms-core shared kernel
└── BusinessHour[] (Value Object)  — keyed by DayOfWeek, one per day

StoreProduct (Aggregate Root)
├── ProductSku[]  (Entity)         — variants with price/dimensions
└── ProductImage[] (Entity)        — gallery images

StoreCollection (Aggregate Root)
└── productIds: List<ProductId>    — cross-aggregate reference by ID only

StoreAvailability (Aggregate Root)
└── forced open/close windows with time range
```

**Key design decisions:**
- Aggregates reference each other by **typed ID only** — never by object reference
- Value Objects are **immutable** — `withUpdated()` returns a new instance; no setters
- `MerchantId` is a **first-class domain concept** threaded through all aggregates
- Typed ID wrappers (`StoreId`, `ProductId`, `MerchantId`) prevent primitive obsession

---

## Outbox Pattern (Reliable Event Publishing)

Domain events are published reliably via the **Transactional Outbox** pattern with **Debezium CDC**.

```
HTTP Request
    │
    ▼
CreateStoreProductUseCaseService  @Transactional
    ├── [1] storeProductRepository.create(product)   ──► PostgreSQL: store_products
    └── [2] outboxEventRepository.save(outboxEvent)  ──► PostgreSQL: INSERT outbox_events (id = eventId)
                                                                       DELETE outbox_events (same ids)
              └── atomic — all writes in the same transaction; the table stays empty

                    Debezium reads PostgreSQL WAL (no polling)
                                │
                                ▼
                    Kafka Topic: <event_type>  (e.g. ProductCreated)
                                │
                                ▼
                    inventory-service  (consumes ProductCreated)
```

No polling from the application — Debezium pushes the INSERTs from the WAL, guaranteeing **at-least-once delivery**;
its publication is insert-only, so the DELETEs never leave Postgres. The Kafka header `id` equals the payload `eventId`.
Never read `outbox_events` to see what was published: it is always empty (check the topic instead). A lost replication
slot loses the events of the gap for good (`development/docs/connectors.md`, *Runbook (postgres-cdc)*).

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 17 |
| Framework | Spring Boot 3.2.3 |
| ORM | Spring Data JPA · Hibernate 6.4 |
| Primary DB | PostgreSQL 16 |
| Merchants | PostgreSQL (table `merchants`, owned by this service) |
| File Storage | AWS S3 |
| Mapping | MapStruct 1.6.3 |
| Validation | Jakarta Validation · Hibernate Validator 8.0 |
| API Docs | SpringDoc OpenAPI 3.0 (Swagger UI) |
| Migrations | Flyway |
| Excel Import | Apache POI 5.4 |
| Build | Gradle |
| Shared Kernel | `oms-core` (pinned `coreVersion` from GitHub Packages; local composite build when `../oms-core` exists) |

### oms-core Shared Kernel

`oms-core` is the shared kernel of all OMS microservices, published to GitHub Packages and pinned per service (`coreVersion`); locally a sibling `../oms-core` is used as a composite build instead. It provides:
- **Typed IDs** — `StoreId`, `ProductId`, `MerchantId`, `CustomerId`, `SKU`, ...
- **Base classes** — `AggregateRoot`, `BaseDomain`
- **Cross-context VOs** — `Address`, `Money`, `PriceRange`
- **Exceptions** — `BusinessException`, `NotFoundException`, `ValidationException`
- **Annotations** — `@UseCase`, `@WebAdapter`, `@PersistenceAdapter`

---

## Getting Started

### Prerequisites

- Java 17+
- PostgreSQL 12+
- AWS credentials (for S3; or LocalStack for local dev)

### Database Setup

```sql
CREATE DATABASE store;
CREATE SCHEMA store;
```

Update `src/main/resources/application.yaml`:

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/store?currentSchema=store
    username: your_username
    password: your_password
```

Flyway migrations run automatically on startup.

### Run

```bash
# Any other profile: the import bucket has no default, set it or startup fails
AWS_S3_STORE_PRODUCT_BUCKET=<bucket> ./gradlew bootRun
```

```bash
# Local dev profile (uses LocalStack)
./gradlew bootRun --args='--spring.profiles.active=localdev'
```

```bash
# As a container, next to the infrastructure (development repo, docs/local-apps.md)
cd ../development/docker && ./apps.sh up
```

App starts on **http://localhost:8048**  
Health (management port, must be free too): **http://localhost:9048/actuator/health**  
Swagger UI: **http://localhost:8048/swagger-ui.html**

### Build

```bash
./gradlew bootJar
java -jar build/libs/stores-0.0.1-SNAPSHOT.jar
```

---

## Debezium CDC Setup

Enable logical replication in PostgreSQL (`postgresql.conf`):

```
wal_level = logical
```

Outside local dev, use a dedicated replication user instead of `postgres`:

```sql
CREATE USER debezium WITH REPLICATION LOGIN PASSWORD 'debezium';
GRANT CONNECT ON DATABASE store TO debezium;
GRANT USAGE ON SCHEMA store TO debezium;
GRANT SELECT ON store.outbox_events, store.debezium_heartbeat TO debezium;
GRANT INSERT, DELETE ON store.debezium_heartbeat TO debezium;
GRANT USAGE ON SEQUENCE store.debezium_heartbeat_id_seq TO debezium;
```

Register the connector with the `development` repo: the config is `docker/kafka-connect/connectors/postgres-cdc.json`,
applied by `docker/kafka-connect/register-connectors.sh` (credentials come from a git-ignored secrets file, never
from this README or the config). See `development/docs/connectors.md`, including the order to follow when the
outbox table gains a column that the connector places in a header (e.g. `correlation_context`, V9). The
publication and the heartbeat table `store.debezium_heartbeat` come from `docker/kafka-connect/sql/store-outbox-cdc.sql`
(run it after stores-service has started once and **before** V10 runs on a stack with the connector).

`route.topic.replacement=${routedByValue}` makes the **topic name equal to `event_type`**
(`ProductCreated`), keyed by `aggregate_id`. Without it Debezium would publish to
`outbox.event.ProductCreated` and consumers would receive nothing.

---

## Project Structure

```
src/main/java/com/dotran/oms/store/
├── domain/
│   ├── model/          Aggregate Roots (Store, StoreProduct, ...)
│   ├── valueobject/    Value Objects (StoreConfig)
│   ├── event/          Domain Events (OutboxEvent, ProductCreatedEvent)
│   ├── enums/          Domain enumerations
│   └── exception/      Domain exceptions
├── application/
│   ├── usecase/        Inbound port interfaces
│   ├── service/        Use case implementations (@UseCase)
│   ├── repository/     Outbound port interfaces
│   ├── client/         External service port interfaces
│   ├── command/        Input command objects
│   ├── dto/            Output DTOs
│   ├── event/          Outbox event factory
│   ├── mapper/         Application-layer MapStruct mappers
│   └── impex/          Bulk import pipeline
└── infrastructure/
    ├── rest/           REST controllers, request/response DTOs
    ├── persistence/    JPA adapters, entities, Spring Data repos
    ├── mapper/         Persistence-layer MapStruct mappers
    └── cloud/          AWS S3 adapters
```
