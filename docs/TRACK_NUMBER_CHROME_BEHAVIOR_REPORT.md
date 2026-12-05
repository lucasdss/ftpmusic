# Track number / leading chrome — behavior report

Date: 2026-10-11 (amended 2026-12-05, ADR-0189)  
Related: ADR-0104 (list chrome), ADR-0116 (album numbers), ADR-0189 (mixed cover leading)

## Rules

| Surface | Leading | Toggle / notes |
|---|---|---|
| Album | Metadata `trackNumber` tag | `showAlbumTrackNumbers` (default ON); order disc then track ASC |
| Playlist / Daily Mix / Artist Songs | Cover thumb (`SongListLeadingCover`) | No sequence; ADR-0189 |
| Favorites / Search | Cover thumb | Same helper; EQ when `currentTrackId` matches **and** playing |
| Playing row | EQ in leading slot | Replaces cover or album `#` (gated on `isPlaying`) |
| Playlist edit mode | Checkbox | Temporarily replaces cover |

## Leading slot

- Mixed lists: ~48dp clipped cover (`iconLarge` / Favorites parity); MusicNote fallback.
- Album: narrow `widthIn(16..28.dp)` cell for `#` or EQ.
- `showListSequence` no longer drives chrome (Appearance toggle removed; storage key kept for backup).

## Sync tags

Library sync persists Subsonic `track` → `track_number` and `discNumber` → `disc_number` on:

- `cached_album_tracks` (album track sync)
- `tracks` via `parseSongMapToTrack`, starred upsert, playlist import
- `populateAllTrackGenres` uses `cat.disc_number` (not hardcoded `1`)
- `upsertTracksPreserveCache` merges `discNumber`

## Settings

Appearance → list chrome:

1. Track numbers on albums  
2. ~~Numbers on playlists and mixes~~ (removed; ADR-0189)
