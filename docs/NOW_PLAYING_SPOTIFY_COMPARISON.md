# Now Playing vs Spotify — Comparative Review

Date: 2026-12-06  
Status: Research / Foundation (steering gate — no production code from this note)  
Scope: Expanded Now Playing (`PlayerBar` / route `nowplaying`) vs Spotify mobile NP; user gaps (art scale, swipe fluidness, empty top row)

## Method

- **Discovery (wave 1):** 4× Grok 4.7 + ftpmusic skill — Spotify landscape, ftpmusic implementation, Mix chrome forensics, gesture standards.
- **Validation (wave 2):** Subagent validators failed repeatedly (connection / no-progress). Coordinator re-verified critical claims against source in `PlayerBar.kt`, `PlayerDismiss.kt`, `NavHost.kt`, `MixDetailScreen.kt`, ADR-0063.
- Local screenshot `AppScreenshots/phone_03_nowplaying.png` is **stale** (still shows bottom nav; current `SyncNavChrome.showBottomBar("nowplaying")` is false).

## Locked product decisions (2026-12-07)

Steering gate resolved — implement Mix-like NP:

- **Art:** Daily Mix–like near full-bleed square; overlay chrome on art.
- **Swipe:** `HorizontalPager` (1:1 follow, settle on neighbor). **No** resting YT Music hairline peeks.
- **Top center:** `Playing from {contextSource}` (album / playlist / mix name).
- **Party:** Remove full-width party banners; badge suggestions on compact party icon (invite on tap; suggestions on long-press / invite hub).
- **Insets:** Status bar inset once (Scaffold only; no NP `statusBarsPadding`).
- **Clearance:** Single `nowPlayingQueuePeekClearance()` (`adp(92)`); drop stacked `adp(72)` spacer.

## Executive verdict

All three user complaints are explained by code:

| Symptom | Root cause | Confidence |
| --- | --- | --- |
| Empty row at top | Scaffold content padding already includes status bars; full-player `Column` adds `.statusBarsPadding()` again without `consumeWindowInsets` | High (code) |
| Art smaller than Daily Mix | Non-scrolling column; art = `min(width−2×spacing2XL, leftover height)`; leftover eaten by header + meta + seek + transport + **stacked** peek clearance `adp(92)` + `adp(72)` | High (code) |
| Swipe not Spotify-fluid | Custom `awaitEachGesture`: cover follows at **0.25×**, distance-only `adp(55)`, no velocity, release always springs to 0 (no page settle) | High (code) |

Do **not** make Now Playing into a Mix detail hero or a Spotify lyrics vertical feed. Fix insets, reclaim one clearance, replace art gesture with `HorizontalPager` (or 1:1 follow + velocity).

---

## Spotify NP baseline (sourced)

### Anatomy (top → bottom)

1. **Top row:** ↓ minimize (upper left); **center = playback source** (“Playing from …”) as a tap target; overflow. Empty top-center is a regression (iOS 2022 test removed playlist title; users missed it).
2. **Hero:** Square inset cover (skip surface) **or** Canvas 9:16 full-bleed replacing art.
3. **Under hero:** Title / artist (tap → album / artist), progress, transport.
4. **Card / scroll (mid-2025+):** Lyric / About / Explore peek under art by default — shrinks swipe target; transport sits ~⅓ up (Community, Jul 2025).
5. **Bottom:** Queue via three-line control → Play Queue sheet (May 2025 redesign adds shuffle/repeat/sleep inside queue).

### Gesture matrix (high trust)

| Gesture | Action | Notes |
| --- | --- | --- |
| Swipe down | Collapse NP | Anywhere except progress bar (How-To Geek Feb 2026) |
| Swipe L/R on art | Next / previous | Keep skip buttons; gesture is accelerator |
| Swipe L/R on mini title | Next / previous | Mini has play only |
| Edge system back | Leave NP | Fights art-skip if pager reaches screen edge |
| Vertical scroll (lyrics card) | Reveal lyrics / cards | Locks horizontal skip until scrolled back to top — **do not copy** |

