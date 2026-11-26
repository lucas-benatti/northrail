# ADR-002: Double-Entry Bookkeeping, Exact Decimal Arithmetic, and Deadlock-Free Pessimistic Locking

* **Status:** Accepted
* **Date:** 2026-11-25
* **Context:** NorthRail — Core Ledger Service (`ledger-service`)

## Context and Problem Statement

Financial ledgers must guarantee zero monetary precision loss, full auditability for regulatory compliance (OSFI guidelines), and strict protection against race conditions or database deadlocks when concurrent transfers target the same accounts. Mutating a single balance column in place fails audit requirements, binary floating-point types introduce rounding drift, and naive row locking across bidirectional transfers risks circular deadlocks.

## Decision

1. **Double-Entry Immutable Ledger with Materialized Account Balances:**
   * Every transfer records immutable debit and credit rows in `ledger_entries` summing to zero (`DEBIT` negative, `CREDIT` positive). Rows in `ledger_entries` are append-only and never updated or deleted; rejections generate explicit compensating entries.
   * The `accounts` table maintains materialized `ledger_balance` (settled funds) and `available_balance` (spendable funds after `PENDING` holds) updated within the same ACID transaction as ledger entries, enforced by database-level `CHECK (available_balance >= 0)` constraints.

2. **Exact Base-10 Monetary Representation:**
   * All monetary values are represented as `java.math.BigDecimal` in application code and `NUMERIC(19, 4)` in PostgreSQL, applying `RoundingMode.HALF_EVEN` (Banker's Rounding) to prevent binary floating-point drift and support multi-currency fractional precision.

3. **Pessimistic Row Locking with Canonical Lock Ordering:**
   * Account mutations acquire row-level exclusive locks (`SELECT ... FOR UPDATE`) to serialize high-contention access without optimistic retry storms.
   * To eliminate deadlocks during simultaneous bidirectional transfers (`Account A <-> Account B`), services always sort target account UUIDs in ascending lexicographical order before acquiring database locks.

## Consequences

### Positive
* **Regulatory Auditability:** Every dollar movement is traceable through an immutable double-entry journal.
* **Mathematical & Concurrency Safety:** Database constraints and canonical lock ordering prevent overdrafts, double-spending, and circular deadlocks.

### Negative / Trade-offs
* **Lock Contention on Hot Accounts:** High-frequency merchant or settlement accounts serialize writes at the database row level, requiring transactions to remain short-lived (strictly no external network calls inside `@Transactional` blocks, as enforced by ADR-001).