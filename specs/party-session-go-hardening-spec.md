# Spec: Party session Go hardening (pass 1)

Status: Active  
Date: 2026-12-01  
Related: ADR-0169, ADR-0174, ADR-0177,
[`docs/NAVIDROME_SESSION_SIDECAR.md`](../docs/NAVIDROME_SESSION_SIDECAR.md)

## Problem

Deep Go review of `ftpmusic-session` found solid CAS / Mode B design, but:

1. `PatchProjection` ignores `RowsAffected`; heartbeat can report success when the
   write no-ops; heartbeat also swallows store errors.
2. `Join` treats empty `joinCode` as OK — knowing `sessionId` bypasses the share
   code when PIN is off.
3. CORS reflects any `Origin` with `Allow-Credentials: true`.
4. GC uses only global `IdleTTL` vs `last_activity_at`; per-session `ExpiresAt`
   from create is ignored; expired sessions do not clear in-memory suggestions.

## Contracts

### Projection CAS

- `PatchProjection` must require exactly one row updated (`RowsAffected == 1`).
  Otherwise return `ErrConflict` or `ErrNotFound`.
- `Heartbeat` must **return** store errors (not swallow). May retry projection a
  few times on conflict. `TouchActivity` alone is not a success substitute.

### Join code

- `Join` requires non-empty `joinCode` that constant-time-equals the session’s
  code. Empty or mismatch → forbidden (`ErrInvalidJoinCode`).
- PIN checks unchanged.

### CORS

- Allowlist from `PUBLIC_BASE_URL` origin plus optional `CORS_ORIGINS`
  (comma-separated).
- Reflect `Access-Control-Allow-Origin` **only** for allowlisted Origins.
- Keep `Allow-Credentials: true` only when an allowlisted Origin is echoed.
- Set `Vary: Origin`. No open `*` with credentials.

### GC / TTL

- Expire sessions when `last_activity_at < now-IdleTTL` **or**
  `ExpiresAt <= now` (document field).
- On expire: delete KV rows (existing), `clearSessionSuggestions`, broadcast
  `ended` (`idle_ttl`).

### Kick (small hardening)

- Host cannot kick themselves or a member with `role=host`.

## Non-goals (later passes)

- Suggestion durability in SQLite
- Mode B cover/stream rate limits
- SSE `Last-Event-ID` resume
- Splitting `service.go` / typed error overhaul
- Encrypting `host_creds` at rest

## Acceptance

- [x] Projection no-op / conflict surfaces as error; heartbeat fails closed
- [x] Join without joinCode rejected; wrong code rejected
- [x] CORS rejects non-allowlisted Origin (no ACAO echo)
- [x] Session with future activity but past `ExpiresAt` is GC’d
- [x] GC clears suggestions for expired session IDs
- [x] Kick host/self forbidden
- [x] `make session-test` (or equivalent) green
