# Spec: Party SPA queue UX, hiccup-free apply, NP skip, volume

Status: Active  
Date: 2026-11-30  
Related: [`web-jam-spa-mobile-remediation-spec.md`](web-jam-spa-mobile-remediation-spec.md),
ADR-0169, diagnostics 2026-11-30T15:14–15:33 (v2.2.0/38 Pixel 8 Pro)

## Problem (from diagnostics + report)

1. **Playback hiccup on SPA queue add** — Guest Play Next / Append triggers
   `applyPartyQueue` → ExoPlayer `setMediaItems` → `DISCONTINUITY_REASON_REMOVE`
   (logged `reason=4`) and seats with **stale** `transport.positionMs` (CAS doc
   not refreshed from live playhead on queue-only mutate). Observed rewinds
   ~5s (`189636→184715`, `24268→15211`, `94789→90557`).
2. **SPA action clarity** — Search/queue controls are symbol-only (`+`, `▷|`,
   `↑↓×`); guests cannot tell Play Next vs Append vs reorder/remove.
3. **No SPA volume** — Host speaker volume is local-only; guests cannot duck
   the room without the phone.
4. **Now Playing skip fragile after first jump** — While party active, NP
   skip/prev are fire-and-forget CAS (`PartyHostCommander`, 1 retry). Concurrent
   SPA queue CAS burns retries silently; headset/`MediaSessionCallback` can
   advance Exo without session; no diagnostic ring for CAS fail.

## Goals

| ID | Goal |
|----|------|
| G1 | Queue add / play-next must not interrupt continuous playback of the current entry (no audible REMOVE yank / rewind). |
| G2 | SPA Search + Queue actions have visible labels + short tips so intent is unambiguous. |
| G3 | SPA exposes a volume control that drives host playback gain (local Exo / Cast path). |
| G4 | Host Now Playing skip/prev remain reliable under concurrent SPA queue edits. |

## Non-goals

- Changing Dual PRIORITY/CONTEXT semantics outside party flatten-to-CONTEXT.
- Guest-driven system `AudioManager` stream volume (use player/Cast gain).
- Full Jam redesign / new visual brand system.

## Contracts

### C1 — Party queue apply seating

When applying a session queue whose **transport `entryId` is unchanged**:

1. Seat Exo/Cast with **live** `Player.currentPosition` (fallback session
   `positionMs` only if player unavailable).
2. Prefer **incremental** timeline mutation when the new ordered track-id list
   is a single-item insert into the previous Dual list (append or mid-queue
   insert): `addMediaItem` / Dual insert — **not** `setMediaItems`.
3. Single-item **move/reorder** uses Dual + `moveMediaItem` / Cast Move — **not**
   `setMediaItems`. Full `setMediaItems` / ClearAndPlay only for multi-diff,
   remove of non-tail, empty→non-empty identity rewrite, or transport entry
   change that requires rebuild. See
   [`party-transport-mobile-and-reorder-spec.md`](party-transport-mobile-and-reorder-spec.md) C7.
4. After an incremental or same-entry full apply, **do not** re-seek via
   `applyPartyTransport` solely because `queueChanged` was true; only apply
   transport when `transportChanged` or index/playing truly diverge.

### C2 — SPA action labels

| Control | Visible label | Tip / title |
|---------|---------------|-------------|
| Search CONTEXT add | `Queue` | Appends to end of party queue; does not interrupt current song |
| Search PRIORITY add | `Play next` | Inserts after the current song |
| Queue move up/down | `Up` / `Down` | Reorder in party queue |
| Queue remove | `Remove` | Removes from party queue |

Keep ≥48px touch targets. Show a one-line legend under Search results header.

### C3 — Volume

- Transport CAS op: `setVolume` with `volume` ∈ `[0,1]`.
- Session `transport.volume` (optional float, default `1`) updated under CAS;
  broadcast on `delta` like other transport fields.
- ACL: same as play/pause (`host` **or** `guestsCanControlPlayback`).
- Android playback-node applies via existing `SET_VOLUME` / player+Cast path
  (party branch already leaves volume local — wire from SSE apply).
- SPA: slider on **Now pane only** (no sticky duplicate); shows percent;
  optimistic local UI, reconcile from delta. Host app volume CAS-mirrors so
  SPA tracks phone gain (C5/C9 in party-transport-mobile-and-reorder-spec).

### C4 — Host skip reliability

1. `PartyHostCommander` transport CAS: **up to 5 attempts** on 409 (was 2).
2. Log CAS outcomes to `DiagnosticLog` (`ftpmusic-party`) including op + rev.
3. `MediaSessionCallback` / media-button next/prev while party active must
   route through `PartyHostCommander` (no bare Exo seekToNext).
4. After successful skip CAS, SSE transport-only apply (no Dual rebuild).

## Edge cases

- Rapid double Play Next while track near end → incremental inserts; no REMOVE.
- Queue add while paused → keep paused; live position still preferred.
- Cast active → incremental Add action if available; else ClearAndPlay **with
  live position** when entry unchanged.
- Volume during Cast → Cast session volume path.
- EOQ skip → session clamps; UI stays on last track (existing).
- Party end → restore persisted queue; volume remains last local value.

## Acceptance

- [ ] SPA Play Next / Append during mid-track play: no `reason=4` rewind of
      current entry; position monotonic within ~500ms tolerance.
- [ ] Search/queue buttons show labels + tips; legend visible.
- [ ] Volume slider changes host audible gain; survives SPA refresh via session.
- [ ] Host NP next → prev → next under concurrent SPA adds succeeds (CAS
      retries); media buttons do not desync session.
- [ ] Unit tests: incremental apply policy; seating prefers live position;
      CAS retry count; SPA store volume; Go `setVolume` ACL.
