# ADR-005: In-Memory OAuth2 PKCE Authentication and Stateless Reactive Polling in Angular

* **Status:** Accepted
* **Date:** 2026-11-26
* **Context:** NorthRail — Customer Banking Portal (`apps/northrail-portal`)

## Context and Problem Statement

The browser-based Angular portal must authenticate customers against Keycloak without storing bearer tokens in `localStorage` (mitigating XSS token exfiltration) and reflect asynchronous Kafka settlement transitions (`PENDING` -> `SETTLED`/`REJECTED`) across horizontally scaled, stateless backend replicas.

## Decision

1. **OAuth2 Authorization Code Flow with PKCE (S256) & In-Memory Token Storage:**
   * The Angular SPA executes the OAuth2 PKCE flow directly against Keycloak (`northrail` realm) using the browser Web Crypto API (`SHA-256`).
   * Access tokens are stored strictly in volatile application memory (Angular `signal`) rather than `localStorage` or `sessionStorage`, and attached via a functional `HttpInterceptor`.

2. **Bounded Reactive Short Polling (RxJS) for Async Finality:**
   * Rather than pinning stateful SSE or WebSocket connections to individual backend pods, the UI polls `GET /v1/transfers/{id}` every 1,000 ms using RxJS `timer`, `switchMap`, and `takeWhile(..., true)`, terminating immediately upon reaching a terminal state (`SETTLED` or `REJECTED`) or a bounded timeout.

## Consequences

### Positive
* **XSS Token Hardening:** Eliminates persistent browser storage scraping of active banking JWTs.
* **Stateless Backend Scalability:** Any replica behind a load balancer can serve polling reads directly from PostgreSQL without sticky sessions or socket backplanes.

### Negative / Trade-offs
* **Full Page Reload Clears Session:** Because tokens live exclusively in memory, refreshing the browser tab requires re-authenticating via Keycloak's SSO session cookie (which completes silently in milliseconds if the Keycloak session is still active).