# ADR 0171 — External playlist import + pending entries

Date: 2026-11-29
Status: Accepted
Related: ADR 0015, ADR 0129, specs/external-playlist-import-spec.md

## Context

Users want to migrate playlists from Spotify, Apple Music, and YouTube Music
into a Navidrome-backed local-first client. Server “Import playlist” (ADR-0015)
only pulls existing Subsonic playlists. Desired (ADR-0129) is a wishlist without
playlist position semantics. `playlist_entries.track_id` is NOT NULL and sync
assumes real Subsonic ids — ghost/null track ids would break flush and silently
drop in UI today.

## Decision

1. **Hybrid ingest:** v1 = CSV / plain text / M3U via SAF + paste. Official
   OAuth connectors (Spotify, Apple MusicKit) later emit the same
   `ImportTrackRef` list. No YTM scraping; YTM stays export-file.
2. **New table `playlist_pending_entries`** (Room v72→73), not Desired and not
   nullable `playlist_entries.track_id`. Rows hold identity facets +
   `playlist_id` + `position`. Local-only until promote.
3. **`PlaylistRepository.importExternal`** creates a local playlist, writes
   matched entries via local-first add, inserts pending for misses. Matcher:
   MBID → exact title+artist; optional duration ±2s collision guard; no FTS
   auto-bind. ISRC stored for future match when tracks gain ISRC.
4. **Reconcile** runs in `MetadataSyncWorker` after Desired reconcile. On match:
   promote with **append-matched** policy (add at end / after last resolved) if
   the playlist may have been reordered; delete pending; enqueue `add_tracks`.
5. **Play/Shuffle** ignore pending. Detail UI shows unresolved chrome.
6. **Delete playlist** cascades pending deletes.

## Consequences

- Pending does not sync across devices until promoted (documented limit).
- Playlist detail / track_count must account for pending in chrome.
- Schema migration required; no destructive fallback.
- OAuth phase adds connectors only — no second match path.
