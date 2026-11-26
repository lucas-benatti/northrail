# ADR-003: Kafka Topic Topology, Account-Keyed Partitioning, and Dead Letter Queues

* **Status:** Accepted
* **Date:** 2026-11-25
* **Context:** NorthRail — Asynchronous Messaging Between Ledger and Fraud/AML Services

## Context and Problem Statement

Decoupling payment intake (`ledger-service`) from risk evaluation (`fraud-service`) requires an event streaming backbone capable of horizontal scaling while preserving strict per-account event ordering (to detect rapid-fire structuring/smurfing attacks) and preventing malformed messages ("poison pills") from stalling partition consumers.

## Decision

1. **Domain-Scoped Topics with Explicit Partitioning:**
   * `northrail.transfers.initiated` (3 partitions): Emitted by the Ledger Outbox Relay when funds are reserved (`PENDING`).
   * `northrail.fraud.decided` (3 partitions): Emitted by the Fraud/AML service after risk evaluation (`APPROVED` or `REJECTED`).
   * `northrail.transfers.initiated.dlq` (1 partition): Quarantine topic for unrecoverable consumer failures.

2. **Strict Per-Account Ordering via `sourceAccountId` Partition Key:**
   * All transfer events use `sourceAccountId` as the Kafka record key. Kafka's deterministic murmur2 hash routes every event originating from the same account to the exact same partition, guaranteeing sequential evaluation by a single consumer thread without sacrificing cluster-wide parallelism across distinct accounts.

3. **Schema-Decoupled JSON Payloads & Resilience Policy:**
   * Services exchange UTF-8 JSON strings (`StringSerializer`/`StringDeserializer`) mapped explicitly via DTOs rather than coupling consumers to Java class headers.
   * Consumers apply a `DefaultErrorHandler` configured with `ExponentialBackOff` (1s, 2s, 4s) followed by a `DeadLetterPublishingRecoverer` that routes exhausted messages to `.dlq` topics for operational replay.

## Consequences

### Positive
* **Velocity Fraud Detection:** Sequential per-account processing allows the Fraud service to accurately aggregate sliding-window transfer volumes (e.g., FINTRAC CAD $10,000 structuring thresholds).
* **Partition Isolation:** Poison pills are quarantined after bounded retries without blocking healthy customer transfers sharing the same partition.

### Negative / Trade-offs
* **Hot-Key Skew Potential:** A single institutional account generating extreme traffic will concentrate load on one partition, requiring partition count tuning if throughput per account exceeds single-thread capacity.