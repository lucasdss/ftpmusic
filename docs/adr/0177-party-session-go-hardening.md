# ADR 0177 — Party session Go hardening (pass 1)

Date: 2026-12-01  
Status: Accepted  
Related: ADR-0169, ADR-0174, specs/party-session-go-hardening-spec.md

## Context

A Go deep review of `ftpmusic-session` found projection writes that could
report success without updating the row, join without a join code, reflective
CORS with credentials, and GC that ignored per-session `ExpiresAt` while
leaving Mode B suggestions in memory.

## Decision

1. Treat projection updates as fail-closed (`RowsAffected` + heartbeat errors).
2. Require a matching `joinCode` on every Join.
3. CORS allowlist = `PUBLIC_BASE_URL` origin ∪ `CORS_ORIGINS`.
4. GC expires on idle **or** `ExpiresAt`, and clears in-memory suggestions.
5. Disallow kicking the host role or self.

## Consequences

- Playback-node must handle non-2xx heartbeats (retry / re-register).
- Deployments that serve the SPA from another origin must set `CORS_ORIGINS`.
- Shorter create-time `idleTtlSeconds` actually ends the party.
