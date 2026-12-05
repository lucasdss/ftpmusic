# Play release 2.5.2

**versionCode:** 45 · **versionName:** 2.5.2 · **Room:** 73

Ship signed AAB to **Closed Testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Patch after 2.5.1: Cast Dual disconnect handoff, party/sync/offline P0 gaps,
and post-review hardening (party+Cast CAS, cellular LOCAL_ONLY skip, CORP path
scoping).

## Why this release

Everything in [PLAY_RELEASE_2_5_1.md](PLAY_RELEASE_2_5_1.md), plus:

- Cast→local handoff: Dual SoT snapshot before stop; party CAS pause on
  disconnect; session-drop snaps before MediaQueue teardown
- Party AUTO advance uses Dual-mapped index (not Cast window); JumpTo carries
  destination position; cross-item MediaSession seek CAS-es
- Cellular LOCAL_ONLY error skip uses `isBtPlaybackNetworkBlocked` (cached jump)
- Sync cancel after catalog mutation stamps ERROR + skips cooldown; library
  browse cancels in-flight Wi-Fi fetches on hard-local flip
- Session CORP: media path match is `/rest/` segment-scoped (no `/party/getcoverart`
  document-header strip); listen-along host-offline grace ticks on the 1s clock

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.5.1 | 44 | 73 | **45 / Room 73** |
| Play / local 2.5.0 | 43 | 73 | **45 / Room 73** |
| Play / local 2.4.0 | 42 | 73 | **45 / Room 73** |
| Fresh install | — | — | **45 / Room 73** |

No new Room migrations in this cut (still 73). **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut.
Pin the sidecar built from the same monorepo revision as this AAB. Android Start
Party fails closed unless `GET /rest/ext/party/health` returns
`protocolVersion >= 2`.

## Pre-upload gates

```bash
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.playback.*' \
  --tests 'com.lucasdss.ftpmusic.app.party.*'
cd ftpmusic-session && go test ./internal/httpserver/ ./internal/party/
cd ftpmusic-session/web/party && npm test -- --run
make bundle-release
./compose/scripts/build-signed.sh
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
# APK: compose/app/build/outputs/apk/release/app-release.apk
```

## Manual smoke (Closed Testing)

- Upgrade over 2.5.1: Room stays 73; About shows `2.5.2 (45)`
- Cast disconnect mid-queue (party live): phone paused, session paused, Play
  resumes same Dual seat
- Cellular LOCAL_ONLY: poison span jumps to next cached track
- Party Cast JumpTo / guest skip: one JumpTo with correct entry