Primary refs: [Spotify Now Playing help](https://support.spotify.com/us/article/now-playing/), [Lyrics](https://support.spotify.com/us/article/lyrics/), [Canvas guidelines](https://support.spotify.com/us/artists/article/canvas-guidelines/), [Queue newsroom May 2025](https://newsroom.spotify.com/2025-05-07/experience-a-new-dimension-of-music-discovery-with-more-controls-and-enhanced-tools/), [How-To Geek gestures](https://www.howtogeek.com/spotify-gestures-every-subscriber-should-know/), [Community layout Jul 2025](https://community.spotify.com/t5/Android/Android-app-now-playing-new-layout/td-p/7056766).

### Pitfalls not to copy

- Always-on lyric peek stealing swipe area.
- Making the whole player a vertical scroll (diagonal → lyrics; skip dies).
- Resting neighbor peek treated as “Spotify” — Spotify docs describe full-page snap on current cover, not a resting 4% hairline.
- Dropping the source row for a generic “Now Playing” label with empty center.

---

## ftpmusic implementation (verified)

### Hierarchy

```text
Scaffold { padding }                    // NavHost.kt ~458–582; includes status inset
  Box(Modifier.padding(padding))        // no consumeWindowInsets
    PlayerBar(expanded)
      ArtBackdrop
        PlayerDragDismissBox            // PlayerDismiss.kt
          Column(statusBarsPadding())   // PlayerBar.kt:292–295  ← 2nd status inset
            PlayerFullHeader            // ↓ Minimize + "Now Playing" + chips + Cast…
            PlayerMainBody
              Column(weight, bottom=adp(92))
                BoxWithConstraints(weight, TopCenter)
                  SwipeableAlbumArt
                title / artist / lyrics / reactions / stars
                seek + transport
                Spacer(adp(72))         // second peek clearance
            PlayerQueuePanel (overlay)
```

- Route: `composable("nowplaying")` → `PlayerBar` (`NavHost.kt`). No `NowPlayingScreen.kt`.
- AppHeader hidden: `"nowplaying"` in `HEADER_HIDDEN_EXACT` (`ShowAppHeader.kt`).
- Bottom nav hidden: `SyncNavChrome.showBottomBar("nowplaying") == false`.

### Art size

```text
nowPlayingArtSize = min(maxWidth − 2×sideInset, maxHeight)  // PlayerBar.kt:3023–3026
sideInset = spacing2XL() = adp(24)                          // call site :1082–1083
```

Mix hero: `fillMaxWidth().aspectRatio(1f)` (`MixDetailScreen.kt` ~394) — full-bleed, scrolls; title on art.

Approx (scale factor 1 assumptions):

| Device class | Mix square | NP art (height-bound) |
| --- | --- | --- |
| 360×800 | ~360 | ~190 |
| Pixel-class ~440×980 | ~440 | ~294–304 |

Drivers of the short square: non-scrolling stack; header row (~64dp); title/stars under art; seek + transport; **peek clearance applied twice** (`nowPlayingQueuePeekClearance` = `adp(92)` + `Spacer(adp(72))`).

### Swipe (`SwipeableAlbumArt`)

- Primitive: `pointerInput` + `awaitEachGesture` + `awaitFirstDown(requireUnconsumed = false)` — **not** `HorizontalPager`.
- Follow: `translationX = offset * 0.25f`, `rotationZ = offset * 0.015f` (:3211–3213).
- Peeks: 0.9× art, parked at ±0.96× peek width (~4% hairline), move at 0.5× (:3059–3111).
- Commit: `swipeDecision` distance-only `adp(55)` (:3012–3016, :3058). **No velocity.**
- Settle: always returns to `0f` (:3204) — skip then jump-cut home. Spring `animateTo(0)` damping 0.55 when motion is on (:3144–3147); `LocalReduceMotion` uses `snapTo(0)` (:3141–3142). Lean validator (Grok 4.7) confirmed custom loop + no velocity; refined “always animateTo” → “always settle to 0 (snap if reduce-motion)”.
- Clamp: `adp(200)`. Per-move `scope.launch { offset.snapTo(...) }` (:3173–3189).

### Dismiss (`PlayerDragDismissBox`)

- Same raw-loop family; vertical lock after touch slop; threshold `adp(48)`; clamp `adp(200)`; then `settleBack()` even after `onDismiss()` (:154–158).
- ADR-0063: PLAYER_SWIPE_MINIMIZE; chrome always visible; axis-lock vs art skip; do not replace ↓ with detail Back.

### Empty top row

**Confirmed cause:** double status-bar inset.

1. Scaffold default content insets → `Modifier.padding(padding)` (`NavHost.kt:581–582`).
2. No `consumeWindowInsets` in tree.
3. Player adds `.statusBarsPadding()` again (`PlayerBar.kt:295`).

Not AppHeader. Header row itself is not blank (↓ + “Now Playing” + chips). Mix intentionally avoids a second status pad.

### Tests gap

`NowPlayingArtSizeTest` / `NowPlayingComposeTest` / `SwipeDecisionTest` assert math helpers and that long swipes eventually skip. They do **not** host Scaffold (so double inset never fails), and do not assert 0.25 follow, velocity flicks, or clearance stacking.

---

## Gesture best-practice rubric (Compose)

Bar for “Spotify-fluid”: 1:1 finger follow; after slop one axis owns the pointer; low-velocity snap ~½ page; high-velocity fling advances one page; settle onto next page (not spring-home + bitmap swap); skip buttons remain; reduce-motion snaps.

Recommended primitive: **`HorizontalPager` + `PagerDefaults.flingBehavior`** (`PagerSnapDistance.atMost(1)`, `snapPositionalThreshold` default 0.5, `Spring.StiffnessMediumLow`). Drive playback from **`settledPage` once**. Vertical minimize → keep / move to `anchoredDraggable` two-anchor; parent must respect consumed deltas (seek / queue peek).

Refs: [PagerDefaults](https://developer.android.com/reference/kotlin/androidx/compose/foundation/pager/PagerDefaults), [Pager guide](https://developer.android.com/develop/ui/compose/layouts/pager), [nested scroll](https://developer.android.com/develop/ui/compose/touch-input/scroll/nested-scroll-modifiers), M3 motion / lateral transitions.

---

## Gap priority (uno-reverse)

| P | Symptom | Smallest fix | Do NOT |
| --- | --- | --- | --- |
| P0 | Empty top row | Remove player `statusBarsPadding` **or** `consumeWindowInsets` after Scaffold pad; keep one inset | Delete header row; remove Scaffold pad without a host guarantee |
| P0 | Dead swipe feel | Replace custom art drag with `HorizontalPager` (or 1:1 follow + velocity + page settle) | Add more parallax/rotation; drive skip from `currentPage` and `settledPage` |
| P1 | Small art vs Mix | Drop redundant `adp(72)` spacer **or** collapse double clearance to measured peek+tolerance; optional shrink sideInset | Blind `aspectRatio(1f)` in fixed column (clips / 0.dp landscape); copy Mix title-on-art without rehoming Cast/sleep |
| P2 | Top copy | Optional: “Playing from {source}” tap target instead of generic “Now Playing” | Spotify always-on lyrics strip; vertical feed of cards |

### MVP order (max 3)

1. Single status inset (empty row gone).
2. Fluid art skip via pager (or equivalent 1:1 + fling).
3. Reclaim one peek-clearance + verify transport still clears peek on 3-button nav.

### Cut list

- Always-on lyric / About peek under art.
- Resting neighbor peek as a “must match Spotify” requirement (optional after pager).
- Decorative 0.25 follow, tilt, multi-speed parallax.
- Folding queue + lyrics into one vertical scroller on the player.
- Replacing ↓ Minimize with Mix `DetailBackButton` (ADR-0063).
- Canvas / video mode (out of scope unless product asks).

---

## Steering-gate forks (need human choice)

1. **Art scale goal:** Max remaining square in column (keep type below) **vs** overlay chrome on near-full-bleed art (closer to Mix, fights ADR-0063 “chrome visible”).
2. **Neighbor peek:** Keep 4% hairline after pager **vs** full-bleed page with `contentPadding` only while dragging.
3. **Top center:** Keep “Now Playing” **vs** tappable “Playing from {source}” (Spotify parity).
4. **Clearance:** Remove `adp(72)` only **vs** measure peek and set one pad (safer on 3-button nav).

---

## Acceptance criteria (future fix)

- Cover tracks finger 1:1; no 0.25 lag / rotation on the settle path.
- Fast flick under 55dp still skips when velocity clears platform fling threshold; slow drag under ½ page cancels.
- Committed swipe settles onto next cover (no spring-home jump cut).
- Diagonal: more-vertical → dismiss only; more-horizontal → skip only; upward on art does nothing.
- Waveform fine-scrub does not also minimize; queue peek open does not also dismiss NP.
- One status-bar inset only; ↓ / Cast clear the clock.
- Reduce-motion: snap settle; controls still work.
- Tests: Scaffold-hosted inset; follow/settle; short flick; scrubber-vs-dismiss.

## Platform skills for Develop (when approved)

- Interface: less-is-more → android-compose-design → compose-ui
- Platform: jetpack-compose-performance (gesture / progress isolation); edge-to-edge (inset consume); testing-setup if new harness cases

## Related

- ADR-0063 navigation dismiss  
- `docs/PLAYER_SURFACES_UX_BEHAVIOR_REPORT.md`  
- `docs/NAVIGATION_DISMISS_BEHAVIOR_REPORT.md`  
- `specs/collection-detail-hero-consistency-spec.md` (Mix reference — **not** NP license)
