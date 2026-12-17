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
- In-app `FtpMusicLogo` and Home Surprise Me art load per-theme WebPs from
  `assets/theme_chrome/<packId>/` (Classic keeps the original wordmark /
  shuffle baselines; other packs are restyles of those baselines). Chrome
  paths are **not** remapped through classic→anime cover alias.
  Play Store / launcher `play_store_icon_512` and OS `splash_logo` stay a
  single Classic asset.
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
  AA (4.5:1), else near-dark `#101010`, else black — covers Vintage gold and
  Classic purple secondary (where both lighter inks miss AA).
- Every pack’s `navUnselected` stays ≥4.5:1 vs its background for
  unselected nav labels (Classic base `#888888`; inherited by other packs).
- Chrome ladder: prefer `muted` (≥4.5:1) for readable secondary copy
  (empty states, section hints, settings subtitles); `navUnselected` (≥4.5:1)
  for interactive idle (nav) and quiet download glyphs; `dimmed` (≥3:1) for
  decorative / disabled chrome (borders, `SectionLabel` / Mix eyebrows,
  disabled content). Migrate remaining screens opportunistically — do not
  flatten hierarchy with a blanket `dimmed`→`muted` sweep. Accepted out of
  scope: EditSheet Hilt, Library/Home opportunistic dimmed body,
  PlayerBar/Search greys, CoverScheme BrandTeal, Classic≈Anime.
- Downloaded `AlbumDownloadBadge` uses opaque secondary fill so
  `onAccentFor` AA applies to painted pixels. Cached/queued overlays keep a
  translucent surface plate (quiet on art); list Dot and overlay share
  `quietDownloadStatusInk` → `navUnselected` (UI icons ≥3:1 on
  `surface@0.88` over white art).
- Watercolor overrides `surfaceChipIdle` (not Classic idle grey).
- Missing/aliased WebP falls through to lettermark / MusicNote fallbacks
  (theme-independent lettermark hue; icon tint uses `LocalFtpColors`).

## Verification

- `DefaultCollectionCoverCatalogTest` — default `classic`; classic alias
  (mix/genre/playlist/`listAssets`); `packsWithOwnCoverAssets` excludes
  classic; blank `coverAssetPackId` → classic.
- `CollectionCoverPackOrderTest` — gallery highlight classic → anime;
  live classic→noir flip reorders thumbs.
- `ThemeCatalogTest` — known ids; unknown → Classic; primary/secondary
  contrast ≥ 3:1; all packs `onAccentFor(primary|secondary)` ≥4.5:1;
  black rung pinned for Classic secondary; Vintage secondary → `#101010`;
  all packs `navUnselected` / `muted` ≥4.5:1; `dimmed` ≥3:1;
  Classic muted `#7C7C9C`; Noir muted `#7A7A7A` ≠ navUnselected;
  Watercolor `surfaceChipIdle` ≠ Classic.
- `ThemeSurfaceTokensComposeTest` — `queueTrackRowIdleBackground` /
  `artBackdropFallback` under Classic/Noir and Vintage/Watercolor.
- `DownloadBadgesTest` — opaque downloaded fill + AA ink;
  `quietDownloadStatusInk` → `navUnselected`; blend ≥3:1 over white art;
  classic→noir quiet-ink flip.
- Catalog ↔ `ThemeCatalog.knownIds` parity (every `packs.json` id).
- Gallery live-flip harness — classic→noir reorders thumbs / highlight;
  `galleryThumbBorderColor` flips Noir and Futuristic (L>0.6) to secondary;
  L=0.6 boundary keeps primary; empty pack under `FtpmusicTheme(noir)` and
  watercolor with `LocalFtpColors.muted` probe.
- Backup — export prefs round-trips every pack id; restore `applyPrefs`
  writes `cover_style_pack`.
- `CoverStylePackPreference` — blank/whitespace → classic; anime preserved;
  `set(unknown)` → classic; put-false fail-closed; same-id skips put.
- `SettingsViewModelTest` — init from saved anime; setCoverStylePack
  success / blank / persist fail.
- Appearance compose — six pack tags; Active subtitle; Classic selected
  semantics; empty `coverStylePacks` fallback; ThemeSwatch silent
  (`assertHasNoClickAction`) under radio; futuristic/watercolor/noir click.
- SettingsComponents — readable subtitles (`SectionToggleRow` /
  `OverwriteBehaviorOption` / `MetricRow`) use `muted`; unselected radio
  rings use `dimmed`; `SectionLabel` eyebrows stay `dimmed`.
- About / AppHeader compose — decorative logo beside title text (no logo CD).
- `FtpmusicThemeComposeTest` — live themeId flip (primary/surface/brandBg);
  Noir `onPrimary` dark.
- `FtpMusicLogoComposeTest` — announced under themes; header decorative;
  splash-style CD.
- `ThemeChromeCatalogTest` — classic ≠ anime paths; unknown → classic;
  every `ThemeCatalog.knownIds()` has logo + surprise_me WebPs; no cover alias.
- `PlayerCoverSchemeTest` / `CoverSchemeTest` — theme `accentFallback`;
  lettermark accent; Noir NP fallback AA.
- `SettingsIndexTest` — theme/colors/classic keywords; hub summary.
