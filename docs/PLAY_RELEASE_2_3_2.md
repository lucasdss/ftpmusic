# Play release 2.3.2

**versionCode:** 41 · **versionName:** 2.3.2 · **Room:** 73

Ship signed AAB to **Closed Testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Post-2.3.1 correctness cut: party process-death rebind, host∩SSE applyMutex,
heartbeat 409 re-register, `queuedBy` parse, durable party creds.

## Why this release

Everything in [PLAY_RELEASE_2_3_1.md](PLAY_RELEASE_2_3_1.md), plus:

- Host party credentials survive process death (SecureStorage) with stable
  playback-node `deviceId`; cold-start rebinds or clears orphans
- Host-immediate CAS apply serialized with SSE apply (off-Main mutex, latest-wins)
- Heartbeat **409** re-registers the playback node instead of silent soft-fail
- Android parses wire `queuedBy` on party queue entries (SPA attribution parity)
- Server credential change ends any live/persisted party

See [POST_2_3_1_RELEASE_REVIEW_BEHAVIOR_REPORT.md](POST_2_3_1_RELEASE_REVIEW_BEHAVIOR_REPORT.md).

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.3.1 | 40 | 73 | **41 / Room 73** |
| Play / local 2.3.0 | 39 | 73 | **41 / Room 73** |
| Play / local 2.2.0 | 38 | 73 | **41 / Room 73** |
| Fresh install | — | — | **41 / Room 73** |

No new Room migrations in this cut (still 73). **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut
(compact `queue_add` index is a monorepo protocol assumption). Pin the sidecar
built from the same monorepo revision as this AAB. Android Start Party also
fails closed unless `GET /rest/ext/party/health` returns `protocolVersion >= 2`.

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

## Manual smoke (Closed Testing)

- Mode B suggest album → Play next / Play now: tracks in album order after current
- Force-stop app while hosting party → reopen: party rebinds (join code / fence active) or clears cleanly if session expired
- Host pause/skip during SPA queue spam: no Cast JumpTo blip / NP still ≤~300ms
- Change server URL/password in Settings while party was active: party ends
- Upgrade over 2.3.1: Room stays 73; About shows `2.3.2 (41)`
