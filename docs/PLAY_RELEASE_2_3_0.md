# Play release 2.3.0

**versionCode:** 39 · **versionName:** 2.3.0 · **Room:** 73

Ship signed AAB to **internal testing** first, then promote when green.
Build locally; upload in Play Console (no CI upload).

Post-2.2.0 feature + correctness cut: Listen Along, Mode B suggest-to-play,
playlist visibility toggle, Party transport/CAS hardening, ADR-0173 UX follow-ups,
plus ship-blocker fixes from the post-2.2.0 deep review.

## Why this release

Everything in [PLAY_RELEASE_2_2_0.md](PLAY_RELEASE_2_2_0.md), plus:

- Party **Listen Along** mode (browser guests stream with host SoT)
- Mode B **suggest-to-play** with host decide UI + banner badge queue
- Confirm before ending Party
- Playlist owners can toggle **public/private** (ADR-0175)
- Party queue/AUTO CAS / NP controls / SPA progress polish
- ADR-0173 UI consistency P0/P1 + deferred follow-ups
- Review fixes: stale host CAS drop, suggestion resolve restore, visibility
  meta pending-aware refresh, album empty Retry, artist queued badge clear,
  media-button play/pause CAS, guest move ACL 403

See [POST_2_2_0_RELEASE_REVIEW_BEHAVIOR_REPORT.md](POST_2_2_0_RELEASE_REVIEW_BEHAVIOR_REPORT.md).

## Upgrade paths (do not wipe)

| From | App | Room | To |
|------|-----|------|-----|
| Play / local 2.2.0 | 38 | 73 | **39 / Room 73** |
| Play / local 2.1.9 | 37 | 71 | **39 / Room 73** |
| Fresh install | — | — | **39 / Room 73** |

No new Room migrations in this cut (still 73). **No** `fallbackToDestructiveMigration`.

## Pre-upload gates

```bash
cd compose && ./gradlew :app:assembleDebug
cd compose && ./gradlew :app:testDebugUnitTest \
  --tests 'com.lucasdss.ftpmusic.app.party.*' \
  --tests 'com.lucasdss.ftpmusic.app.ui.playlist.PlaylistDetailViewModelTest' \
  --tests 'com.lucasdss.ftpmusic.app.ui.artist.ArtistDetailViewModelTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.repository.PlaylistRepositoryTest' \
  --tests 'com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorkerTest'
cd ftpmusic-session && go test ./internal/party/
cd ftpmusic-session/web/party && npm test -- --run
cd compose && ./gradlew :app:lintVitalRelease
make bundle-release
# AAB: compose/app/build/outputs/bundle/release/app-release.aab
```

## Manual smoke

- Party Mode A: start → QR → End (confirm) → queue restored
- Party Mode B Listen Along: create with Listen Along → guest join → stream plays; Mode A guest stream still 403
- Mode B suggest: guest suggest → host banner badge → Play now / Add / Decline; failed resolve keeps inbox item
- Playlist detail (owner): toggle Public/Private; pending flush; share still requires public
- Album empty load error shows Retry
- Artist download badge clears after download completes
- Headset play/pause while Party live routes through CAS
- Upgrade over 2.2.0: Room stays 73; About shows `2.3.0 (39)`
