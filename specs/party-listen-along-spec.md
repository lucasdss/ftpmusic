# Spec: Party Mode B — Listen Along (browser guests)

Status: Active  
Date: 2026-12-01  
Related: ADR-0174, ADR-0169,
[`party-listen-along-plan.md`](party-listen-along-plan.md),
[`web-jam-control-page-spec.md`](web-jam-control-page-spec.md),
[`docs/NAVIDROME_SESSION_SIDECAR.md`](../docs/NAVIDROME_SESSION_SIDECAR.md)

## Problem

Web Jam Mode A (Host Speaker) lets browser guests control the queue and
transport while only the host device plays audio. Users also need a second
party model where **guests without the app hear the same music** on their
own devices, soft-synced to the host clock, without draining batteries via
aggressive sync loops.

## Contract (locked)

### Product rules

1. **Two modes.**  
   - `host_speaker` (Mode A, default): host phone/Cast/BT plays; SPA is
     control + browse only.  
   - `listen_along` (Mode B): same SoT + browser guests stream queue audio
     locally, soft-synced to host projections.
2. **Mode at create only.** `listeningMode` is set on
   `POST /rest/ext/party/sessions` and is **immutable** for the session.
3. **Host remains authority.** Android playback node applies Dual/Exo/Cast
   and publishes heartbeats. Guests never Cast senders.
4. **Browser-first guests.** Mode B audio is HTMLAudio in the party SPA;
   native Android guest listen-along is out of scope this pass.
5. **Battery-aware sync.** Host heartbeat stays **1s playing / 15s paused**.
   Guests correct only when `|local − projected| > 750ms` (same entry), or on
   entry/track change. No denser host heartbeats; no 60fps sync loop.
6. **Stream ACL (Mode B only).**  
   `GET …/library/stream/{trackId}` with `memberToken` proxies ND stream
   using host-delegated creds. Allowed iff `listeningMode=listen_along` and
   `trackId` is in the live `session.queue`. Mode A returns 403.
7. **Autoplay.** SPA requires an explicit **Start listening** gesture before
   `audio.play()`.
8. **Guest volume** is local-only; host `transport.volume` remains host-device
   gain.
9. **Mode B SPA control fence.** Browser surface is listen/suggest-only:
   local mute/unmute + volume; queue read-only; no transport controls.
   Search may **Suggest** a track; only RoleHost (Android App) mutates
   queue/transport.
10. **Suggestions.** `POST …/suggestions` (Mode B members) → SSE `suggestion`.
    Host App resolves with `play_now` | `play_next` | `add` | `decline`.
    SPA gets SSE `suggestion_resolved` (Accepted/Declined toast).
11. **Queue-updated toast (Mode A + B).** When queue identity changes after
    join, SPA shows “Queue updated”.

### Session create

```text
Host: Start Party → choose Shared speaker | Listen along
  → POST /sessions { listeningMode, seedTrackIds, … }
  → register playback-node + SSE (unchanged)
  → share /party/{joinCode}
```

### Stream

```text
GET /rest/ext/party/sessions/{id}/library/stream/{trackId}
  Authorization: Bearer {memberToken}  (or query/header as existing party auth)
Accept-Ranges / Range supported
→ sidecar validates mode + queue membership → ND /rest/stream (host creds)
```

### Sync algorithm (SPA)

1. Unlock via Start listening.
2. On `entryId`/`trackId` change: set `src` to stream URL (or swap prefetched
   next); after `canplay`, seat `currentTime` to projected position.
3. Mirror play/pause from transport/projection; if host node offline after
   short grace → pause guest audio.
4. On projection/transport + ~1s timer: if same entry and drift > 750ms → seek.
5. Prefetch at most the next queue entry while playing.
6. When `document.hidden`, skip deadband seeks except entry/state changes;
   keep playback if the browser allows.

### Suggestions

```text
SPA: POST /rest/ext/party/sessions/{id}/suggestions { trackId }
  → Mode B only; validate getSong; pending suggestion; SSE suggestion

Host App: POST …/suggestions/{suggestionId}/resolve
  { action: play_now|play_next|add|decline, expectedRevision }
  → host only; accept mutates queue (+ playEntry for play_now)
  → SSE suggestion_resolved + delta
```

### Non-goals

- Native Android guest Listen Along client
- Sample-accurate / multi-room DSP
- Mid-session mode switching
- Full-library anonymous streaming
- Replacing Mode A

## Acceptance

- [x] Create without `listeningMode` → `host_speaker`
- [x] Mode A: stream endpoint 403; SPA does not open Audio for sync play
- [x] Mode B: queued track streams 200/206 with Range; non-queued id 403
- [x] Kick/TTL/end revoke stream access (memberToken / session delete)
- [x] SPA Start listening unlock; deadband seek; entry change reseat
- [x] Host heartbeat intervals unchanged
- [x] Android Start Party offers both modes and sends `listeningMode`
- [x] Mode B: guest queue/transport 403; SPA suggest-only UI
- [x] Host resolve Play now / Play next / Add / Decline
- [x] SPA Accepted/Declined + Queue updated toasts
