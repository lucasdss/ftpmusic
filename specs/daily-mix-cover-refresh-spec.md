# Spec: Daily Mix cover refresh

## Problem

Changing a Daily Mix cover persists in Room, but Home keeps the previous
card image until a reload. Picking **From albums** on the Daily Mix page can
also show a different image than the album the user selected; after Home
reload, Home shows the selected album cover.

## Causes

1. Mix detail and Custom Mix editor write `fixedCoverKind` /
   `fixedCoverValue` through `DailyMixRepository`. Home cards are a
   `LibraryViewModel.mixCards` snapshot. Home long-press already patches that
   snapshot; Mix detail and editor saves do not.
2. Mix detail resolves a pinned Navidrome cover with the first track artist
   and a null album. `rememberPreferredCoverArt` then prefers
   `artist|{name}.jpg` over the pinned `coverArtId`.

## Contract

1. A pinned `CollectionCoverKind.NAVIDROME` cover resolves by that
   `coverArtId` (navidrome disk cache, then authenticated getCoverArt URL).
   Unrelated artist or album name disk files must not replace it.
2. Derived/montage resolution may still use artist/album name fallback.
3. After any recipe cover write (Mix detail, Home long-press, Custom Mix
   editor save), Home mix cards show the new `fixedCoverKind` /
   `fixedCoverValue` without requiring pull-to-refresh.
4. Cover refresh patches existing cards. It does not wipe the shelf or
   regenerate mixes. An in-flight Home load overlays the latest recipe
   cover, name, and genres before publishing cards.
5. Mix detail hero and ArtBackdrop show the same pinned cover. No layout
   change.

## Edges

- Clearing a fixed cover restores AUTO pack/lettermark on Home and detail.
  A combined clear plus genre save uses the new recipe genres for AUTO.
- Bundled, local, and derived pins still update Home cards.
- Empty Home shelf: recipe Flow emissions are a no-op until cards exist.
  The next load still publishes the latest recipe cover.
- A transient recipe Flow error retries observation so later cover writes
  still patch Home.
- Album tiles keep preferring matching `artist|album` disk files; this spec
  only changes collection-cover resolution.

## Out of scope

- Mix montage / skipDerived rules
- Cover editor UI, style packs, themed filters
- Device install
