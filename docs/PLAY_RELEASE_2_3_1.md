# Play release 2.3.1

**versionCode:** 40 · **versionName:** 2.3.1 · **Room:** 73

Ship signed AAB to **internal testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Post-2.3.0 correctness cut: PRIORITY FIFO + compact `queue_add` index,
host-immediate Dual queue apply, Mode B mini CSS, Search History flatten,
SSE same-rev ignore, Start contrast, stdlib h2c.

## Why this release

Everything in [PLAY_RELEASE_2_3_0.md](PLAY_RELEASE_2_3_0.md), plus:

- Party PRIORITY inserts stack FIFO after the current track (album play next/now order)
- Compact SSE `queue_add` carries insert `index` (SPA + Android apply mid-queue)
- Host-immediate CAS applies Dual queue when Mode B resolve mutates queue
- Mode B SPA mini-player no longer inherits Now-pane card layout
- Search drill-in History flattens on query reset (no orphaned Back)
- Mutator SSE echo ignored when `revision <= local` (no GET storm)
- Party Start button uses white-on-green for WCAG contrast
- Gateway h2c via Go 1.27 `Protocols` API

See [POST_2_3_0_RELEASE_REVIEW_BEHAVIOR_REPORT.md](POST_2_3_0_RELEASE_REVIEW_BEHAVIOR_REPORT.md).

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.3.0 | 39 | 73 | **40 / Room 73** |
| Play / local 2.2.0 | 38 | 73 | **40 / Room 73** |
| Fresh install | — | — | **40 / Room 73** |

No new Room migrations in this cut (still 73). **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut (compact `queue_add` index is a monorepo protocol assumption).

## Pre-upload gates

```bash
cd compose && ./gradlew :app:assembleDebug
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.party.*' \
  --tests 'com.lucasdss.ftpmusic.app.ui.player.PartyModeConfirmSelectionTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.player.PartyModeChromeTest'
cd ftpmusic-session && go test ./internal/party/ ./internal/sse/ ./internal/httpserver/
cd ftpmusic-session/web/party && npm test -- --run
cd compose && ./gradlew :app:lintVitalRelease
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

## Manual smoke

- Mode B suggest album → Play next / Play now: tracks in album order after current
- Mode A guest Play next album: same order; second guest Join matches without refresh
- Mode B mini-player full-bleed above bottom nav (not a padded card)
- Search: artist → album → new query → one Back leaves party
- Party Start button readable (white on green)
- Upgrade over 2.3.0: Room stays 73; About shows `2.3.1 (40)`
