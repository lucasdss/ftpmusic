# Play release 2.5.0

**versionCode:** 43 · **versionName:** 2.5.0 · **Room:** 73

Ship signed AAB to **Closed Testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

UI chrome cut after 2.4.0: shell-wide mini hide, Artist square hero collapse,
mixed-list cover leading, About on art.

## Why this release

Everything in [PLAY_RELEASE_2_4_0.md](PLAY_RELEASE_2_4_0.md), plus:

- Shell: one overlay mini on all `showBottomBar` routes; Scaffold `bottomBar`
  is nav-only; hide-on-scroll + idle reveal (ADR-0187)
- Artist: full-bleed square hero collapses into chrome; TabRow sole pin;
  on-art About → sheet when bio/rating present (ADR-0188)
- Mixed song lists (Playlist / Mix / Artist Songs / Favorites / Search):
  cover leading + EQ when playing; Album keeps metadata track numbers
  (ADR-0189); Appearance sequence toggle removed (pref kept for backup)
- Settings hub + `SettingsPageScaffold` leaves pad for overlay mini;
  share URL re-share hardened to http(s) only

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.4.0 | 42 | 73 | **43 / Room 73** |
| Play / local 2.3.2 | 41 | 73 | **43 / Room 73** |
| Play / local 2.3.1 | 40 | 73 | **43 / Room 73** |
| Play / local 2.3.0 | 39 | 73 | **43 / Room 73** |
| Play / local 2.2.0 | 38 | 73 | **43 / Room 73** |
| Fresh install | — | — | **43 / Room 73** |

No new Room migrations in this cut (still 73). **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut.
Pin the sidecar built from the same monorepo revision as this AAB. Android Start
Party fails closed unless `GET /rest/ext/party/health` returns
`protocolVersion >= 2`.

## Accepted residual risks

- Automatic backup hard failures return WorkManager success and retry next
  period (ADR-0185) — not mid-period backoff
- Cast multi-item reorder still full ClearAndPlay (local Exo uses multi-move)
- Device-loop heartbeat integration tests still thin (server + policy unit tests cover seek guard)
- Dual nestedScroll on Artist (shell mini + hero collapse) intentional; verify
  manually on small screens

## Pre-upload gates

```bash
cd compose && ./gradlew :app:assembleDebug
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.ui.components.SongListLeadingCoverTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.artist.ArtistBioUiTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.components.MiniPlayerScrollVisibilityTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.components.SettingsComponentsTest'
cd compose && ./gradlew :app:detekt :app:lintVitalRelease
make bundle-release
./compose/scripts/build-signed.sh
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
# APK: compose/app/build/outputs/apk/release/app-release.apk
```

## Manual smoke (Closed Testing)

- Upgrade over 2.4.0: Room stays 73; About shows `2.5.0 (43)`
- Mix / Album / Playlist / Artist: fling with track loaded — mini slides, nav
  fixed, idle reveal, last row not clipped
- Artist: scroll until only TabRow remains; floating back hittable; About opens
  sheet; scroll-up restores hero
- Favorites / Search / Playlist / Mix: covers on song rows; EQ only while playing
- Album: track numbers + EQ when playing (no covers)
- Appearance: no “Numbers on playlists and mixes” toggle
- Settings Appearance / hub with track loaded: last rows clear of mini
