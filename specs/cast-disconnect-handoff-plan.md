# Cast disconnect handoff — fix plan

**Date:** 2026-12-05  
**Status:** Plan — **SHIP_WITH_GUARDS** (challenged; §5 original cut back)  
**Incident:** HITL Cast stop → phone plays wrong track + auto-starts  
**Authoring review:** Grok 4.7 + ftpmusic / media3-cast-integration  
**Double validation (2026-12-05):**  
1. Uno-reverse challenger (Grok 4.7 + ftpmusic + uno-reverse) → **SHIP_WITH_GUARDS**  
2. Independent auditor (Grok 4.7 + ftpmusic, re-derived from code) → **APPROVE_WITH_AMENDMENTS**  
**Related:** ADR-0007, ADR-0011, ADR-0016, ADR-0038, ADR-0066, ADR-0067, ADR-0132

---

## 1. When ADR-0132 was applied

| | |
| --- | --- |
| ADR | `docs/adr/0132-android-auto-hardening.md` — Accepted **2026-10-13** |
| Ship commit | `2d32ece` (2026-10-13 15:08 +0100) — `fix(auto): harden Dual adopt, voice expand, and radio gates` |
| Follow-up | Same-day `264f39a` / post-1.12 review: `noteLocalQueueMutation` / `shouldAdoptExternalTimeline` (~1s suppress) after local `syncDualQueueToPlayer` could false-adopt mid-sync |

**Intent:** When Android Auto / voice `setMediaItems` seats a timeline Dual never owned, adopt that timeline into Dual CONTEXT so BT resume / process death match the car.

**Gates as designed:**

- `onTimelineChanged(PLAYLIST_CHANGED)` → `maybeAdoptExternalTimeline` only if `!PlayerHolder.isCasting`
- Skip while `!shouldAdoptExternalTimeline()` (~1s after local Dual→player sync)
- No-op when player mediaIds already equal Dual
- Voice `adoptPlayerTimelineAsContext` bypasses the 1s gate

**Why Cast disconnect slipped through:** the 1s suppress is armed only from `syncDualQueueToPlayer`. Cast teardown never arms it. Disconnect clears `isCasting` *before* `CastPlayer` TransferCallback mutates Exo, so the receiver’s ~4-item window looks like an Auto playlist.

---

## 2. HITL incident (confirmed)

**Before:** Cast on Hallway — *Its So Easy – The Radiovipers* @ Dual idx **18**/46  
**After stop Cast:** phone speaker — *I Got You (I Feel Good)* @ Dual idx **3**, position 0, PLAYING

```
18:55:37  Cast mirror → Its So Easy @ local idx 18 (queue=46)
18:56:59.795  adoptPlayerTimelineAsContext items=4 start=3 source=Android Auto
18:56:59.798  transition Low – Ann Lines idx=3 count=4
18:56:59.802  onSessionEnded error=2161  (CAST_END_APP_NOT_RUNNING — expected after endCurrentSession(true))
18:56:59.835  [switchToLocal] restoring full queue: saved=46 local=4
18:56:59.844  transition I Got You… idx=3 count=46 → PLAYING pos=0
```

---

## 3. Root-cause chain (merged assessment)

All three parent hypotheses are **confirmed**; H1 is what the user heard.

### H1 — Truncated-index persist (CONFIRMED — heard track)

1. `positionPoller` every 5s while casting writes `savePositionOnly(CastPlayer.currentMediaItemIndex, CastPlayer.currentPosition)` (`MediaService` ~2411–2422). Comment claims Exo is frozen at cast start; mirror/`syncReceiverPosition` actually seek Exo to Dual 18. CastPlayer index is the **receiver status window** (~3–4 items per ADR-0007). After Radiovipers was current in that window, poller stored **index 3** beside the still-intact 46-row Dual list.
2. `CastButtonState.disconnect()` calls `PlayerHolder.player?.stop()` **before** `onDisconnectRequested`.
3. Disconnect mapped save (`resolveCurrentIndexForPersistence` → Dual 18) runs only when `playbackState != STATE_IDLE`. After `stop()`, player is IDLE → **ADR-0038 mapped save is skipped**. Room keeps window index 3.
4. `applySwitchToLocalRestore` sees `saved=46`, `local=4`, calls `restoreQueue(..., currentIndex=3, ...)` → seats Dual row 3 (*I Got You*).

### H2 — ADR-0132 false adopt (CONFIRMED — executed; Dual later overwritten by restore)

