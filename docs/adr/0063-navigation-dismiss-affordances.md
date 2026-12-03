# ADR 0063 — Navigation Dismiss Affordances

Date: 2026-10-03
Updated: 2026-12-03
Status: Accepted
Related: ADR-0054 (detail chrome), ADR-0055 (navbar IA), ADR-0056 (settings stack-back),
docs/NAVIGATION_DISMISS_BEHAVIOR_REPORT.md, docs/DESIGN_CONSISTENCY_BEHAVIOR_REPORT.md

## Context

FTP Music mixed top-back (detail routes) with swipe-down minimize (Now Playing).
Settings kept AppHeader gear selected chrome and had no in-screen back, unlike
Profile / customMixes. Risk: treat dual pattern as bug, or leave Settings
visually orphaned.

Market (Spotify / Apple Music / YT Music): content stack = back chrome; full
player = overlay demote via swipe-down + down control.

Nested player sheets (Queue, Lyrics) previously lacked system-back interception,
so Back while a sheet was open popped Now Playing instead of closing the sheet.

## Decision

1. **Taxonomy (locked):**
   - **PUSH_WITH_BACK** — `DetailBackButton` (ChevronLeft, TalkBack “Back”) + system
     Back → `popBackStack`.
   - **PLAYER_SWIPE_MINIMIZE** — swipe-down **and** ↓ chevron (TalkBack “Minimize”) →
     same `onBack` → pop `nowplaying` → mini bar. Chrome always visible.
   - **SHEET** — in-player Queue / Lyrics and M3 action sheets: swipe/handle/scrim
     **and** chrome share one `onDismiss`; not nav destinations.
   - **TAB** — no back chrome.
2. **Nested system back (player):** Lyrics → Queue selection → Queue sheet → NP pop.
   Party history detail → list before sheet dismiss. Share / Cast / Party M3 sheets
   use framework dismiss (also gate NP drag while Share is open).
3. **Settings chrome:** PUSH_WITH_BACK. Hide `AppHeader` on `settings`.
4. **Shared dismiss contract:** `PlayerDragDismissBox` / sheet helpers; gesture ≡ chrome.
   Axis-lock after touch slop so album-art horizontal skip and NP vertical minimize
   do not fight.
5. **SHEET physics (documented split):**
   - Queue custom sheet: close when open fraction &lt; 0.5.
   - Lyrics handle: close past 48dp vertical drag (same threshold as NP).
   - M3 sheets: Material defaults (`skipPartiallyExpanded` where full-height).
6. **Motion:** `LocalReduceMotion` gates NP spring-back, Queue open/close snaps,
   Lyrics enter/exit slide.
7. **Predictive Back:** `MainActivity` sets `android:enableOnBackInvokedCallback="true"`.
   Queue and Lyrics use `PredictiveBackHandler` with finger-follow progress (queue
   fraction / lyrics translation); commit calls the same dismiss path as chrome.
   Selection mode and party history detail still use classic `BackHandler` layers
   above those handlers. Nav destinations rely on framework predictive pop.
8. **Non-goals:**
   - Do not replace player ↓ with ChevronLeft.
   - Do not add swipe-dismiss on album/artist/playlist/mix.
   - Do **not** ship a user preference for “gestures / arrows / both”.
   - Queue ↔ Lyrics are mutually exclusive (opening one closes the other).

## Consequences

- Dual dismiss intentional, market-aligned (consistency by class).
- TalkBack distinguishes Minimize (NP) vs Back (stack).
- Nested back covers player sheets, queue selection, party history detail.
- Edge insets: NP header uses `statusBarsPadding`; queue peek uses `navigationBarsPadding`.
