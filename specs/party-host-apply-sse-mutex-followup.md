# Follow-up: serialize host CAS apply with SSE apply

Status: Deferred (optional next)  
Date: 2026-11-30  
Parent: [`party-transport-mobile-and-reorder-spec.md`](party-transport-mobile-and-reorder-spec.md) C6b  
Shipped baseline: `d73bef7` (host-immediate apply after CAS Ok)

## Context

After host transport CAS succeeds, [`PartyPlaybackNode.applyHostCasSession`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/party/PartyPlaybackNode.kt)
applies locally under `runAsNode` so NP play/pause/skip are audible without
waiting for the SSE echo.

SSE `welcome`/`delta` still runs [`applySession`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/party/PartyPlaybackNode.kt),
which holds `applyMutex`. **Host apply does not.** Consistency today relies on:

1. Same CAS document as SoT (local apply + SSE payload).
2. `lastSession` updated before/at apply so identical SSE echo early-returns.
3. Idempotent [`applyPartyTransport`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/playback/PlaybackManager.kt)
   (no index jump if already seated; play/pause only on change; seek only if
   position delta > 2s).
4. `fence.isApplying` suppressing AUTO CAS during each `runAsNode`.

## Residual race (keeping current design)

| Risk | Likelihood | Impact |
|------|------------|--------|
| Host apply ∩ SSE apply interleave | Occasional on fast LAN | Benign double command; rare Cast JumpTo blip |
| `lastSession` write without mutex | Rare with same revision | Missed/out-of-order apply only if *different* revisions overlap |
| Stuck wrong entry forever | Very low | Shared CAS SoT + idempotent transport prevent permanent desync |

**Not at risk from this race alone:** systematic “buttons dead,” heartbeat undoing
pause/skip (fixed in C8), Dual inventing a different track than CAS.

Acceptable short-term: host snappiness > rare Cast stutter.

## Proposed fix (when field evidence warrants)

Serialize host-immediate apply with SSE apply **without** making NP wait behind
slow queue rebuilds on Main.

### Approach

1. **Single flight / shared `applyMutex`**  
   Route `applyHostCasSession` through the same mutex as `applySession` (or a
   dedicated apply channel that both consume).

2. **Never block Main on the lock**  
   Acquire mutex on IO (or a dedicated apply dispatcher). Only hop to Main for
   player/Dual mutations — same shape as today’s `applySession`.
   Blocking Main while a coroutine holds the mutex and needs Main → ANR/hang.

3. **Latest-wins after wait**  
   After acquiring the lock, drop the work if
   `session.revision < lastSession.revision` (or transport already matches a
   newer mirror snapshot). Prevents applying a stale pause after a newer skip
   that arrived while waiting.

4. **Keep C6b latency budget**  
   Target: NP audible change still ≤ ~300ms when mutex is free. If a queue
   rebuild holds the lock, either:
   - allow transport-only host applies to jump a “transport lane,” or
   - keep waiting but log `apply delayed ms=… behind=queue` so diagnostics show
     regressions.

### Non-goals

- Removing host-immediate apply (returning to SSE-only) — that reintroduces dead
  NP controls.
- Making heartbeat write `state`/`entryId` again.

## Trigger to implement

- Field reports of Cast hiccup / double JumpTo on party skip/pause, **or**
- Diagnostic rings showing overlapping `applyHostCasSession` + `applySession`
  with audible discontinuity, **or**
- Softening cast path further and wanting hard ordering before that work.

## Acceptance (when implemented)

- [ ] Host transport apply and SSE apply never interleave Dual/player mutations
- [ ] No Main-thread wait on `applyMutex`
- [ ] Stale host apply after wait is dropped (latest revision wins)
- [ ] NP pause/play/skip still meet ~300ms when mutex uncontended
- [ ] Unit test: concurrent host apply + SSE delta with same revision → single
      player transport apply (or second is no-op)
- [ ] Unit test: host pause enqueued, then newer skip revision → only skip applied

## Plan challenge (for implementer)

| # | Failure mode | Mitigation |
|---|--------------|------------|
| 1 | Mutex makes NP feel dead during SPA queue spam | Transport lane or timed wait + diagnostic; do not hold lock across network |
| 2 | Main deadlock | Lock off-Main only; document ordering in PartyPlaybackNode |
| 3 | Stale apply after wait | Latest-wins revision check mandatory |
| 4 | Over-engineering before evidence | Keep deferred until trigger above |
