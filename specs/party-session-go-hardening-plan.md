# Plan: Party session Go hardening (pass 1)

Status: Active  
Date: 2026-12-01  
Spec: [`party-session-go-hardening-spec.md`](party-session-go-hardening-spec.md)

## Steps

1. ADR-0177 — document projection fail-closed, joinCode gate, CORS allowlist, ExpiresAt GC.
2. `kv.PatchProjection` — RowsAffected check; conflict/not-found.
3. `Heartbeat` — return errors; short conflict retry.
4. `Join` — require matching joinCode; `ErrInvalidJoinCode`.
5. Config `CORSOrigins` + `httpserver`/`main` CORS middleware; `.env.example`.
6. `ExpireIdle(idleCutoff, now)` honors `ExpiresAt`; `RunGC` clears suggestions.
7. `Kick` reject host/self targets.
8. Tests for all of the above; `make session-test`.

## Plan challenge

| Failure | Mitigation |
|---------|------------|
| Heartbeat fail-closed flaps Mode B on transient SQLite busy | busy_timeout already 5s; retry projection ≤3 on conflict only |
| CORS allowlist breaks remote SPA on different host | Always include `PUBLIC_BASE_URL` origin; document `CORS_ORIGINS` for extras |
| `ExpiresAt` JSON compare / timezone skew | Parse `doc` in Go via `GetSession` fields, not string compare |
| Join code required breaks tests/clients omitting it | Update tests; OpenAPI already requires joinCode |
| Kick guard blocks removing a second host row if mis-seeded | Only skip `role=host`; guests still kickable |

## Files

- `internal/kv/store.go`, `store_test.go`
- `internal/party/service.go`, `suggestions.go` (clear on GC), `service_test.go`
- `internal/config/config.go`
- `internal/httpserver/cors.go` (+ test) or middleware in server
- `cmd/gateway/main.go`
- `.env.example`, ADR-0177, specs
