# ADR 0189 — Mixed-list cover leading (amend ADR-0116)

Date: 2026-12-05  
Status: Accepted  
Related: ADR-0116, ADR-0104, ADR-0096  
Behavior: `docs/TRACK_NUMBER_CHROME_BEHAVIOR_REPORT.md`,
`docs/LIST_CHROME_BEHAVIOR_REPORT.md`

## Background and Forces

ADR-0116 put sequence `1..n` on Playlist / Daily Mix / Artist and metadata
track tags on Album. Favorites and Search already led with cover thumbs.
Market mobile (Spotify: art in all views except Album; Apple playlist view)
treats mixed lists as recognition problems, not ordinal problems. Sequence
numbers on Mix/Playlist fought Favorites visually and the product ask to
match that pattern.

## Decision

1. **Album only:** metadata `trackNumber` leading, gated by
   `showAlbumTrackNumbers` (unchanged). No per-row cover art.
2. **Mixed song lists** (Playlist, Daily Mix, Artist Songs, Favorites, Search,
   and similar): leading = `SongListLeadingCover` (~48dp thumb). No sequence
   column.
3. **Playing:** EQ replaces the leading slot (`SongListLeadingEqBars` on mixed
   covers; same bars in the album number slot when active).
4. **`showListSequence`:** removed from Appearance Settings. Pref key remains
   for backup/storage parity but does not drive UI chrome.
5. **Playlist edit mode:** checkbox leading still replaces cover while editing.

## Consequences

- One visual language for cross-album song lists.
- ADR-0116 sequence rule for Playlist/Mix/Artist is superseded here.
- Appearance loses “Numbers on playlists and mixes.”

## Verification

- Manual: Mix/Playlist/Artist/Favorites show covers; Album shows `#`; playing
  row shows EQ in the leading slot.
- Unit: list-chrome prefs still load; Appearance no longer toggles sequence.
