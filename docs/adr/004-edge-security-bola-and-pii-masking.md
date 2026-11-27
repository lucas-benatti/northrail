# ADR-004: Zero-Trust Edge Security, BOLA Prevention, Distributed Rate Limiting, and Automated PII Log Masking

* **Status:** Accepted
* **Date:** 2026-11-26
* **Context:** NorthRail — Security Hardening & Regulatory Compliance (OWASP API Top 10 / PIPEDA / OSFI)

## Context and Problem Statement

Exposing payment initiation endpoints requires strict controls against Broken Object Level Authorization (BOLA / OWASP API1:2023), burst traffic exhaustion of pessimistic database row locks, and inadvertent leakage of Personally Identifiable Information (PII) into centralized log aggregators under Canadian privacy legislation (PIPEDA).

## Decision

1. **OAuth2 / OIDC Resource Server with Resource-Ownership Enforcement (BOLA Defense):**
   * `ledger-service` validates RS256 JWTs issued by Keycloak and maps `realm_access.roles` to Spring Security authorities (`ROLE_CUSTOMER`, `ROLE_FRAUD_ANALYST`, `ROLE_ADMIN`).
   * Accounts are bound to an immutable identity provider subject (`owner_subject` matching the JWT `sub` claim). Every debit operation verifies `account.ownerSubject == jwt.sub`, rejecting unauthorized cross-account attempts with `403 Forbidden`.

2. **Distributed Sliding-Window Rate Limiting via Redis:**
   * A custom servlet filter (`RedisRateLimitFilter`) executing immediately after JWT authentication enforces a strict quota of **5 write requests per 10 seconds per authenticated `sub`** using atomic Redis `INCR`/`EXPIRE` operations, returning `429 Too Many Requests` before database connections or row locks are acquired.

3. **Pipeline-Level PII Log Masking (Logback):**
   * A custom Logback `CompositeConverter` (`PiiMaskingConverter`) intercepts all formatted log messages prior to stdout emission, redacting Canadian account numbers (`CA-\d+`) and Bearer tokens via compiled regular expressions.

## Consequences

### Positive
* **Eliminates BOLA / IDOR:** Valid customer tokens cannot initiate transfers from third-party accounts or enumerate unauthorized balances.
* **Protects Database Connection Pools:** Burst attacks are shed at the Redis edge in sub-millisecond time without queuing on PostgreSQL `FOR UPDATE` locks.
* **Compliance by Default:** Developers cannot accidentally log raw account numbers.

### Negative / Trade-offs
* **Infrastructure Dependency:** Redis unavailability must fail-open or fail-closed explicitly (configured to fail-open with alert logging so a cache outage does not halt legitimate banking operations).