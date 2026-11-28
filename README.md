# NorthRail — Real-Time Payment & AML Settlement Engine

[![NorthRail CI & Security Gate](https://github.com/lucas-benatti/northrail/actions/workflows/ci.yml/badge.svg)](https://github.com/lucas-benatti/northrail/actions/workflows/ci.yml)

**NorthRail** is a cloud-native, event-driven core banking and real-time payment settlement platform inspired by **Payments Canada's Real-Time Rail (RTR)**. Built with **Java 21, Spring Boot, Apache Kafka, PostgreSQL, Redis, Keycloak, and Angular**, it demonstrates production-grade financial consistency, asynchronous risk evaluation, and Zero-Trust API security.

---

## System Architecture

```mermaid
flowchart LR
    subgraph Client ["Client & Identity Edge"]
        SPA["Angular Portal<br/>(Signals + In-Memory PKCE)"]
        KC["Keycloak OIDC<br/>(Realm: northrail)"]
        RD["Redis<br/>(Sliding-Window Rate Limit)"]
    end

    subgraph Core ["Core Banking Domain"]
        LS["ledger-service<br/>(Spring Boot / Java 21)"]
        PG1[("PostgreSQL<br/>northrail_ledger")]
    end

    subgraph Messaging ["Event Streaming Backbone"]
        KF["Apache Kafka (KRaft)<br/>Partition Key: sourceAccountId"]
        DLQ["Dead Letter Queue<br/>(.dlq)"]
    end

    subgraph Risk ["Compliance & Risk Domain"]
        FS["fraud-service<br/>(FINTRAC AML Rules)"]
        PG2[("PostgreSQL<br/>northrail_fraud")]
    end

    SPA -- "1. Auth Code + PKCE (S256)" --> KC
    SPA -- "2. POST /v1/transfers<br/>(Bearer JWT + Idempotency-Key)" --> RD
    RD -- "Quota OK (<= 5 req / 10s)" --> LS
    LS -- "3. ACID Tx: FOR UPDATE,<br/>Double-Entry, Outbox" --> PG1
    LS -. "4. Outbox Relay" .-> KF
    KF -- "5. Ordered per Account" --> FS
    FS -- "6. Inbox Deduplication &<br/>Velocity Check" --> PG2
    FS -- "7. FraudDecisionEvent" --> KF
    FS -. "Poison Pill (> 3 Retries)" .-> DLQ
    KF -- "8. Settle / Compensate" --> LS
```

---

## End-to-End Transfer Lifecycle

```mermaid
sequenceDiagram
    autonumber
    actor Customer as Customer (Angular SPA)
    participant Ledger as ledger-service
    participant DB as PostgreSQL (Ledger)
    participant Kafka as Apache Kafka
    participant Fraud as fraud-service

    Customer->>Ledger: POST /v1/transfers (JWT + Idempotency-Key)
    Ledger->>Ledger: Validate BOLA (account.ownerSubject == jwt.sub)
    Ledger->>DB: BEGIN TX -> SELECT FOR UPDATE (Canonical UUID Order)
    Ledger->>DB: Reserve available_balance & Insert DEBIT/CREDIT entries
    Ledger->>DB: Insert Transfer (PENDING) & OutboxEvent (UNPROCESSED)
    Ledger->>DB: COMMIT
    Ledger-->>Customer: 202 Accepted (status: PENDING)

    loop Outbox Relay (250ms)
        Ledger->>Kafka: Publish TransferInitiated (key = sourceAccountId)
    end

    Kafka->>Fraud: Consume TransferInitiated
    Fraud->>Fraud: Check processed_events (Inbox) & FINTRAC Velocity Rules
    Fraud->>Kafka: Publish FraudDecisionEvent (APPROVED / REJECTED)

    Kafka->>Ledger: Consume FraudDecisionEvent
    Ledger->>DB: BEGIN TX -> Update ledger_balance & status (SETTLED / REJECTED)
    Ledger->>DB: If REJECTED -> Insert compensating DEBIT/CREDIT entries & release hold
    Ledger->>DB: COMMIT

    Customer->>Ledger: GET /v1/transfers/{id} (RxJS Bounded Polling)
    Ledger-->>Customer: 200 OK (SETTLED or REJECTED)
```

---

## Architectural Decision Records (ADRs)

All major system design trade-offs are documented in `docs/adr/`:

| ADR | Title | Key Engineering Trade-offs |
| :--- | :--- | :--- |
| **[ADR-001](docs/adr/001-event-driven-ledger-and-outbox.md)** | Event-Driven Ledger & Transactional Outbox | Decouples synchronous payment intake (`202 Accepted`) from AML evaluation without dual-write risks using an atomic Outbox table (`FOR UPDATE SKIP LOCKED`) and Idempotent Inbox consumers. |
| **[ADR-002](docs/adr/002-double-entry-ledger-and-concurrency.md)** | Double-Entry Bookkeeping & Deadlock-Free Locking | Immutable `DEBIT`/`CREDIT` journal entries, base-10 `BigDecimal` / `NUMERIC(19,4)` with `HALF_EVEN` rounding, and pessimistic row locks (`SELECT ... FOR UPDATE`) ordered lexicographically by account UUID to prevent circular deadlocks. |
| **[ADR-003](docs/adr/003-kafka-partitioning-and-dlq.md)** | Kafka Partitioning & Dead Letter Queues | Partitions topics by `sourceAccountId` to guarantee strict per-account sequential ordering (critical for detecting rapid-fire structuring/smurfing) while isolating malformed messages via exponential backoff into `.dlq` topics. |
| **[ADR-004](docs/adr/004-edge-security-bola-and-pii-masking.md)** | Zero-Trust Edge Security, BOLA & PII Masking | Enforces resource ownership (`owner_subject == jwt.sub`) against OWASP API1 (BOLA/IDOR), distributed Redis rate limiting per user subject, and automatic Logback regex redaction of account numbers (`CA-******`) under PIPEDA guidelines. |
| **[ADR-005](docs/adr/005-spa-pkce-auth-and-reactive-polling.md)** | In-Memory PKCE Auth & Stateless Polling | Avoids `localStorage` XSS token exfiltration by holding OAuth2 PKCE tokens strictly in volatile Angular signals and uses bounded RxJS polling (`takeWhile`) so backend pods remain 100% stateless. |

---

## Security & Canadian Financial Compliance Highlights

* **FINTRAC AML Velocity Detection (`fraud-service`):** Evaluates single-transaction reporting thresholds (`>= CAD $10,000`) and sliding 10-minute cumulative velocity (`> CAD $9,500`) per source account to detect structuring (*smurfing*) attempts.
* **OWASP API Top 10 Mitigations:**
  * *API1 (BOLA/IDOR):* Cross-account debits are blocked with `403 Forbidden`; recipient lookups use a scoped `/v1/accounts/directory` projection that omits third-party balances.
  * *API4 (Unrestricted Resource Consumption):* Distributed Redis sliding-window limiter caps transfer creation at 5 requests per 10 seconds per authenticated `sub` (`429 Too Many Requests`) before acquiring database locks.
* **PIPEDA Privacy by Design:** Custom Logback `CompositeConverter` masks Canadian account identifiers and Bearer headers across all stdout logs automatically.
* **DevSecOps CI Gate (`.github/workflows/ci.yml`):** Automated Trivy Infrastructure-as-Code misconfiguration scanning alongside full integration test suites backed by real PostgreSQL, Apache Kafka, and Redis instances via **Testcontainers**.

---

## Local Quickstart

### Prerequisites
* **Docker & Docker Compose**
* **Java 21 (Temurin)** & **Node.js 22+**

### 1. Start Infrastructure (PostgreSQL, Kafka KRaft, Redis, Keycloak)
```bash
docker compose -f infra/local/docker-compose.yml up -d
```
* **Keycloak Admin / Realm (`northrail`):** `http://localhost:8180` (Demo users: `alice / alice123` and `bob / bob123`)
* **Kafka UI:** `http://localhost:8090`

### 2. Start Backend Microservices
```bash
# Terminal 1 — Core Ledger Service (Port 8080)
cd services/ledger-service && ./mvnw spring-boot:run

# Terminal 2 — Fraud & AML Service (Port 8081)
cd services/fraud-service && ./mvnw spring-boot:run
```

### 3. Start Angular Banking Portal
```bash
# Terminal 3 — Web Portal (Port 4200)
cd apps/northrail-portal && npm install && npm start
```
Open **`http://localhost:4200`**, sign in as `bob` to open a chequing account, then sign in as `alice` to test real-time settled transfers (`< CAD $9,500`) and automated AML smurfing rejections (`>= CAD $10,000` cumulative within 10 minutes).

---

## Running Integration & Concurrency Tests

Both microservices include end-to-end integration tests powered by **Testcontainers** validating concurrent idempotent replays, pessimistic lock safety, and BOLA authorization enforcement:

```bash
cd services/ledger-service && ./mvnw verify
cd services/fraud-service && ./mvnw verify
```