# ADR-0195: Themed cover art filters (in-app, cached)

Date: 2026-12-17  
Status: Accepted (spike; merge after visual sign-off)  
Related: [ADR-0194](0194-coupled-app-themes.md),
[ADR-0090](0090-cover-art-soft-cache-and-revalidation.md),
[ADR-0151](0151-collection-default-covers-and-image-library.md),
[specs/themed-cover-art-filters-spec.md](../../specs/themed-cover-art-filters-spec.md),
[docs/THEMED_COVER_ART_FILTERS_RESEARCH.md](../THEMED_COVER_ART_FILTERS_RESEARCH.md)

## Background and Forces

ADR-0194 couples chrome colors and bundled collection covers to one theme id.
Real album/artist photos stayed unfiltered. Users want an optional “theme look”
on those photos, applied and cached on the phone, without waiting for server
side processing or shipping ML models.

## Decision

1. **Toggle** — `KEY_THEMED_COVER_ART` (default false) in Appearance under Theme.
2. **Recipes** — Deterministic per-theme ColorMatrix + vignette + procedural
   grain (+ light wash). Versioned as `ThemeArtFilterRecipe.ALGORITHM_VERSION`.
   Classic is identity (skip).
3. **Separate cache** — Write themed JPEGs under `cacheDir/covers_themed/`;
   never overwrite authentic `covers/` (ADR-0090).
4. **UI choke point** — `rememberThemedCoverModel` used by `CoverArtImage` and
   `ArtistAvatar` (album hero via `CoverArtImage`). No global Coil interceptor
   (avoids surprising MediaSession / notification loaders).
5. **Surfaces** — In-app only. Cast, notifications, MediaSession, party web out
   of scope.
6. **Show original until ready** — Avoid blank tiles on first paint.
7. **Clear** — Existing Clear cover art also wipes `covers_themed/`.

Rejected: ML style transfer; overwriting `covers/`; live RenderEffect-only
without disk cache; theming system artwork in v1.

## Consequences

- First view of each cover pays a background filter cost; themed bytes count
  toward ~25% of the cover-art quota for LRU eviction.
- Some Now Playing / mini `AsyncImage` paths may still show unfiltered art
  until migrated to `CoverArtImage` / `rememberThemedCoverModel`.
- Backup exports the new pref key via `BackupKeys.PREF_KEYS`.

## Verification

- Unit: `ThemeArtFilterRecipeTest`, `ThemedCoverArtPreferenceTest`,
  `ThemedCoverArtCacheTest`.
- Device: signed install on Pixel 8 Pro; Appearance toggle + Noir; Library
  albums grid / album detail remain usable (see research note).
