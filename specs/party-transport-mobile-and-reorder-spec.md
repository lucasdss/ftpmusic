# Spec: Party transport live controls, mobile volume, zero-hiccup reorder

Status: Active  
Date: 2026-11-30  
Related: [`party-spa-queue-ux-and-skip-spec.md`](party-spa-queue-ux-and-skip-spec.md),
diagnostics 2026-11-30T22:14 (v2.2.0/38 Pixel 8 Pro)

## Problem

1. Host NP play/pause/next/prev feel dead in Party — CAS-only with no local apply;
   heartbeat overwrites `Transport.State`/`EntryID`; MediaSession/notif bypass CAS.
2. SPA shows volume twice on mobile (Now + sticky); host app volume not mirrored.
3. SPA mobile horizontal overflow (`90vw`, `min-width: 320px`, labeled queue actions).
4. Queue reorder still uses `setMediaItems` — audible hiccup (never acceptable).

## Contracts (supersede conflicting prior C1.3 / C3 dual-volume)

### C5 — SPA volume placement

- Volume control lives in SPA **Now pane** only (mobile + desktop).
- Sticky transport = play/skip only (no second volume).
- Slider binds to `transport.volume`; optimistic while dragging; reconcile from delta.

### C6 — All host transport entry points CAS

NP, notification, MediaSession commands, BT media keys → `PartyHostCommander`
while fence active (no bare `player.pause` / `seekToNext`).

### C6b — Host-immediate apply

After successful host transport CAS, apply pause/play/skip/previous locally under
`runAsNode` on the playback device. Do not wait solely on SSE echo for audible
feedback. SSE apply remains idempotent.

**Known residual:** host apply is not yet on the same `applyMutex` as SSE
`applySession`. Consistency relies on shared CAS SoT + idempotent transport.
Optional next: [`party-host-apply-sse-mutex-followup.md`](party-host-apply-sse-mutex-followup.md).

### C6c — Per-action `clientTag` (SPA parity)

Host Android transport/queue CAS must send a **fresh UUID `clientTag` per user
action** (reuse only across 409 retries of that same action). A fixed session-wide
tag (e.g. `android-host`) is treated as idempotent success by the sidecar KV
store: HTTP Ok, no revision bump, no SSE delta — host NP controls appear live
(`cas ok`) while audio never changes. SPA already uses `crypto.randomUUID()` per
op; Android must match.

### C7 — Zero-hiccup reorder

Single-item move: Dual + `moveMediaItem` / Cast `Move`. Never `setMediaItems` /
ClearAndPlay for a pure reorder. Tests fail if reorder invokes `setMediaItems`.

Diff on party **entryId** sequences (UUIDs unique by construction), not Dual
`mediaId`/trackId lists (duplicates kill `singleMove`). Apply must be
**preserve-in-place**: Dual/`moveMediaItem`/Cast Move on existing MediaItems —
do not `setContextWithSource` rebuild before Move (restamps int `queueEntryId`,
breaks Cast). `shouldSkipQueueRebuild` must not skip when entry order changed
even if trackId lists match. Full fallback logs `reason=`.

### C8 — Heartbeat projection

Heartbeat may update `playbackNode.lastSeen` and same-entry `positionMs` only.
Must **not** overwrite `Transport.State`, `EntryID`, or `TrackID` from live player.

### C9 — Host volume mirror

While party active, host `SET_VOLUME` applies locally and CAS `setVolume` so SPA
Now slider tracks app gain.

### C10 — Diagnostics

Log every host control (`control op=… via=np|notif|session`) and every CAS
outcome (`cas op=… result=ok|conflict|err|no-creds`).

## Acceptance

- [ ] NP pause/play/next/prev while party active change audio within ~300ms
- [ ] Heartbeat does not revert pause/skip in KV
- [ ] SPA Now has one volume; sticky has none; app volume updates SPA
- [ ] No horizontal page scroll on narrow phones
- [x] Reorder: no `setMediaItems`; no audible REMOVE yank (unit: unique +
  duplicate trackId entryId move; preserve Dual int ids; dual_desync Full)
- [x] Unit coverage for party queue Move/Incremental/Full reason + live CAS
  reorder smoke (`scripts/party_reorder_integration.py`)

## Deferred

- Serialize host CAS apply with SSE apply (mutex / latest-wins): see
  [`party-host-apply-sse-mutex-followup.md`](party-host-apply-sse-mutex-followup.md).
