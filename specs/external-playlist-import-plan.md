# Plan: External playlist import

Spec: [external-playlist-import-spec.md](external-playlist-import-spec.md)  
ADR: [0171-external-playlist-import-pending-entries.md](../docs/adr/0171-external-playlist-import-pending-entries.md)

## Phases

### Phase 0 — Docs (done with this file)

Spec + ADR + this plan / challenge.

### Phase 1 — Parsers + matcher

- Package `data/playlistimport/` (`import` is a Java keyword): `ImportTrackRef`,
  `PlaylistImportParsers` (CSV, text, M3U), `ExternalPlaylistMatcher`.
- Unit tests: format fixtures + match rules (MBID, exact, duration collision → pending).

### Phase 2 — Pending table + reconcile

- Entity/DAO, Room 72→73 migration, `AppDatabase` wiring.
- `PlaylistRepository.importExternal` + `reconcilePendingEntries`.
- Hook reconcile in `MetadataSyncWorker`.
- Cascade delete pending on playlist delete.
- Unit tests for import + promote.

### Phase 3 — UI

- Library: Import from file / Paste list → preview → confirm.
- Playlist detail: pending rows + remove; Play/Shuffle resolved-only.

### Phase 4 — OAuth seams

- `ExternalPlaylistConnector` interface + Spotify/Apple stub adapters that
  document auth requirements and return empty / throw `NotConfigured` until
  credentials exist. YTM connector explicitly unsupported (file-only).

## Plan Challenge (failure modes)

1. **False-positive exact match** (same title/artist, different recording)  
   **Mitigation:** when duration known on both sides, require ±2000 ms; if
   multiple library rows share title+artist without a unique duration winner →
   leave pending (no silent bind).

2. **Position drift after user reorder**  
   **Mitigation:** promote uses **append-matched** — insert after current max
   resolved position (or `addToPlaylist` append). Do not re-interleave by stale
   import `position` after the user has edited order.

3. **Huge playlists / sync pressure**  
   **Mitigation:** hard-cap 5000 rows; chunk Room writes (200); reuse existing
   `add_tracks` worker chunking; preview shows truncate warning.

4. **OAuth / ToS / YTM**  
   **Mitigation:** v1 never scrapes; connectors are opt-in stubs; YTM remains
   export CSV/text only.

## Test gates

- Unit tests for parsers, matcher, importExternal, reconcile promote.
- `:app:assembleDebug` + targeted `testDebugUnitTest` for new packages.
