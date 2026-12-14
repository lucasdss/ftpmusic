# Spec: Web Jam SPA ↔ Navidrome remediation

Status: Active implementation  
Date: 2026-11-29  
Related: [`web-jam-control-page-spec.md`](web-jam-control-page-spec.md), ADR-0169,
[`docs/web-jam-control-page-wireframe.md`](../docs/web-jam-control-page-wireframe.md),
[`docs/WEB_JAM_NAVIDROME_INTEGRATION.md`](../docs/WEB_JAM_NAVIDROME_INTEGRATION.md)

## Problem

Deep review found the sidecar + SPA control plane mostly wired, but:

1. Android playback-node is missing → SPA transport CAS does not drive audio.
2. Host `Heartbeat` updates KV without SSE fanout → SPA progress/`lastSeen` stale.
3. No guest cover-art proxy → letter fallback only.
4. Desktop Search unreachable (≥768px hides bottom nav; Search only mounts on `tab===search`).
5. Kick leaves member token rows → kicked guests keep API access.
6. `seek` has no guest ACL (unlike play/pause).

## Contract additions

### Guest cover proxy

```text
GET /rest/ext/party/sessions/{id}/library/cover/{coverId}?size=300
Auth: memberToken
→ sidecar getCoverArt with host creds; stream image bytes (size-capped)
```

SPA uses this URL for `<img>` (cookie credentials). Letter fallback on error.

### SSE `projection` (playback-node position)

After successful host heartbeat (throttled ~1–2 Hz at source or hub):

```text
event: projection
data: {
  positionMs, state, trackId, entryId,
  lastSeen,   // playbackNode.lastSeen ISO
  revision?   // optional; SPA must NOT treat as CAS expectedRevision bump for intents
}
```

SPA applies projection onto local session transport + `playbackNode.lastSeen` without
requiring a new `expectedRevision` for the next queue/transport intent (revision for
CAS remains the last delta/welcome revision).

Keep existing SSE `heartbeat` (keepalive `{ts}`) distinct from `projection`.

### Seek ACL

`POST …/transport { op: seek }` requires host **or** `permissions.guestsCanControlPlayback`
(same as play/pause).

### Kick revoke

`POST …/kick` removes the member from the session document **and** deletes that
member’s token row(s) from KV so subsequent API calls return 401/403.

### Mobile / responsive IA

| Viewport | Layout |
|----------|--------|
| &lt;768px | Tabs Now / Queue / Search; bottom nav; sticky transport when joined |
| ≥768px | Two-pane: Now+Queue \| Search always visible; hide bottom nav |

Use reactive media-query subscription (not one-shot `matchMedia` during render).

### Android playback-node (minimal)

| Step | Behavior |
|------|----------|
| Health | `GET /rest/ext/party/health` gates Start Party (`protocolVersion` + `capabilities`; see [session-capabilities-spec.md](session-capabilities-spec.md)) |
| Create | `POST …/sessions` with host Subsonic auth + Dual `seedTrackIds` (ordered merge) |
| Register | `POST …/playback-node` with `deviceId` |
| Listen | SSE `…/events?role=playbackNode` → apply queue/transport to Dual/Cast |
| Heartbeat | Periodic position/state → `POST …/playback-node/heartbeat` |
| Fence | While party active, native Dual queue mutations blocked or forwarded |
| End | Host `DELETE …/sessions/{id}` → `clearPartyPlayback` + fence off |

### Host UI + seed-on-start

- Now Playing (primary) + queue sheet: Start Party when health OK → **confirm** →
  Starting (no QR) → create/seed/seat/node → **Invite sheet with QR** only when Ready.
- `createSession` includes Dual `seedTrackIds` + `seedStartIndex` / `seedPositionMs` /
  `seedPlaying` so transport matches the phone playhead (mid-queue safe).
- Welcome apply skips Dual rebuild when ordered track IDs already match (no yank).
- Absolute SPA URL (`DynamicBaseUrl` + `/party/{joinCode}`). Empty Dual → empty
  session OK. Live progress / phone audio require the playback node.

### SPA → Android action matrix

| SPA / session op | Android effect |
|------------------|----------------|
| `queue_add` / reorder / remove (non-empty) | `applyPartyQueue` Dual CONTEXT rewrite; Cast `ClearAndPlay(startIndex, positionMs)` |
| Queue becomes empty | `clearPartyPlayback` (full Dual + Exo/Cast wipe; not trim-`clearQueue`) |
| play / pause | `applyPartyTransport` play/pause; index JumpTo respects `playWhenReady` |
| skip / next (transport entry change) | JumpTo / `playFromIndex` without Dual rebuild; seek when `\|Δ\|>2s` including target `0` |
| `playEntry` | Seat transport on entry; playing; optional position |
| seek | Same transport path; `positionMs >= 0` with 2s threshold |
| Host End / SSE `ended` | `clearPartyPlayback` then node `stop` / fence off |

### Host app = CAS peer (Spotify-style)

While party active, host phone controls mutate the session via the same REST CAS
as the SPA (`PartyHostCommander`); Dual/Exo update only through SSE apply:

| Host app action | CAS |
|-----------------|-----|
| Play / pause / skip / prev / seek | `transport` ops |
| Tap queue row | `transport playEntry` |
| Play Next | `queue add` band PRIORITY |
| Add to Queue | `queue add` band CONTEXT |
| Remove / reorder / clear upcoming | `queue remove` / `move` |
| Play album / replace context | Blocked + toast (use SPA search or End Party) |

## Performance contracts (2026-11-29)

### SPA

- SSE `projection` updates `positionMs`/`lastSeen` with **one** store notify; no
  redundant `connected` notify when already connected.
- App root re-renders on **structural** changes only (`revision`, queue identity,
  transport entry/state, `connected`, `nodeOnline`). Pure position ticks update
  a dedicated `ProgressBar` subscriber.
- Cover requests use display-sized `size≈280`; CoverArt resets failure on
  `coverId` change.

### Android playback-node

- `queueChanged` = ordered `(entryId, trackId)` only — **not** transport entryId.
  Skip/pause use `applyPartyTransport` (JumpTo/seek), never full `playAlbum`.
- Queue identity rewrite uses `applyPartyQueue` with stable stream URLs
  (`buildStreamUrlStable`), no Room persist / session-autoplay prefs write.
  Cast ClearAndPlay only on true queue rewrite; skips use JumpTo.
- Heartbeat interval **15s** + edge send on transport changes.
- Fence also blocks Continuous Play `appendToContext` / shuffle / playStream.

## Non-goals (this pass)

- Host permissions / kick UI in SPA
- Drag-and-drop reorder
- Seek scrubber UI (progress remains display-only)
- Guest local audio / BLE / mesh (Mode A); Mode B Listen Along is ADR-0174
- SPA queue virtualization (defer until queues ≫50)

## Acceptance

- [x] Sidecar cover proxy + projection SSE + kick revoke + seek ACL (Go tests)
- [x] SPA responsive IA + covers + projection apply (Vitest)
- [x] Android playback-node client + Dual fence + health probe (unit tests)
- [x] Perf: incremental party apply + SPA structural subscribe (unit tests)
- [x] Host Start/End Party UI + Dual `seedTrackIds` + apply-path clear/seek-0/Cast seat
- [x] `assembleDebug` + gateway/SPA/party tests green
- [ ] Live ND multi-browser + phone E2E (ops smoke against deployed gateway)
