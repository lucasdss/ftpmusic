# ADR 0174: Party listening modes (Host Speaker + Listen Along)

Date: 2026-12-01  
Status: Accepted  
Related: ADR-0169, ADR-0010,
[`specs/party-listen-along-spec.md`](../../specs/party-listen-along-spec.md),
[`docs/NAVIDROME_SESSION_SIDECAR.md`](../NAVIDROME_SESSION_SIDECAR.md)

## Context

ADR-0169 locked Web Jam as host-only audio: browser guests control the queue
and transport; the Android playback node is the sole sound source. Product
now wants a second party model where link guests (no app) can **hear** the
same music on their devices, without abandoning Mode A or opening the full
library to anonymous streaming.

## Decision

1. **Two immutable session modes** set at create:
   - `host_speaker` (default, Mode A) — ADR-0169 audio posture unchanged.
   - `listen_along` (Mode B) — SPA may stream queue tracks via sidecar proxy
     and soft-sync to host projections.
2. **Stream endpoint (Mode B only):**
   `GET /rest/ext/party/sessions/{id}/library/stream/{trackId}` with
   `memberToken`. Sidecar proxies Navidrome `/rest/stream` with host-delegated
   credentials. **ACL:** track must be in the live session queue. Mode A → 403.
3. **Sync:** Host remains clock authority via existing heartbeat projections
   (1s playing / 15s paused). Guests use 750ms deadband seeks; no denser
   host heartbeats.
4. **Autoplay:** Explicit Start listening gesture required in the SPA.
5. **Guests never Cast senders** (ADR-0010 / ADR-0169) still holds.
6. **Mode B SPA is listen/suggest-only.** Guests cannot mutate queue or
   transport; search may only **Suggest**. The Android host App is the sole
   writer for guest-originated queue intent via suggestion resolve
   (`play_now` / `play_next` / `add` / `decline`). Only `RoleHost` may
   `ApplyQueue` / `ApplyTransport` when `listeningMode=listen_along`.

## Consequences

- Mode B widens exposure from metadata browse to **queue-scoped audio** for
  anyone with a live join link — keep PIN, TTL, rate limits, and kick/revoke.
- SPA gains an HTMLAudio player path only when `listeningMode=listen_along`.
- Ops/docs must distinguish Shared speaker vs Listen along in host UX copy.
- Mid-session mode switching and full-library guest stream remain out of scope.
- Suggestion spam is bounded by per-member rate limits and one pending
  suggestion per member.

## Amendments to ADR-0169

ADR-0169 §Decision item 5 (“no guest local audio in v1”) applies to
**Mode A (`host_speaker`) only**. Mode B is defined by this ADR.
