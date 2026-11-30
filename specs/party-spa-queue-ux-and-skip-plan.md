# Plan: Party SPA queue UX, hiccup-free apply, NP skip, volume

Date: 2026-11-30  
Spec: [`party-spa-queue-ux-and-skip-spec.md`](party-spa-queue-ux-and-skip-spec.md)

## Approach

### A. Android — hiccup-free party apply

1. Add pure `PartyQueueDiff` helper:
   - `samePrefixInsert(oldIds, newIds) → insertIndex?`
   - used by `PartyPlaybackNode` / `PlaybackManager`.
2. Extend `PlaybackManager.applyPartyQueue` (or sibling `applyPartyQueueIncremental`):
   - If single insert + same transport track: Dual insert + `player.addMediaItem`
     (Cast: `CastQueueAction.Add`); seat **not** via `setMediaItems`.
   - Else full replace but `positionMs = livePos` when current mediaId matches
     `tracks[startIndex].id`.
3. `PartyPlaybackNode.applySession`: set `needTransport` to `transportChanged`
   after queue rebuild when entry unchanged (drop `|| queueChanged` for
   same-entry path); still apply transport when index/playing diverge.

### B. Android — skip reliability

1. `PartyHostCommander.casOnce`: `repeat(5)`; DiagnosticLog on Ok/Conflict/Err.
2. Media button / `MediaSessionCallback`: if `partyHostCommander.isPartyActive()`,
   forward SKIP_NEXT/PREV to commander and consume event.

### C. Sidecar — volume

1. `Transport.Volume *float32` JSON `volume,omitempty`.
2. `TransportOp` + `setVolume` in `ApplyTransport` with ACL = play/pause.
3. OpenAPI + Android `PartyApiClient` / models + node apply →
   `PlayerHolder.player.volume` / Cast volume (reuse MediaService SET_VOLUME
   logic via small `PlaybackManager.setPartyVolume` or commander local apply
   from node — **node applies directly** on Main, no CAS echo loop).

### D. SPA — UX + volume

1. `SongRow` / `QueueRow`: labeled buttons + `title` tooltips; Search legend.
2. Volume slider wired to `transportOp({ op: 'setVolume', volume })`.
3. CSS for compact labeled action chips without card clutter.
4. Vitest: labels present; volume op payload.

### E. Tests (Android)

- `PartyQueueDiffTest` / extend `PartyApplyPolicyTest` + `PartyPlaybackApplyTest`:
  incremental append does not call playAll; live seating; transport not
  re-sought on same-entry queue add.
- `PartyHostCommanderTest`: 5 retries.
- Go `service_test.go`: setVolume ACL + persistence on transport.

## Plan challenge (mandatory)

| # | Failure mode | Mitigation |
|---|--------------|------------|
| 1 | **Stale dual IDs after failed incremental** — insert index wrong → Dual≠Exo drift, next skip jumps wrong track. | Diff against Dual mediaIds **and** verify post-insert ordered IDs == session; on mismatch fall back to full replace with live pos. |
| 2 | **Volume CAS fights skip CAS** — slider spam burns transport revisions; NP skip fails again. | Debounce SPA volume ≥150ms; commander 5 retries; volume op only mutates `volume` field (no position zeroing). |
| 3 | **Cast ClearAndPlay still hiccups** on single insert if Add unsupported. | Prefer Cast Add; if Add path missing, ClearAndPlay with **live** position + same index (removes rewind; brief gap may remain — document). |
| 4 | **MediaSessionCallback consume** breaks Bluetooth AVRCP if commander returns before audio moves. | Keep consume only when party active; audio still follows SSE (same as NP buttons today). Log when CAS fails so BT “dead skip” is diagnosable. |

## Implementation order

1. Diff helper + applyPartyQueue seating/incremental + node needTransport fix + tests  
2. CAS retries + media-button party route + diagnostic logs  
3. Go volume + OpenAPI + Android apply  
4. SPA labels/tips + volume UI + vitest  
5. `./gradlew :app:assembleDebug` + targeted unit tests + party web tests  
6. Commit + push per repo rules  