1. `onDisconnectRequested` sets `isCasting = false`, then `switchToLocalPlayback()`, then `endCurrentCastSession()`.
2. Session end runs `CastTransferFilter.transferFilteredState` → copies remote window onto Exo (count=4, idx=3).
3. Exo emits `PLAYLIST_CHANGED` with `isCasting=false` and suppress idle → adopt as `source=Android Auto`, clears PRIORITY, schedules 4-item persist.
4. ~40ms later `restore()` still reads 46 tracks (4-item write not committed) and rebuilds Dual/Exo from Room — so the *heard* queue is the 46-row list at index 3, not the 4-item adopt. Adopt remains dangerous (can win Room later; wiped PRIORITY in memory).

### H3 — playWhenReady bleed (CONFIRMED — secondary)

`switchToLocalPlayback` sets `ep.playWhenReady = false`, then `restoreQueue` defaults `playWhenReady = true` → `playAll` → `play()`. Phone auto-starts on speaker.

---

## 4. Media3 / Android Cast best-practice gaps

Media3 sample (`RemoteCastPlayer` + `SessionAvailabilityListener` + `PlayerTransferState`) assumes **one shared timeline** between local and remote. This app’s remote timeline is the **receiver status window**; Dual is the logical queue (ADR-0007 / ADR-0067). Copying window index onto full Dual seeks the wrong row.

| Gap | App today | Best practice / needed |
| --- | --- | --- |
| Transfer SoT | TransferCallback shrinks Exo to window, then Room expands | One handoff owner; map by `currentItemId` / entryId into Dual, don’t treat window index as Dual index |
| Adopt trigger | Any PLAYLIST_CHANGED while `!isCasting` | Adopt only genuine Auto/voice seats — not Cast teardown subsets |
| `isCasting` lifetime | Cleared before session end / transfer | Keep “casting or handoff” true until restore finishes, or snapshot before clear |
| Playhead persist | CastPlayer index + `currentPosition` after stop | `resolveLocalIndexFromReceiverId` + `approximateStreamPosition` (already used by mirror / ADR-0011) |
| Session seat | MediaSession already on Exo when transfer mutates Exo | Transfer should not shrink the player the UI just adopted; restore / `ensureExoMatchesDual` own local timeline |
| `2161` | Looks alarming in logs | Normal after `endCurrentSession(true)` — not a separate bug |

Do **not** rip out Dual SoT, full Dual→Cast load, `CastPlayer`, or ADR-0132 Auto adopt (Chesterton fences — §6).

---

## 5. Fix plan (prioritized) — post-challenge ship set

> **Challenge result:** Original §5 was **not** approved verbatim.  
> Challenger: an implementer could follow original M2/M3/M5 literally, pass tests, and still persist window index 3 + auto-play.  
> Both auditors: H1/H2/H3 **confirmed**; ship the **minimum three behaviors** below.

### MUST-SHIP (prevents this HITL)

#### M1 — Poller: mapped Dual index + approx playhead (SHIP_WITH_GUARDS)

- **Problem:** Poller is the standing writer of window index 3 beside the 46-row list.
- **Change:** While `isCasting`, persist `resolveCurrentIndexForPersistence(exo)` + `approximateStreamPosition`. **On map miss: skip the write** — do not fall back to CastPlayer window index.
- **Files:** `MediaService.kt` (`positionPoller`)
- **Test:** Must enter the poller path (not only call the resolver in isolation).

#### M2 — In-memory handoff snapshot **before** `stop()` (REWRITE) + M4

- **Problem:** Snapshot at start of `onDisconnectRequested` is already after `CastButtonState.disconnect()`’s `stop()`. Also `onIsPlayingChanged(false)` → `saveQueueState("pause")` from that `stop()` is not joined by `switchToLocalPlayback`.
- **Change:**
  1. First line of `disconnect()`: set handoff flag; capture mapped Dual index + `approximateStreamPosition` (+ `currentItemId`) into fields restore closes over.
  2. **Then** `stop()`.
  3. While handoff flag set: skip pause-path `saveQueueState`.
  4. `applySwitchToLocalRestore` seats from the **captured** index/position; pass `playWhenReady = false` on **every** branch.
- **Files:** `CastButtonState.kt`, `MediaService.kt`
- **Test:** Drive real `disconnect()` — Exo 46 / Cast idx 3 / itemId→18 / approx≈120s → seat 18 / ~120s / not playing; pause `saveQueueState` not entered from that `stop()`.
- **Shared Speaker:** decide pause-vs-party-resume before coding (next apply may re-`play()`).

#### M3 — Adopt flag only (SHIP_WITH_GUARDS — CUT subset rule)

