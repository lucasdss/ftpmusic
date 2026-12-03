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
   - **PUSH_WITH_BACK** — `DetailBackButton` (ChevronLeft) + system Back → `popBackStack`.
   - **PLAYER_SWIPE_MINIMIZE** — swipe-down **and** ↓ chevron → same `onBack` → pop
     `nowplaying` → mini bar. Chrome always visible; gesture is acceleration.
   - **SHEET** — in-player Queue / Lyrics and M3 action sheets: swipe/handle/scrim
     **and** chrome share one `onDismiss`; not nav destinations. Physics may differ
     (custom fraction sheet vs M3); semantics must match.
   - **TAB** — no back chrome.
2. **Nested system back (player):** Lyrics → Queue → NP pop. Each layer’s
   `BackHandler` closes only that layer; bare NP uses default Nav pop.
3. **Settings chrome:** treat as PUSH_WITH_BACK. Hide `AppHeader` on `settings`
   (`HEADER_HIDDEN_EXACT`). Title row = `DetailBackButton` + "Settings".
   Entry still `navigateToSettings()` / ADR-0056 stack policy.
4. **Shared dismiss contract:** player vertical drag and ↓ chrome call the same
   lambda (`PlayerDragDismissBox` / sheet helpers). Gesture ≡ chrome within a class.
5. **Non-goals:**
   - Do not replace player ↓ with ChevronLeft.
   - Do not add swipe-dismiss on album/artist/playlist/mix (`PUSH_WITH_BACK`).
   - Do **not** ship a user preference for “gestures / arrows / both” — always
     both where the class supports gestures; chrome + system back on push details.
   - Motion intensity stays on `LocalReduceMotion` only.

## Consequences

- Dual dismiss documented as intentional, market-aligned (consistency by class).
- Settings visually matches Profile; no stacked logo+gear+back.
- Gear remains entry from primary-tab AppHeader only.
- Queue/Lyrics system back closes the sheet first; NP minimize only when topmost.
- Lyrics SHEET parity: handle swipe + ↓ chrome (+ Close secondary) share dismiss.
- Supersedes ADR-0054/0055 implication that Settings keeps AppHeader while
  visible on that route.
