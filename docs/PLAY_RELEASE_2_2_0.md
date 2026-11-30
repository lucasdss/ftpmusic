# Play release 2.2.0

**versionCode:** 38 · **versionName:** 2.2.0 · **Room:** 73

Ship signed AAB to **internal testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Post-2.1.9 feature + correctness cut: listen outbox, share create/manage/export,
Web Jam / Party host, external playlist import, Cast Wi‑Fi visibility, plus
ship-blocker fixes (Party-end queue preserve, CP epoch on replace, import refresh
race, CSV paste mis-route).

## Why this release

Everything in [PLAY_RELEASE_2_1_9.md](PLAY_RELEASE_2_1_9.md), plus:

- Navidrome listen-history outbox + first-setup seed (Room 71→72)
- Guest share links, Settings share management (RFC3339 expiry), track file export
- Web Jam sidecar + Android Party host (confirm → seat → QR; CAS control)
- External playlist import (CSV/text/M3U) with deferred `playlist_pending_entries`
  (Room 72→73)
- Cast button hidden off Wi‑Fi/Ethernet unless casting/connecting (ADR-0172)
- BT A2DP route reassert when resume policy skips while playing
- Review fixes: Party end does not wipe Room queue; CP epoch always bumps on
  context replace; import local-ahead refresh; CSV header-only paste detection

See [POST_2_1_9_RELEASE_REVIEW_BEHAVIOR_REPORT.md](POST_2_1_9_RELEASE_REVIEW_BEHAVIOR_REPORT.md).

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.1.9 | 37 | 71 | **38 / Room 73** |
| Fresh install | — | — | **38 / Room 73** |

Migrations **71→72** (listen outbox) and **72→73** (`playlist_pending_entries`).
**No** `fallbackToDestructiveMigration`.

## Pre-upload gates

```bash
cd compose && ./gradlew :app:assembleDebug
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.data.db.AppDatabaseMigrationsTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.repository.ShareRepositoryTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.settings.SharesViewModelTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.db.ScrobbleSyncWorkerTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.db.ListenHistorySeedTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.export.TrackFileExporterTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.playlistimport.*' \
  --tests 'com.lucasdss.ftpmusic.app.data.repository.PlaylistRepositoryTest' \
  --tests 'com.lucasdss.ftpmusic.app.party.*' \
  --tests 'com.lucasdss.ftpmusic.app.playback.BtRouteReassertTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.player.CastButtonStateTest' \
  --tests 'com.lucasdss.ftpmusic.app.playback.CastBehaviorMapCompletionTest' \
  --tests 'com.lucasdss.ftpmusic.app.playback.ContinuousPlay*' \
  --tests 'com.lucasdss.ftpmusic.app.playback.PlaybackManagerTest'
cd compose && ./gradlew :app:lintVitalRelease
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
# Optional sideload APK:
# cd compose && ./scripts/build-signed.sh
```

## Manual smoke

- Party: start → QR → End → **queue restored** from pre-party Room seed (not empty)
- Import: CSV + paste with commas in titles; open detail immediately — no wipe;
  pending promotes after metadata sync
- Cast: hidden on cellular; visible on Wi‑Fi; stays while casting after leaving LAN
- Share: Settings list shows RFC3339 expiry; delete refreshes
- Scrobble: offline listen → online drain
- Upgrade over 2.1.9: Room 71→73 without wipe; About shows `2.2.0 (38)`

HU checklist: [ANDROID_AUTO_HU_TESTER_CHECKLIST.md](ANDROID_AUTO_HU_TESTER_CHECKLIST.md)
