# ADR 0116 — Track number column surface rules

Date: 2026-10-11  
Status: Accepted (Playlist/Mix/Artist sequence leading superseded by ADR-0189)  
Related: ADR-0104 (list chrome), ADR-0189, `docs/TRACK_NUMBER_CHROME_BEHAVIOR_REPORT.md`

## Context

Mix detail showed album `trackNumber` while rows followed mix position, so numbers looked out of order. Playlist/artist used list index; album used index instead of metadata tags. Market apps (Apple Music, YouTube Music mobile; Spotify album pages) show metadata `#` on albums and avoid album tags on shuffled/mixed lists.

## Decision

1. **Album:** Always sort by `discNumber` then `trackNumber` (nulls last). Leading column shows metadata track tag, gated by `showAlbumTrackNumbers` (SecureStorage `list_show_album_track_numbers`, default true).
2. **Playlist / Daily Mix / Artist / Favorites / Search (superseded by ADR-0189):** Leading chrome is `SongListLeadingCover` (cover thumb). No sequence column. `showListSequence` remains storage/backup-only and does not drive UI.
3. **Artist songs:** Keep title ASC order from DAO; leading cover follows list order (no sequence digits).
4. **Playing row:** EQ replaces the leading slot (`SongListLeadingEqBars` on mixed covers; same bars in the album number slot when active).
5. **Sync:** Persist `discNumber` + `trackNumber` from Subsonic on album/track upsert paths; album→tracks populate uses real `disc_number`.

## Consequences

- Album track-number toggle remains; sequence toggle is storage-only after ADR-0189.
- Album play indices match disc/track sorted UI order.
- Mixed lists use cover recognition instead of ordinal chrome.
