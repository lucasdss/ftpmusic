# Play release 2.5.1

**versionCode:** 44 · **versionName:** 2.5.1 · **Room:** 73

Ship signed AAB to **Closed Testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Patch after 2.5.0: Start Party mode picker readability — larger type and
horizontal presence (wide dialog + 5:4 art).

## Why this release

Everything in [PLAY_RELEASE_2_5_0.md](PLAY_RELEASE_2_5_0.md), plus:

- Start Party confirm: labels/hint ~1.5× larger; dialog ~94% window width
  (`usePlatformDefaultWidth = false`); mode art uses width-driven **5:4**
  aspect instead of tall fixed-height towers

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.5.0 | 43 | 73 | **44 / Room 73** |
| Play / local 2.4.0 | 42 | 73 | **44 / Room 73** |
| Play / local 2.3.2 | 41 | 73 | **44 / Room 73** |
| Fresh install | — | — | **44 / Room 73** |

No new Room migrations in this cut (still 73). **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut.
Pin the sidecar built from the same monorepo revision as this AAB. Android Start
Party fails closed unless `GET /rest/ext/party/health` returns
`protocolVersion >= 2`.

## Pre-upload gates

```bash
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.ui.player.PartyModeConfirmSelectionTest'
cd compose && ./gradlew :app:detekt :app:lintVitalRelease
make bundle-release
./compose/scripts/build-signed.sh
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
# APK: compose/app/build/outputs/apk/release/app-release.apk
```

## Manual smoke (Closed Testing)

- Upgrade over 2.5.0: Room stays 73; About shows `2.5.1 (44)`
- Start Party: mode cards wide and readable; select-then-Start; Cancel dismisses