- **Change:** `maybeAdoptExternalTimeline` returns while `switchingToLocal || disconnectingManually` only. **No** “ids already in Dual ∧ shorter” rule — that breaks real ADR-0132 Auto seats.
- **Also gate on same flag:** Continuous Play append + transition `saveQueueState` during handoff.
- Keep ~1s local-sync suppress untouched. Voice adopt stays direct.
- **Test:** Flags clear + player id already in Dual → adopt **still runs**.

### CUT from this PR

| Item | Why |
| --- | --- |
| Original M2 (Room snapshot after / in callback only) | Capture site after `stop()` |
| M3 Dual-subset adopt rule | Breaks Auto; flags alone fix H2 |
| M5 mutex/generation as written | `savePositionOnly` ignores generation; wrong writer |
| S1 skip TransferCallback shrink | Doesn’t fix heard idx 3; risks local→remote seed |
| S2 re-resolve itemId after session end | `mediaStatus` may be null; Room fallback *is* this bug |

### Optional later (not required for this HITL)

- Suppress poller writes once handoff started / generation-aware `savePositionOnly` if races return
- S1 remote→local only after M1/M2 proven
- S2 only with id captured in M2 (never re-read RMC after end)
- RemoteCastPlayer migration — own ADR; document `2161` as expected

---

## 6. Chesterton fences (do not remove)

- Dual as logical queue + Room SoT (ADR-0007, ADR-0067)
- Full Dual→receiver load (`loadFullQueueToReceiver`, ADR-0007 §3, ADR-0016)
- `ensureExoMatchesDual` before receiver loads (ADR-0038)
- Mirror + `resolveLocalIndexFromReceiverId` / entryIds (ADR-0011, ADR-0016, ADR-0040)
- `CastPlayer`, `SubsonicMediaItemConverter`, null-URI transfer filter
- ADR-0132 adopt for real Auto/voice + ~1s suppress around `syncDualQueueToPlayer`
- Async disconnect restore (ADR-0066): capture on main, Room off main, `switchingToLocal` until restore done
- `onSessionEnding` / empty-timeline detach (MediaSession `currentIndex < windowCount` crash guard)

---

## 7. Test gaps to close

| Existing | Misses / danger |
| --- | --- |
| `disconnect savePositionOnly uses mapped full-queue index` | Only calls resolver; never poller / real `disconnect()` |
| Truncated restore integer compares | Never `applySwitchToLocalRestore(saved idx=3, size=46, local=4)` |
| `PlaybackControlsTest` cases locking CastPlayer index / IDLE skip | **Retire or invert** — they encode today’s bug |
| Post-1.12 adopt note | Local sync only; not Cast teardown |

**Required regressions (challenger):**

1. Drive `disconnect()`: Exo 46, Cast idx 3, itemId→18, approx≈120s → seat 18 / ~120s / `playWhenReady=false`; pause `saveQueueState` not entered from that `stop()`.
2. Flags clear + player id already in Dual → adopt still runs (proves no subset rule).
3. Poller tick while casting with window idx 3 / Dual map 18 → persists 18 + approx (or skips on miss).

Delete as proof of this bug: “after stop already IDLE”, “older generation cannot overwrite”, subset-only adopt tests.

HITL: Cast mid-queue → Disconnect → same title, **paused**, scrub ≈ Cast playhead; log has **no** `adoptPlayerTimelineAsContext … source=Android Auto` during handoff.

---

## 8. Suggested implementation order

1. **M1** (stop poller poisoning Room)
2. **Rewritten M2 + M4** (capture before `stop()`, live seat from capture, no auto-play, suppress pause save)
3. **M3 flags only** (+ CP / transition save suppress during handoff)
4. HITL on Pixel
5. Optional follow-ups only if races remain

---

## 9. Success criteria

- Disconnect never seats Dual current track from a truncated-window index.
- ADR-0132 adopt never runs on Cast teardown; Auto adopt of ids already in Dual still works.
- Phone does not auto-play after user-initiated Cast stop (party policy explicit).
- Unit tests above green; HITL log: mapped seat matches last Cast mirror idx; no false Android Auto adopt during handoff.

---

## 10. Double-validation record

| Pass | Role | Verdict |
| --- | --- | --- |
| Authoring | Grok 4.7 + ftpmusic + media3-cast | Wrote original plan |
| Challenge | Grok 4.7 + ftpmusic + uno-reverse | **SHIP_WITH_GUARDS** — do not implement §5 original verbatim |
| Independent audit | Grok 4.7 + ftpmusic (re-derived from code) | **APPROVE_WITH_AMENDMENTS** — H1/H2/H3 confirm; amend M2/M3/M5/S1/S2 |

**Parent merge:** Plan status upgraded only after both challenge passes; ship set = M1 + rewritten M2/M4 + M3 flags; CUT subset rule, M5-as-written, S1, S2 for this PR.
