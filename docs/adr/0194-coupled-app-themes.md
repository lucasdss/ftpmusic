# ADR-0194: Coupled app themes with Classic default

Date: 2026-12-16
Status: Accepted
Related: [ADR-0054](0054-design-tokens-and-detail-chrome.md),
ADR-0151 (collection cover style packs),
ADR-0173 (Appearance cover radios)

## Background and Forces

ADR-0151 shipped five cover style packs (anime, futuristic, vintage,
watercolor, noir) selectable in Appearance. Chrome colors stayed fixed
Classic teal/purple tokens (`Theme.kt` / ADR-0054). Users want one choice
that rethemes covers, accents, and icon tints together.

## Decision

1. **Coupled theme id** — Reuse `KEY_COVER_STYLE_PACK` /
   `CoverStylePackPreference`. The id drives default covers **and**
   `FtpColors` / Material `colorScheme` via `LocalFtpColors` in
   `FtpmusicTheme`.
2. **Classic theme** — Today’s token hex values become pack id `classic`,
   the **default** for new installs. Cover WebPs alias to `anime` via
   `packs.json` `"covers": "anime"` (no new assets).
3. **Curated palettes** — Pack moods from generation prompts map to fixed
   hex tables in `ThemeCatalog` / `FtpColors`. No runtime image extraction.
4. **Always dark** — Unchanged. Party web and light mode stay out of scope.
5. **Migration** — Blank storage → `classic`. Existing saved `anime` (etc.)
   preserved. Semantic status colors stay shared across themes.

Rejected: separate App theme vs Covers pickers; shipping archived packs;
Classic-specific cover art generation; per-screen overrides.

## Consequences

- Appearance “Theme” section replaces “Covers” copy; swatches preview
  primary/secondary/surface.
- Nav, settings accents, and player non-art chrome read
  `MaterialTheme.colorScheme` / `LocalFtpColors` so theme switches live.
- In-app `FtpMusicLogo` mark is theme-tinted (header, About, splash).
  Play Store / launcher `play_store_icon_512` stays a single Classic asset.
- NP / mini **art wash** stays art-driven (`CoverScheme`). Chrome accents
  prefer art seed; `PlayerCoverScheme.accentOrFallback` uses **theme
  primary** when the seed is missing or fails WCAG AA.
- Backup key unchanged; new value `classic` is forward-compatible.
- Cover edit gallery hides alias-only packs (`packsWithOwnCoverAssets`);
  Classic active theme highlights the anime thumb via
  `CollectionCoverPackOrder.galleryHighlightPackId`.
- Header / About `FtpMusicLogo` is decorative (`contentDescription = null`);
  splash announces `"FTP Music"` (standalone, no adjacent title).
- Material `onPrimary` / `onSecondary` use `onAccentFor`: white when it clears
  AA (4.5:1), else dark — covers Vintage gold and mid-luminance secondaries.
- Every pack’s `navUnselected` stays ≥4.5:1 vs its background for
  unselected nav labels (Classic base `#888888`; inherited by other packs).
- Watercolor overrides `surfaceChipIdle` (not Classic idle grey).
- Missing/aliased WebP falls through to lettermark / MusicNote fallbacks
  (theme-independent lettermark hue; icon tint uses `LocalFtpColors`).

## Verification

- `DefaultCollectionCoverCatalogTest` — default `classic`; classic alias
  (mix/genre/playlist/`listAssets`); `packsWithOwnCoverAssets` excludes
  classic; blank `coverAssetPackId` → classic.
- `CollectionCoverPackOrderTest` — gallery highlight classic → anime.
- `ThemeCatalogTest` — known ids; unknown → Classic; primary/secondary
  contrast ≥ 3:1; all packs `onAccentFor(primary|secondary)` ≥4.5:1;
  all packs `navUnselected` ≥4.5:1; Watercolor `surfaceChipIdle` ≠ Classic.
- `ThemeSurfaceTokensComposeTest` — `queueTrackRowIdleBackground` /
  `artBackdropFallback` under Classic and Noir.
- Catalog ↔ `ThemeCatalog.knownIds` parity (every `packs.json` id).
- Gallery live-flip harness — classic→noir reorders thumbs / highlight.
- Backup — export/restore includes `noir` (and classic/anime).
- `CoverStylePackPreference` — blank/whitespace → classic; anime preserved;
  `set(unknown)` → classic; put-false fail-closed; same-id skips put.
- `SettingsViewModelTest` — init from saved anime; setCoverStylePack
  success / blank / persist fail.
- Appearance compose — six pack tags; Active subtitle; Classic selected
  semantics; empty `coverStylePacks` fallback; ThemeSwatch silent under
  radio; futuristic/watercolor/noir click.
- About compose — decorative logo (`contentDescription = null`) beside title.
- `FtpmusicThemeComposeTest` — live themeId flip (primary/surface/brandBg);
  Noir `onPrimary` dark.
- `FtpMusicLogoComposeTest` — announced under themes; header decorative;
  splash-style CD.
- `PlayerCoverSchemeTest` / `CoverSchemeTest` — theme `accentFallback`;
  lettermark accent; Noir NP fallback AA.
- `CollectionCoverPackOrderTest` — classic→anime highlight; live classic→noir
  flip reorders thumbs.
- Backup — export prefs round-trip; restore `applyPrefs` writes
  `cover_style_pack`.
- `SettingsIndexTest` — theme/colors/classic keywords; hub summary.
