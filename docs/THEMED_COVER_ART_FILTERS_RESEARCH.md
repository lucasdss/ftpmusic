# Themed cover art filters — research & phone spike

Date: 2026-12-17  
Branch: `themed-cover-filters`  
Related: ADR-0194, ADR-0090, ADR-0151

## Question

Can coupled app themes (ADR-0194) restyle **real** album/artist bitmaps on
device, behind a setting, without mutating the authentic cover cache?

## Baseline

Themes today change chrome (`FtpColors`), bundled collection defaults
(`collection_defaults/`), and `theme_chrome/` assets. Real covers load via
Coil (`CoverArtImage`, `ArtistAvatar`) from Navidrome / `covers/` — no
pixel transform. Art-derived washes (`CoverScheme`) tint backgrounds only.

Sources: `docs/adr/0194-coupled-app-themes.md`,
`compose/.../CoverArtImage.kt`, `CoverArtFallbackService.kt`.

## Fidelity choice (settled)

**Stronger local filters** (ColorMatrix + vignette + procedural grain +
light wash) — not ML style transfer, not ColorMatrix-only. In-app UI only
(not MediaSession, notifications, Cast, party web).

## Approach shipped in the spike

| Piece | Location |
|-------|----------|
| Recipes | `ThemeArtFilterRecipe` (`ALGORITHM_VERSION = 2`) |
| Disk cache | `cacheDir/covers_themed/{themeId}/…` via `ThemedCoverArtCache` |
| Pref | `KEY_THEMED_COVER_ART` / `ThemedCoverArtPreference` (default off) |
| UI resolve | `rememberThemedCoverModel` → `CoverArtImage` / `ArtistAvatar` / album hero |
| Clear | Storage clear cover art also wipes `covers_themed/` |

Originals stay in `covers/` (ADR-0090). First paint shows the original until
a themed JPEG is ready. Classic theme is a no-op even when the toggle is on.

### Recipe intent

| Theme | Effect (ALGORITHM_VERSION **2**) |
|-------|--------|
| classic | Identity / skip |
| anime | Strong sat/contrast + magenta wash + teal cel secondary wash |
| futuristic | Strong cool cast + cyan wash + neon-edge vignette |
| vintage | Sepia + slight warmth/vignette/grain bump (small step) |
| watercolor | Soft desat + lavender wash + bloom radial + heavier grain |
| noir | Greyscale + contrast + heavy vignette (**unchanged** from v1) |

Overlays are procedural (no bundled texture assets). v2 regenerates
`covers_themed/` via algorithm version in the cache key.

## Alternatives rejected

- **Coil-only Transformation without disk cache** — recomputes on every
  decode; poor offline/scroll behavior.
- **Overwrite `covers/`** — breaks soft-placeholder / TTL / SHA meta
  (ADR-0090).
- **On-device neural style transfer** — APK size, battery, jank; deferred.
- **System surfaces** — Cast fetches remote URLs; MediaSession /
  notifications use separate loaders; out of ADR-0194 theme scope for v1.

## Phone HITL (Pixel 8 Pro `38091FDJG00DET`)

- Signed `:app:installRelease` (upload key) — `versionName=2.8.0`,
  `lastUpdateTime=2026-12-17 19:39:41`.
- Appearance → Theme: **Noir** active, **Style album and artist art** ON
  (persists across process death).
- Library Albums grid remains interactive; album detail hero uses
  `CoverArtImage` (themed path). Screenshots under worktree
  `.tmp/themed-cover-hitl*.png`.
- Release builds cannot `run-as` to list `covers_themed/`; validate via UI
  and unit tests instead.

## Scroll flash (assessed 2026-12-17)

**Symptom:** Library album tiles flip original → themed on every scroll pass.

**Root cause:** Themed disk keys used the **resolved Coil URL**.
`rememberPreferredCoverArt` alternates `https://…getCoverArt` ↔
`file://…/covers/` as the authentic cache fills, so each pass looked like a
miss → showed original → re-ran the filter.

**Fix:** Stable `ThemedCoverArtKeys` (`nav|<id>` / `album|artist|album`),
in-memory path index, sticky themed path, Coil memory/disk keys on art
identity + theme (not URL). Per-key mutex (not global). Cold miss still shows
original once until the themed JPEG exists.

## Risks / follow-ups

- Some Now Playing / mini `AsyncImage` call sites still bypass
  `CoverArtImage` — theming is incomplete there until wired.
- Filter cost on first view of each cover; LRU caps themed bytes at ~25% of
  cover-art quota.
- Recipe knobs may need tuning after visual review (esp. anime / watercolor).
- Old themed files keyed by URL hash are orphans until Clear cover art / LRU.

## Uno-reverse (light)

Keep: separate themed cache, toggle default off, classic no-op, UI choke
point only.  
Cut: ML, system art, dual Coil global interceptor, texture asset pack for
v1.  
Accepted: procedural grain instead of PNG overlays; deferred NP AsyncImage
parity.
