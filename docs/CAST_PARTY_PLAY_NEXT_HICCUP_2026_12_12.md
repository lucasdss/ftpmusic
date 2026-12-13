# Cast + Party Play Next hiccup (2026-12-12)

Dated findings for independent log/code double-check. Product report: SPA (or host)
Play Next while phone was Cast + Party — current track hiccuped; track appeared not
added to Play Next.

## Session

| Field | Value |
| --- | --- |
| App | ftpmusic 2.6.0 (46), Pixel 8 Pro, sdk 37 |
| Diagnostics | Share export `capturedAt=2026-12-12T23:16:12Z`, pid 25310 |
| Party session | `539c0785-09a5-4f7e-8824-f9b4599676bc` |
| Invite code | `6fc4b3e7ee` |
| Server stdout | `ftpmusic-session` Docker logs empty in window (expected sparse) |
| Server signal | Traefik access on moria |

## Claim mapping

User clarification: action was in the **SPA**; phone was casting; track did not show
as applied into the Play Next UI. Traefik shows queue CAS **200** for both insert
windows below — server accepted the add. Host apply path is what Cast/UI observe.

## Incidents (same bug class)

### A — 22:35:06–08 UTC

App diagnostics:

- `syncLocalToRemote action=Add`
- `applyPartyQueueIncremental insertAt=26 size=43 idx=25 casting=true`
- `W remote queue larger than local — reload`
- `loadFullQueue count=43 startIdx=25 pos=…`
- `positionDiscontinuity reason=4 oldIdx=25 → newIdx=0` then transition `reason=3` back to idx=25
- Download warm of inserted `11NcZE…`

Traefik: `POST .../sessions/539c0785…/queue` **200** at 22:35:06.

### B — 22:46:51–53 UTC (host album browse; same Cast path)

- `cas enqueue op=add` → `cas ok rev=11`
- Same Add → remote larger → `loadFullQueue count=44 startIdx=28` → disc. reason=4

Traefik: queue **200** at 22:46:51.

`insertAt = currentIdx + 1` in both cases matches PRIORITY Play Next FIFO after current.

## Code mechanism (pre-fix)

1. SPA/host Play Next → `queueAdd(band=PRIORITY)` → CAS Ok.
2. `PartyPlaybackNode.applyQueue` → `PlaybackManager.applyPartyQueue` incremental.
3. Dual updated; while casting only `CastQueueAction.Add` was emitted — **Exo not grown**.
4. Native non-party `playNext` already called `syncDualQueueToPlayer()` before Cast Add; party path did not.
5. `MediaService` RMC `onQueueStatusUpdated` compared `remoteIds.size > exo.mediaItemCount` and called `loadFullQueueToReceiver` → full Cast timeline replace → audible hiccup.
6. `clearPriority()` + `setContextWithSource` flattened Dual to CONTEXT → Up Next PRIORITY / Play Next section empty even when the track sat after the playhead.

Size table after Play Next (pre-fix): Dual N+1, Exo N, Cast N+1 → false-positive reload.

## Secondary: AUTO index 22:49:24

Same tick: discontinuity `newIdx=29`, transition/autoAdvance `idx=26` /
`playEntry=24946fc1` (earlier finish of duplicate `11NcZE`), persist `idx=29`,
`seek skipSync` (host refused session rewind). Cause: mediaId-first Dual map under
Cast with duplicates. Separate from hiccup root; worsens “queue feels broken”.

## Fixes shipped (this change set)

| Area | Change |
| --- | --- |
| Party+Cast Add | `syncDualQueueToPlayer()` before `CastQueueAction.Add` |
| Remote>local guard | `castRemoteSizeAction(remote, exo, dual)` — reload only if remote > Dual; else SyncExoOnly |
| PRIORITY UI | `bands` restored only when `bandsPreserveFlatOrder` (Play Next FIFO). Leading or split PRIORITY stays flat CONTEXT so Dual order is not reshuffled |
| Entry ids | Incremental apply rebinds existing rows to pre-insert `queueEntryId`; Cast insert-before uses that neighbor id |
| AUTO Cast | `partyAutoAdvanceIndexCasting` prefers receiver Dual map / entryId |

## Double-check checklist (specialized agent)

- [ ] Confirm Traefik queue 200 lines for 22:35 and 22:46 against paste timestamps.
- [ ] Confirm SPA guest can `queueOp add` PRIORITY in Shared Speaker (guest reorder gates).
- [ ] Confirm `applyPartyQueue` casting path always syncs Exo before Add after this patch.
- [ ] Confirm `castRemoteSizeAction(43,42,43) == SyncExoOnly` and `(44,42,43) == ReloadReceiver`.
- [ ] Confirm Up Next `isPriorityFlags` non-empty after party PRIORITY apply with `bands`.
- [ ] Confirm AUTO with duplicate mediaId uses entryId/receiver map, not first mediaId.
- [ ] Note: pre-fix diag string was `remote queue larger than local`; post-fix is
  `remote queue larger than Dual` / `remote>exo Dual ok — sync Exo only`.

## Key files

- `compose/.../playback/PlaybackManager.kt` — `applyPartyQueue`, `applyPartyDualFromSession`
- `compose/.../playback/CastQueueSyncHelper.kt` — `castRemoteSizeAction`
- `compose/.../playback/MediaService.kt` — RMC callback, AUTO index
- `compose/.../party/PartyPlaybackNode.kt` — passes `bands`
- Tests: `CastQueueSyncHelperTest`, `PartyPlaybackApplyTest`, `PlaybackErrorRecoveryTest`,
  `MediaServiceCastQueueTest`
