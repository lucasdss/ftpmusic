# Play release 2.4.0

**versionCode:** 42 · **versionName:** 2.4.0 · **Room:** 73

Ship signed AAB to **Closed Testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Feature cut after 2.3.2: SAF + automatic backup, party guest/lifetime caps,
shared-speaker guest seek, player chrome/haptics, Mix/collection heroes,
CORS/security headers, idle `/party/` shell.

## Why this release

Everything in [PLAY_RELEASE_2_3_2.md](PLAY_RELEASE_2_3_2.md), plus:

- Config backup: SAF zip export/restore, charging+idle automatic copies
  (ADR-0182 / ADR-0185); `filesDir/backups/` excluded from fullBackupContent
- Party: per-party and global guest caps, hard party lifetime, shared-speaker
  guest seek ACL, host playback sync freshness, local multi-move queue apply
- Player: seek styles / Now Playing chrome prefs, system touch feedback,
  predictive-back dismiss polish
- Home / library: Tuned In scroll hitch fix, Mix and collection full-bleed heroes
- Session gateway: security headers, CORS `Vary: Origin`, bare `/party/` idle
  shell, protocol gate remains `protocolVersion >= 2`
- Release hardening: join 403 no longer mis-opens PIN UI on party/server full;
  global guest cap ignores ended sessions; SSE `applySession` publishes
  `lastSession` after Dual apply; Android settle window aligned to Go 3s seek
  guard; unique manual export timestamps

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.3.2 | 41 | 73 | **42 / Room 73** |
| Play / local 2.3.1 | 40 | 73 | **42 / Room 73** |
| Play / local 2.3.0 | 39 | 73 | **42 / Room 73** |
| Play / local 2.2.0 | 38 | 73 | **42 / Room 73** |
| Fresh install | — | — | **42 / Room 73** |

No new Room migrations in this cut (still 73). **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut.
Pin the sidecar built from the same monorepo revision as this AAB (guest caps,
seek ACL, heartbeat seek guard, CORS/security headers). Android Start Party
fails closed unless `GET /rest/ext/party/health` returns `protocolVersion >= 2`.

## Accepted residual risks

- Automatic backup hard failures return WorkManager success and retry next
  period (ADR-0185) — not mid-period backoff
- Cast multi-item reorder still full ClearAndPlay (local Exo uses multi-move)
- Device-loop heartbeat integration tests still thin (server + policy unit tests cover seek guard)

## Pre-upload gates

```bash
cd compose && ./gradlew :app:assembleDebug
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.party.*' \
  --tests 'com.lucasdss.ftpmusic.app.data.backup.*' \
  --tests 'com.lucasdss.ftpmusic.app.ui.player.PartyModeConfirmSelectionTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.player.PartyModeChromeTest'
cd ftpmusic-session && go test ./internal/party/ ./internal/kv/ ./internal/httpserver/
cd ftpmusic-session/web/party && npm test -- --run
cd compose && ./gradlew :app:detekt :app:lintVitalRelease
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
# Note: full `make quality` (ktlintCheck) is red on main for pre-existing test
# style debt unrelated to this cut; ship gate is detekt + lintVitalRelease.
```

## Manual smoke (Closed Testing)

- Upgrade over 2.3.2: Room stays 73; About shows `2.4.0 (42)`
- Force-stop while hosting party → reopen: rebind or clear if expired
- Guest seek on shared speaker (host + SPA); join when party/server full shows
  error text **without** PIN field
- Backup: manual export twice same day (distinct names); enable scheduled
  backup; restore cold start + download heal
- Cast host: reorder 3+ tracks (expect hiccup; no wrong track)
- Mix / album / playlist detail heroes and Tuned In scroll on low-RAM device
