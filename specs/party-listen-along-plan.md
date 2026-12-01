# Plan: Party Mode B — Listen Along

Date: 2026-12-01  
Spec: [`party-listen-along-spec.md`](party-listen-along-spec.md)  
ADR: [`docs/adr/0174-party-listen-along-mode.md`](../docs/adr/0174-party-listen-along-mode.md)

## Approach

### A. Sidecar — mode + stream

1. `ListeningMode` on `SessionDocument` + `CreateSessionRequest`
   (`host_speaker` default, `listen_along`).
2. Persist; never mutate after create.
3. `GET …/library/stream/{trackId}`: member auth → mode check → queue
   membership → host-creds ND stream with Range / no full buffer.
4. OpenAPI + Go tests.

### B. Android — mode picker

1. Confirm Start Party: Shared speaker vs Listen along.
2. Pass `listeningMode` through `PartyApiClient` / `PartySessionController`.
3. Invite copy differs by mode. Heartbeat cadence unchanged.

### C. SPA — player

1. `listenAlongPlayer.ts`: HTMLAudioElement, unlock, deadband, prefetch next.
2. Wire to sessionStore projections/transport; Now-tab CTA + local volume.
3. Mode A path untouched.

## Plan challenge (mandatory)

| # | Failure mode | Mitigation |
|---|--------------|------------|
| 1 | Browser autoplay blocks play | Start listening CTA; no play spam until unlock |
| 2 | Skip/seek buffer lag | Hard reseat on entryId; seat after canplay; one-shot latency then deadband |
| 3 | Thrash-seeking drains battery | 750ms deadband; event + 1s timer; host heartbeat unchanged |
| 4 | Link streams whole library | Mode B + queue-only ACL + PIN/TTL/rate limits |
| 5 | Host offline freewheels | Pause after grace when nodeOffline |

## Follow-up: suggest-to-play + read-only SPA

- Mode B: host-only queue/transport; SPA Suggest → SSE → App resolve UI
- Queue-updated toast on SPA for Mode A + B

## Test plan

- Go: default mode; Mode A 403; Mode B ACL allow/deny; auth revoke
- Go: Mode B guest queue 403; suggest/resolve paths
- SPA Vitest: deadband helpers; mode gating; queue-change toast predicate
- Android unit: createSession JSON includes listeningMode; suggestion parse
- Manual: two browsers + host skip/pause/seek; Mode A no stream calls
