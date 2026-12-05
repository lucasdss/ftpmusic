# ADR 0187 — Shell-wide Mini Hide + Artist Hero Collapse

Date: 2026-12-05  
Status: Accepted  
Related: ADR-0114, ADR-0143, ADR-0069, ADR-0070, ADR-0107, ADR-0188  
Behavior: `docs/HOME_MINI_REVEAL_BEHAVIOR_REPORT.md`,
`docs/ARTIST_DETAIL_UI_BEHAVIOR_REPORT.md`,
`docs/LIBRARY_SCROLL_CHROME_BEHAVIOR_REPORT.md`

## Background and Forces

ADR-0114 hid the mini player on primary-tab scroll for list space, diverging
from Spotify/YTM. Detail routes kept the mini in Scaffold `bottomBar` because
overlay + nestedScroll were gated on `showHeader` — an accidental coupling,
not a documented product choice. Users saw inconsistent chrome and lost
viewport on small screens inside Mix / Playlist / Album / Artist.

Artist detail kept a fixed `adp(130)` hero **outside** the collapsing chrome
(ADR-0069 / behavior report). Only Play All / bio / Similar collapsed; art
never left, so Albums/Songs lists stayed cramped under banner + mini + nav.

## Decision

1. **One overlay mini** — When a track is loaded and the bottom nav is shown,
   the shell overlays `ShellMiniPlayer` and slides it with
   `miniPlayerScrollSlide` / `MiniPlayerScrollVisibility`. Scaffold `bottomBar`
   is nav-only. Hide on vertical nested scroll; 200ms idle reveal;
   `forceVisible` on route change. Nested scroll attaches for every
   `showBottomBar` route (header enterAlways still only when `showHeader`).
2. **Fixed mini bottom pad** — Detail and settings Lazy lists that lost
   Scaffold mini inset consume `LocalMiniPlayerBottomContentPadding` (ADR-0143
   rule unchanged: pad tied to `trackLoaded`, not `miniScroll.visible`).
   Settings hub + `SettingsPageScaffold` leaves also pad for overlay clip.
3. **Artist hero collapses** — The `adp(130)` hero joins the existing
   `AppHeaderScrollState` collapsing chrome. **Only** the Albums/Songs `TabRow`
   stays pinned. Always-on floating `DetailBackButton` overlay; like/dislike
   stay on the hero and scroll away with it. EnterAlways still reveals chrome
   on scroll-up.

## Consequences

- Mini hide is app-wide shell behavior; docs must not claim primary-tab-only.
- Collection detail last rows stay clear of the overlay mini via Local pad.
- Artist reclaim ~130dp plus collapsing chrome on small screens; Play All is
  not pinned (scroll up to reveal).
- Dual nestedScroll (shell mini + Artist chrome) stays separate on purpose.

## Verification

- `MiniPlayerScrollVisibilityTest`; `resolveMiniPlayerBottomContentPadding` tests.
- Manual: fling Mix/Album/Playlist/Artist with track loaded — mini slides, nav
  fixed, idle reveal, last row not clipped.
- Manual Artist: scroll until chrome height → 0; only TabRow remains; floating
  back hittable; scroll-up restores hero.
