# Play release 2.7.0

**versionCode:** 47 · **versionName:** 2.7.0 · **Room:** 74

Ship signed AAB to **Closed Testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Minor after 2.6.0: library upload pairing from Settings, session capability
negotiation (hide upload / party chrome when the sidecar lacks them), and
soft-ended party restore cleanup (410 Gone).

## Play Console (“What’s new”)

Paste into the release notes field. 500-character limit. English only; the
app has no other store locale.

```
• Settings can start a short pairing code so a browser uploads into your private library without saving your Navidrome password on the page.
• Library Upload and Party only appear when your music gateway supports them. About shows sidecar version and capabilities for support.
• Soft-ended parties clear saved seat state on restore so the app does not keep retrying a finished session.
```

## Why this release

Everything in [PLAY_RELEASE_2_6_0.md](PLAY_RELEASE_2_6_0.md), plus:

- Library upload: phone Settings starts an 8-character pairing code; `/library`
  redeems into an HttpOnly `libraryToken` (ADR-0193). List / revoke / Stop all
  on both phone and page.
- Capability negotiation: `GET /rest/ext/party/health` advertises
  `capabilities[]` (`party`, `party.listen_along`, `library.upload`,
  `library.pair`). Settings and Start Party gate on the probe; ND-only bases
  hide upload.
- Soft-ended parties: session GET `410` maps to Gone and clears persisted party
  credentials (same as 401/403/404).
- Review hardening before this cut: redeem rate limit uses the proxy-appended
  IP hop; pairing code UI clears after revoke; library SPA sign-out and 429
  copy; Kick/End return 410 when the party already ended; party create limit
  is HTTP 409.

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.6.0 | 46 | 74 | **47 / Room 74** |
| Play / local 2.5.2 | 45 | 73 | **47 / Room 74** |
| Play / local 2.5.1 | 44 | 73 | **47 / Room 74** |
| Play / local 2.5.0 | 43 | 73 | **47 / Room 74** |
| Play / local 2.4.0 | 42 | 73 | **47 / Room 74** |
| Fresh install | — | — | **47 / Room 74** |

No new Room migrations in this cut (still 74). **No** `fallbackToDestructiveMigration`.

**Deploy note:** Ship matching `ftpmusic-session` image with the Android cut.
Pin the sidecar built from the same monorepo revision as this AAB. Android Start
Party fails closed unless `GET /rest/ext/party/health` returns
`protocolVersion >= 2`. This cut also needs the sidecar that emits
`capabilities` and serves `/library` pairing when `MUSIC_UPLOAD_ROOT` is set.

## Pre-upload gates

```bash
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.party.*' \
  --tests 'com.lucasdss.ftpmusic.app.ui.settings.LibraryUploadViewModelTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.library.*'
cd ftpmusic-session && go test ./internal/httpserver/ ./internal/party/ ./internal/kv/
cd ftpmusic-session/web/library && npm test -- --run
cd ftpmusic-session/web/party && npm test -- --run
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

## Manual smoke (Closed Testing)

- Upgrade over 2.6.0: About shows `2.7.0 (47)`; Room stays 74
- Settings → Library Upload appears only when health lists `library.upload`
- Start code → open `/library` → redeem → upload → revoke / Sign out
- ND-only base URL: Library Upload row hidden; Party unavailable
- Soft-ended party: restore clears seat instead of looping retries
