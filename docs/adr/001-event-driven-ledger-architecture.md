# ADR-001: Event-Driven State Machine, Transactional Outbox, and Idempotent Consumers for Core Ledger

* **Status:** Accepted
* **Date:** 2026-11-23
* **Context:** NorthRail — Real-Time Payment Settlement & Fraud Detection Engine

## Context and Problem Statement

NorthRail models a real-time payment rail inspired by Canada's Real-Time Rail (RTR) and Interac e-Transfer. When a customer initiates a transfer (`POST /v1/transfers`), the system must satisfy two competing architectural forces:

1. **Low Latency & High Availability:** Customers expect sub-second acknowledgment, and core payment acceptance must remain available even if downstream Fraud/AML scoring engines experience high latency or transient outages.
2. **Financial Integrity & Regulatory Compliance:** Funds must be protected against double-spending under high concurrency, and no transfer may be externally settled without clearing Fraud/AML checks. Furthermore, state mutations in the relational database and event publications to the message broker must not diverge under process crashes.

## Decision

We adopt an **Event-Driven State Machine architecture** backed by three core distributed systems patterns:

1. **Asynchronous State Machine with Upfront Balance Reservation:**
   * Synchronous requests validate edge rate limits (Redis) and execute an ACID balance reservation in PostgreSQL, transitioning the transfer to `PENDING` (reducing `available_balance` while holding `ledger_balance`) and returning `202 Accepted`.
   * Fraud/AML evaluation occurs asynchronously via Apache Kafka (`northrail.transfers.initiated`). Upon receiving `TransferApproved` or `TransferRejected`, the Ledger transitions the transfer to `SETTLED` or executes a compensating reversal to `REJECTED`.

2. **Transactional Outbox Pattern (Eliminating Dual-Write):**
   * To prevent lost events or phantom messages between PostgreSQL and Kafka without slow distributed transactions (2PC/XA), business records and outbound domain events are persisted atomically within the same local `@Transactional` boundary using an `outbox_events` table.
   * An asynchronous Outbox Relay polls unprocessed records using `SELECT ... FOR UPDATE SKIP LOCKED` and publishes them to Kafka, guaranteeing **At-Least-Once** delivery.

3. **Idempotent Consumer Pattern (Handling At-Least-Once Duplicates):**
   * Every outbox event is assigned an immutable `event_id` (UUID) at creation time.
   * Consumers record `event_id` in a `processed_events` table (`PRIMARY KEY`) inside the same local transaction that mutates ledger balances, relying on PostgreSQL's atomic unique constraint enforcement alongside conditional state transitions (`WHERE status = 'PENDING'`) to safely ignore duplicate deliveries.

## Consequences

### Positive
* **Fault Isolation:** Outages or latency spikes in the Fraud/AML service degrade final settlement time (`PENDING` queue depth) without bringing down customer payment intake or exhausting database connection pools.
* **Zero Data Loss & No Double-Spending:** Atomic DB locking prevents race conditions on account balances, while the Outbox + Inbox combination guarantees eventual consistency without duplicate credits.
* **Auditability:** Every state transition and event ID is persisted, providing an immutable audit trail aligned with banking compliance expectations.

### Negative / Trade-offs
* **Eventual Consistency on Final Settlement:** Clients receive an immediate `202 Accepted` reservation rather than instant final settlement, requiring real-time status updates (via SSE/WebSockets) in the Angular client.
* **Operational Overhead:** Requires periodic cleanup/archiving jobs (or partitioning) for `outbox_events` and `processed_events` tables to prevent unbounded table growth.