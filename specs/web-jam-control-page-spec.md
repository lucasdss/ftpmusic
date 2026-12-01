# Spec: Web Jam control page (temporary session SPA)

Status: Active (remediation 2026-11-29)  
Date: 2026-11-28  
Related: ADR-0169, [`docs/NAVIDROME_SESSION_SIDECAR.md`](../docs/NAVIDROME_SESSION_SIDECAR.md),
[`docs/SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY.md`](../docs/SPOTIFY_JAM_AND_FTPMUSIC_LOCAL_PARTY.md),
[`docs/web-jam-control-page-wireframe.md`](../docs/web-jam-control-page-wireframe.md),
[`web-jam-spa-mobile-remediation-spec.md`](web-jam-spa-mobile-remediation-spec.md)

## Problem

Users need a **temporary shareable link** that opens a **mobile-first webpage**
where **everyone** (host and guests) can:

1. Browse a **session-scoped** view of the host library (search / albums / tracks).
2. See the live queue and mutate it (add, play next, reorder/remove when permitted).
3. Control transport (play / pause / next / prev).

The FTP Music Android app is the **playback node**: it **listens** for intents
and applies them to Dual / ExoPlayer / Cast. Guests do not play local audio in v1.

Stock Navidrome cannot do this alone: anonymous shares are id-scoped;
`updatePlaylist` is owner-only; there is no live transport SoT; inbound plugin
HTTP (#5045) is still draft and plugins do not host guest SPAs.

## Contract (locked)

### Product rules

1. **Web-for-all-users.** During an active party, control UI is the SPA at
   `https://{gateway}/party/{joinCode}`. Native FTP Music queue edits are either
   disabled or forwarded through the sidecar only (no Dual split-brain).
2. **Host-only audio (Mode A / `host_speaker`, default).** Phone / Cast / BT on
   the host device plays sound. Guest browsers are control + browse only.
   Mode B Listen Along (`listen_along`) adds browser audio per ADR-0174 /
   [`party-listen-along-spec.md`](party-listen-along-spec.md).
3. **Temporary session.** Idle TTL (default 4h) ends the party; join tokens and
   the public link die; optional PIN at join.
4. **Sidecar-hosted SPA + SoT.** `ftpmusic-session` serves static SPA assets and
   owns session CAS. Not a pure Navidrome WASM plugin for v1.
5. **SSE + REST.** Mutations via REST with `expectedRevision`. Live push via
   Server-Sent Events to browsers and the Android playback node. WebSocket is
   Phase-2 optional (push-only if kept).
6. **Host-mediated library proxy.** Guests have **no** ND account. Search/browse
   /cover go through `/rest/ext/party/sessions/{id}/library/*`; sidecar calls ND with
   host-delegated credentials and returns redacted results (or proxied image bytes
   for `library/cover/{coverId}`).
7. **Guests never Cast senders.** Playback node alone drives Cast (ADR-0010
   product fence).
8. **Collab / Blend remain OOS.** This reopens **Web Jam / Local Party** only.

### Session lifecycle

```text
Host app: Start Party
  → POST /rest/ext/party/sessions  (seed queue from Dual optional)
  → POST …/playback-node           (deviceId lease)
  → open SSE …/events?role=playbackNode
  → share https://{gateway}/party/{joinCode}

Any browser: GET /party/{joinCode}
  → join (memberToken cookie/header; optional PIN)
  → open SSE …/events?role=member
  → REST for transport / queue / library search

Idle TTL or host End Party
  → DELETE session; revoke tokens; close SSE; stop library proxy
```

### Commands the SPA must support

| Action | REST (sketch) | Playback node effect |
|--------|---------------|----------------------|
| Play / pause | `POST …/transport { op: play\|pause }` | MediaSession / PlayerHolder |
| Next / prev | `POST …/transport { op: skip\|previous }` | `SKIP_NEXT` / `SKIP_PREV` |
| Add to queue | `POST …/queue { op: add, trackId, band? }` | `DualQueueManager.addToQueue` |
| Play next | `POST …/queue { op: add, trackId, band: PRIORITY }` | `DualQueueManager.playNext` |
| Move / remove | `POST …/queue { op: move\|remove, entryId }` | Dual move/remove |
| Search library | `GET …/library/search?q=` | None (proxy only) |
| Cover art | `GET …/library/cover/{coverId}` | None (proxy image) |

All mutating bodies include `expectedRevision` and optional `clientTag`
(idempotent). Conflict → `409` + full snapshot.

Seek uses the same guest ACL as play/pause (`guestsCanControlPlayback`).

### SSE events

```text
GET /rest/ext/party/sessions/{id}/events
  ?memberToken=…
  &role=member|playbackNode
Accept: text/event-stream

event: welcome
data: { protocolVersion, revision, session, permissions, nodeOnline? }

event: delta
data: { revision, changes[], clientTag?, session? }

event: projection
data: { positionMs, state, trackId, entryId, lastSeen }
  // From playback-node heartbeat; does not replace CAS expectedRevision

event: heartbeat
data: { ts }   // SSE keepalive (not playback position)

event: ended
data: { reason }
```

Android: OkHttp EventSource (or equivalent) while party FGS / lease is active.
On transport/queue delta → apply Dual/PlaybackManager → POST position heartbeat
(which fans out `projection` to SPA members).

### Responsive IA

- **&lt;768px:** tabbed Now / Queue / Search; bottom nav; sticky transport when joined.
- **≥768px:** two-pane Now+Queue | Search always visible; no bottom nav.

### Auth & ACL

| Actor | Auth |
|-------|------|
| Host create / playback-node | ND Subsonic auth + host role |
| Guest join | `joinCode` (+ optional PIN) → `memberToken` |
| Library proxy | Sidecar uses host-delegated token; never expose host password to SPA |
| SPA requests | `memberToken` only (no ND `u`/`t`/`s` for guests) |

Link secrecy + TTL + optional PIN + rate limits are the guest ACL. Anyone with
the live link can browse the **proxied** host library for the session lifetime.

### Edge cases

- Playback node offline → SPA shows "Host offline"; queue mutations may still
  CAS; transport intents wait for node reconnect or party pauses.
- Process death on phone → re-register playback-node + resubscribe SSE; apply
  snapshot (not playlist) as recovery SoT.
- Rapid double-tap Add → `clientTag` dedupe; no double queue rows.
- Host mutates native UI during party → forbidden; toast / redirect to SPA.
- Gateway missing (`health` 404) → Web Jam unavailable (no phone-as-SPA default
  for shareable links; LAN mesh remains separate OOS path).
- Sharing ND `createShare` / public playlist → **not** control SoT (read-only
  bootstraps only).

## Non-goals

- Host permissions / kick UI in SPA (API exists; UI later)
- Drag-and-drop reorder; seek scrubber UI
- Guest local audio / remote sync listen (Mode A); see Mode B in
  [`party-listen-along-spec.md`](party-listen-along-spec.md)
- BLE invite, Blend, group recommendations
- Waiting on Navidrome #5045 to ship v1
- Serving the SPA from WASM plugin sandbox

## Acceptance

- [x] Spec + ADR-0169 accepted; Collab OOS explicitly reopened for Web Jam only
- [x] Sidecar serves SPA + REST + SSE; health probe green
- [x] Two browsers + one Android playback node: add / play-next / pause / skip (node client shipped; E2E against live ND ops-verified)
- [x] Library search + cover proxy for joinCode guest without ND login
- [x] Progress updates via SSE `projection` from node heartbeat
- [x] Mobile 375px + desktop ≥768px Search reachable (reactive breakpoints)
- [x] Kick revokes member tokens; seek respects playback ACL
- [ ] Cast skip while party uses Cast executor on host only (Cast path reuses existing executor; party-specific Cast E2E pending)
- [x] Unit coverage on new party client + sidecar CAS packages (party unit tests + Go/Vitest green)
