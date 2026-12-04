# Spec: Collection detail hero consistency (Mix pattern)

## Problem

Daily Mix detail uses a square full-bleed hero, title on art, and sticky
Play/Shuffle. Album uses a shorter 260dp band with scrolling actions.
Playlist uses a centered 160dp stamp under a TopAppBar. Library Playlists
use 52dp list thumbs while Albums are a 2-col square grid. Track-row padding
also drifts (Playlist tighter than Mix/Album).

## Contract

### Detail heroes (Playlist, Album)

1. Hero is full-bleed square: `fillMaxWidth` + `aspectRatio(1f)`.
2. Title (and count / secondary meta) sit on the art over a bottom scrim.
3. Back sits on the art via `DetailBackButton` — no second status-bar inset.
4. Play / Shuffle / overflow pin via `stickyHeader` with cover-scheme gradient.
5. Playlist Add / Sort / Edit / search stay **below** sticky actions (scroll).
6. Album star / public rating / Desired stay **below** sticky actions (scroll).
7. Lazy header counts feed now-playing auto-center (parity with
   `mixDetailLazyHeaderCount`); every lazy item has `key` + `contentType`.
8. Detail cover decode is large (screen width / ~480); list cards stay modest.

### Track chrome

- `SongListRow` padding: `spacingXL` horizontal + `spacingM` vertical on Mix,
  Album, Playlist, and Artist Songs.

### Library Playlists listing

- 2-col `LazyVerticalGrid` matching Albums (square cell, `cornerM`).
- Decode ~160.dp; gate fallback fetch while scrolling (lambda-style read).
- Preserve long-press cover edit, overflow, sync/download badges, FAB/mini pad.

## Out of scope

- Artist detail hero square upgrade.
- New Library Songs tab.
- Search Songs / Favorites listing redesign.
- Shared mega-DetailScaffold unless duplication exceeds ~80 lines after land.

## Edges

- Empty playlist: hero + sticky overflow still available; empty CTA below.
- Loading / hard error: back still reachable.
- Playlist reorder / edit mode unchanged under the new header stack.
- Mini player: detail routes keep scaffold bottom bar; Library listing overlays.
