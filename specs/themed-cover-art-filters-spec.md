# Spec: Themed cover art filters

Status: Spike validated on device (2026-12-17); merge gated on visual sign-off  
Related: [ADR-0195](../docs/adr/0195-themed-cover-art-filters.md), ADR-0194, ADR-0090

## Goal

Optionally restyle in-app album and artist images to match the active coupled
theme, caching results on the phone.

## Behavior

1. Appearance → Theme → **Style album and artist art** (default **off**).
2. When **on** and theme ≠ `classic`, album/artist bitmaps shown through
   `CoverArtImage` / `ArtistAvatar` (and album detail hero) receive the theme
   recipe; originals remain visible until the themed file is ready.
3. When **off** or theme is `classic`, behavior matches pre-feature Coil loads.
4. Bundled `collection_defaults` / `theme_chrome` are **not** re-filtered.
5. `CoverScheme` / art washes keep seeding from **original** art.
6. Storage **Clear cover art** deletes `covers/`, Coil cover cache, and
   `covers_themed/`.
7. Pref `themed_cover_art` is included in config backup.

## Non-goals (v1)

- MediaSession / lock screen / notification / Cast / Android Auto / party web
- Neural style transfer
- Mutating authentic `covers/` bytes

## Edges

| Edge | Expected |
|------|----------|
| Process death mid-write | Atomic temp+rename; corrupt themed file deleted on Coil error |
| Rapid theme / toggle flips | New key path; in-flight jobs superseded; fail closed to original |
| Offline | Theme from local source only; never block scroll on network for filters |
| Prefer iTunes | Theme whichever URL the UI already resolved |
| Empty / missing art | Existing placeholders; no filter |
| Corrupt themed JPEG (Coil onError) | `invalidatePath` deletes file, drops path index, bumps version; sticky cleared; re-filter |
| Clear cover art | Wipes `covers/`, Coil, and `covers_themed/` (+ path index / jobs) |
| URL churn (https↔file) | Stable `artKey`; sticky themed path; Coil memory key on art identity |
| Library scroll burst | ≤2 concurrent filter jobs; eviction throttled |
| Pref collection | Hoisted via `LocalThemedCoverArtEnabled` (not per Lazy item) |
| Missing local source path | `decodeSource` returns null; never Coil-execute a filesystem path |

## Tests

- `ThemeArtFilterRecipeTest` — classic null; known recipes; noir/watercolor/futuristic apply; source not mutated; buckets; v2 strength
- `ThemedCoverArtPreferenceTest` — default off; persist; fail-closed; Flow mirror; garbage → off
- `ThemedCoverArtCacheTest` — classic skip; writes only under `covers_themed`; missing/empty/corrupt source; invalidatePath (+ `file://`); stable key; theme/bucket isolation; version bump; File source
- `ThemedCoverArtKeysTest` — nav id / names / `getCoverArt` sentinel; artist keys; https vs `navfile|` (callers must pass artKey); blank → unknown
- `RememberThemedCoverModelTest` — disabled/classic no-op; cache hit → themed path; LocalThemedCoverArtEnabled
- `SettingsViewModelTest` — clearCoverArtCache also clears themed cache
