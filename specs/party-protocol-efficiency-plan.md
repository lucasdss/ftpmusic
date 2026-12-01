# Plan: Party protocol efficiency (pass 1)

Status: Active  
Date: 2026-12-01  
Spec: [`party-protocol-efficiency-spec.md`](party-protocol-efficiency-spec.md)

## Steps

1. ADR-0178 — reject gRPC; compact delta + gzip.
2. Hub/service: omit `session` from SSE deltas; welcome `protocolVersion: 2`.
3. Gzip middleware for JSON REST only.
4. SPA: `applyChanges` + delta handler with gap resync; default skipSnapshot.
5. Android: `PartyJson` delta apply + PlaybackNode gap resync.
6. OpenAPI + tests; ship.

## Plan challenge

| Failure | Mitigation |
|---------|------------|
| Incomplete `changes` → desync | Gap detection → GET snapshot; keep HTTP full docs |
| Old client vs new gateway | Same-release monorepo cutover (SPA + Android + gateway) |
| Gzip breaks SSE flush | Content-Type gate: only `application/json` |
| Android models lack members | Apply queue/transport/revision; ignore member-only if unused |

## Files

- `internal/sse/hub.go`, `internal/httpserver/{server,gzip}.go`, `internal/party/service.go`
- `web/party/src/{sessionStore,applyChanges,applyChanges.test}.ts`
- `compose/.../party/{PartyJson,PartyPlaybackNode}.kt` + tests
- `api/openapi.yaml`, ADR-0178, specs
