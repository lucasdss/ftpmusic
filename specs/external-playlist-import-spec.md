# Spec: External playlist import (hybrid + deferred resolve)

## Problem

Users want to bring playlists from Spotify, Apple Music, and YouTube Music into
ftpmusic. Today “Import playlist” only means **server → Room** (ADR-0015). There
is no file/paste/OAuth path, and unmatched tracks disappear — the playlist
cannot gain them later when the library grows.

## Goals

1. **Hybrid ingest (1C):** ship file/paste (CSV, text, M3U) now; official OAuth
   connectors later emit the same normalized rows.
2. **Deferred resolve:** matched tracks become local playlist entries; unmatched
   become playlist-scoped **pending** rows that promote when the library later
   contains a match.
3. **Local-first:** create + matched adds follow ADR-0015 (Room → pending →
   `PlaylistSyncWorker`). Pending rows never flush to Subsonic.

## Contract

### Normalized model

Every source becomes ordered `ImportTrackRef`:

| Field | Required | Notes |
|-------|----------|-------|
| `position` | yes | 0-based import order |
| `title` | yes | trimmed; blank rows skipped |
| `artist` | preferred | blank → match only via MBID/ISRC |
| `album` | optional | stored on pending; not used for auto-match v1 |
| `durationMs` | optional | collision tie-break ±2000 ms |
| `isrc` | optional | stored; match when TrackEntity gains ISRC |
| `mbid` | optional | recording MBID |
| `externalId` | optional | Spotify/Apple/YTM id |
| `sourceHint` | yes | `spotify` / `apple` / `ytm` / `generic` |

### Ingest adapters (v1)

1. **CSV** — header-aware. Recognized columns (case-insensitive):
   `title`/`track`/`track name`/`song`, `artist`/`artists`, `album`/`album name`,
   `duration`/`duration_ms`/`length`, `isrc`, `uri`/`spotify uri`/`track uri`,
   `mbid`/`musicbrainz id`. Spotify export, Apple Music export, TuneMyMusic /
   Soundiiz CSV shapes covered by these aliases.
2. **Plain text / paste** — one track per line:
   `Artist - Title`, `Title - Artist`, or `Title` alone. Heuristic: if one `-`
   separator, left=artist right=title when sourceHint suggests streaming export;
   otherwise try both orientations against the library at match time only for
   exact hits (importer stores as title=right, artist=left when pattern matches
   `Artist - Title`).
3. **M3U / M3U8** — `#EXTINF:duration,Artist - Title` when present; else path
   basename without extension as title (weak; lands in pending often).

**No scraping** of YouTube Music / unofficial clients. YTM users export CSV/text.

### Matching (auto)

Order (stop at first unique hit):

1. ISRC — only when both import and `TrackEntity` expose ISRC (v1: store on
   pending; skip match until Track has ISRC).
2. MBID → `TrackDao.getTrackByMbid`.
3. Exact title+artist → `TrackDao.getTrackByExactTitleArtist` (needs non-blank
   artist). If multiple candidates somehow appear, prefer duration ±2s when both
   known; else leave **pending** (no silent false bind).

**Do not** auto-bind FTS / soft-typo hits.

### Persist on confirm

`PlaylistRepository.importExternal(name, rows)`:

1. `createPlaylist(name)` → resolved playlist id.
2. For each row in order: match → `PlaylistEntryEntity` + collect ids for
   `add_tracks`; miss → `playlist_pending_entries` at same `position`.
3. Update `track_count` = resolved + pending (UI may show “N ready / M waiting”).
4. Flush matched ids via existing local-first add path.
5. Return summary: playlistId, matched, pending, skippedBlank.

### Pending table

`playlist_pending_entries` (local-only, not Desired):

- `id` TEXT PK (UUID)
- `playlist_id`, `position`, `title`, `artist_name?`, `album_name?`,
  `duration_ms?`, `isrc?`, `external_source?`, `external_id?`, `mbid?`,
  `identity_key`, `created_at`, `matched_local_id?` (set briefly before promote)

Identity key: `mb:TRACK:…` / `isrc:…` / `nm:TRACK:title|artist` (normalized).

### Promote

After metadata sync (same hook as Desired reconcile): for each unresolved
pending, run matcher; on hit → insert/add entry preserving relative order
(append-matched policy if playlist was reordered — see plan challenge),
enqueue `add_tracks`, delete pending row.

### Play / Shuffle

Queue builders and playlist Play/Shuffle use **resolved entries only**. Pending
rows show “Waiting for library” chrome; not playable.

### Sync / multi-device

Only Subsonic track ids flush. Pending stays on-device until promoted. Other
devices do not see pending unless they import the same source list.

### Caps

Import preview/confirm hard-cap **5000** rows (truncate with warning). Batch Room
writes (chunks of 200).

## Surfaces

- Library Playlists: **Import from file** (SAF) + **Paste list** beside Import
  from Server.
- Preview sheet: name, matched/pending counts, Confirm.
- Playlist detail: pending rows grouped in a “Waiting for library” section after
  resolved tracks (ordered by `position`) with unresolved chrome; remove pending
  allowed.

## OAuth (phase 4 / later)

`ExternalPlaylistConnector` interface → `suspend fun fetchPlaylist(…): List<ImportTrackRef>`.
Spotify Web API + Apple MusicKit adapters; YTM remains file-only. Connectors do
not implement a second matcher.

## Out of scope (v1)

- Scraping YTM
- Auto fuzzy bind / review UI for ambiguous FTS hits
- Cross-device pending sync
- Changing Desired wishlist semantics
- ISRC columns on `tracks` (parse/store on pending only)

## Edge cases

- Empty artist → pending unless MBID/ISRC hits.
- Duplicate titles in library → duration tie-break or pending.
- Pending promote after user reorder → **append matched** (do not reshuffle).
- Delete playlist → cascade delete pending rows.
- Offline confirm → local playlist + pending OK; matched flush queues until online.
