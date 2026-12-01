# Post-2.2.0 release review — behavior report

**Baseline:** `v2.2.0` (versionCode 38) → `main` ahead of tag  
**Method:** 7 change-cluster reviews + independent double-confirm pass  
**Ship target:** 2.3.0 / versionCode 39

## Confirmed findings (fix in this cut)

| ID | Sev | Defect | Fix | Regression test |
|----|-----|--------|-----|-----------------|
| C1 | ship-blocker | `applyHostCasSession` accepts stale rev N+1 after SSE N+2 → wrong seat | Drop `session.revision < lastSession.revision` | `PartyPlaybackNodeStaleCasTest` |
| F1 | ship-blocker | `play_now` finalizes Accepted when `playEntry` fails after queue add | Do not finalize/broadcast Accepted on transport err; leave pending for retry | `TestResolvePlayNowKeepsPendingOnTransportFail` |
| G1 | ship-blocker | `refreshFromServer` overwrites `isPublic` while pending outbound exists | Keep local `isPublic` when `pendingAfter > 0` | PlaylistDetailViewModel refresh + pending set_public |
| B1 | high | Album empty+error Retry unreachable (`showAddDesired` true) | Hard empty error shows Retry; Desired only when catalog empty without hard fail | AlbumDetail empty-error Retry path |
| B2 | high | Artist `_queuedTrackIds` never cleared → stuck queued badge | Clear queued when downloaded/cached; watch queue status | Artist download queued clears on cache |
| C4 | high | Party media buttons skip PLAY/PAUSE | Route PLAY/PAUSE/PLAY_PAUSE through commander | MediaSessionCallback party play/pause |
| F2 | high | Suggestion removed from inbox before resolve success | Remove only after ok; restore on failure | PartyHostCommander resolve restore |
| C5 | medium | Guest move without reorder ACL returns misleading error | Return `ErrForbidden` | Go guest move ACL test |
| E2 | high | Listen-along reload keys on `trackId` not `entryId` | Key change on `entryId` | listenAlongSync / player entry change |
| D1 | high | Queue highlight vs `currentTrack` queue[0] fallback mismatch | Align active row with `currentTrack` helper | SPA currentTrack/active alignment |

## Rejected / deferred (not fixed here)

- Cluster A diagnostics stale `lastTransportAction` (medium/low attribution only; no playback semantics change)
- C2/C3 Cast entry-id restamp / duplicate-track reorder (high, needs larger Cast redesign — not silent regressions of this cut’s primary paths; tracked follow-up)
- E1 Mode B stream sharing search rate limiter (ops tune; separate budget follow-up)
- F3 concurrent resolve race / F5 GC suggestion leak / F4 end-confirm race (medium; F1/F2 cover critical path)
- B4–B8 UX padding/copy/coverage gaps (medium/low polish)
- Deferred SSE mutex follow-up (`specs/party-host-apply-sse-mutex-followup.md`) — C1 ships monotonic drop; full shared mutex remains follow-up

## Cluster inventory

| Cluster | Commits | Outcome |
|---------|---------|---------|
| A Diagnostics | a953ab0 | Attribution-only risks; no ship fix |
| B UI ADR-0173 | 351656a, 3f82507 | B1, B2 fixed |
| C Party transport | dd9a96f–d73bef7 | C1, C4, C5 fixed |
| D SPA polish | c4f8e17 | D1 fixed |
| E Listen Along | 1ab417e | E2 fixed (+ F1 shared) |
| F Mode B suggest | 9938503–6e62519 | F1, F2 fixed |
| G Playlist visibility | 7574d1f | G1 fixed |
