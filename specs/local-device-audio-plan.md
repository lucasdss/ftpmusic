# On-device audio — implementation plan

See [ADR-0180](../docs/adr/0180-local-device-audio-and-read-media.md) and
[local-device-audio-spec.md](local-device-audio-spec.md).

**Status:** Planning committed; implementation pending (separate round).

## Locked decisions

| Decision | Choice |
|----------|--------|
| Scope | MediaStore library + Open with (1C) |
| Play policy | Allow `READ_MEDIA_AUDIO` + legacy storage maxSdk 32 |
| Queue interrupt | Play-now PRIORITY + seek; resume prior CONTEXT (2B) |
| Cast / Auto | Phone-only; refuse / omit |
| Deep link | `library?tab=device` → `DEVICE` |

## Plan challenge

| Failure | Why | Mitigation |
|---------|-----|------------|
| WhatsApp URI dies after process death | Transient grant | Play immediately; drop unreadable `local:` on restore |
| Offline mode blocks local open | HTTP-only `OfflineAwareHttpDataSource` gates | `DefaultDataSource` routes content/file; HTTP keeps gates |
| Cast / align corrupts local rows | Subsonic URL rewrite + Cast converter | `local:` prefix; no `id=` query; Cast refuse; migrate bypass |

## Implementation order

### 0. Policy + ADR surface (code)

ADR-0180 + this plan/spec are already in-repo. Remaining policy code:

1. [`PlayRestrictedPermissions.kt`](../compose/app/src/main/java/com/lucasdss/ftpmusic/app/PlayRestrictedPermissions.kt) — remove `READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE` from `FORBIDDEN`; update KDoc.
2. [`AndroidManifest.xml`](../compose/app/src/main/AndroidManifest.xml) — declare those permissions (`READ_EXTERNAL_STORAGE` maxSdk 32).
3. [`PLAY_POLICY_2026_10_29_COMPLIANCE.md`](../docs/PLAY_POLICY_2026_10_29_COMPLIANCE.md) — All Files Access row: still no `MANAGE_EXTERNAL_STORAGE`; audio read intentional via ADR-0180.
4. [`PlayRestrictedPermissionsTest`](../compose/app/src/test/java/com/lucasdss/ftpmusic/app/PlayRestrictedPermissionsTest.kt) — extend allowed-permissions sample; keep All Files / contacts plants failing; assert audio-read pair not in `FORBIDDEN`.

### 1. Identity helpers

- New `LocalAudioIds` (`playback/` or `data/localaudio/`).
- Wire radio-like skips: `PlaybackResumptionMapper`, `MediaService`, `MediaSessionCallback`, `SubsonicMediaItemConverter`, `AutoBrowseIds`.
- Tests: `LocalAudioIdsTest`; resumption leaves content URIs unchanged; converter refuses local.

### 2. ExoPlayer scheme routing

- `MediaService` CacheDataSource upstream → `DefaultDataSource.Factory(context, OfflineAwareHttp…)`.
- Optional: non-http scheme bypass inside `OfflineAwareHttpDataSource`.
- Tests: HTTP still blocked offline; content/file opens while offline / unreachable.

### 3. `playLocal` (queue 2B)

- `PlaybackManager.playLocal(track, uri)` + `PlaybackViewModel` delegate.
- Non-empty Dual → PRIORITY insert + seek + play; idle → single CONTEXT.
- Cast refuse + toast; party block; FGS promote; no journal (like radio).
- Restore hygiene: drop unreadable `local:` rows.
- Tests (mirror `PlaybackManagerTest` / `PlaybackQueueMarketDriftTest` / coverage / journal):
  - idle starts `local:` item
  - interrupt preserves CONTEXT, seeks to PRIORITY insert
  - Cast refuse (no ClearAndPlay)
  - FGS promote; no journal; party blocked
  - ViewModel delegates
  - restore drops dead URI

### 4. Open with

- Manifest `ACTION_VIEW` / `SEND` audio filters (see spec MIME list).
- `MainActivity` `onCreate` + `onNewIntent` + `IncomingAudioIntentParser` (extract for JVM tests).
- `LocalAudioResolver` (MediaStore → MetadataRetriever → display name).
- Tests: resolver metadata; parser VIEW/SEND; optional manifest string scan for `ACTION_VIEW` + `audio/*`.

### 5. Library On this device

- `LibraryTab.DEVICE("On this device")`; deep link `device`.
- Permission UX (Bluetooth/notifications pattern).
- `LocalLibraryRepository` MediaStore query → `Track` + content URI.
- Wire play / play next / add to queue.
- Tests: cursor mapping; tab parse; permission-gate logic if extracted.

### 6. Cross-cutting checklist

| Surface | Behavior | Test hook |
|---------|----------|-----------|
| Cast + playLocal | Refuse | Market-drift style |
| Converter | No remote URL | Converter unit |
| Auto root | No device folder | Catalog children |
| Auto Play Next local | Skip | Callback |
| Offline + local | Opens | DataSource |
| Cellular LOCAL_ONLY + local | Opens | DataSource |

## Validation

From `compose/`:

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest --tests 'com.lucasdss.ftpmusic.app.PlayRestrictedPermissionsTest'
./gradlew :app:testDebugUnitTest --tests 'com.lucasdss.ftpmusic.app.playback.PlaybackManagerTest'
./gradlew :app:testDebugUnitTest --tests 'com.lucasdss.ftpmusic.app.playback.PlaybackQueueMarketDriftTest'
./gradlew :app:testDebugUnitTest --tests 'com.lucasdss.ftpmusic.app.playback.OfflineAwareDataSourceTest'
./gradlew :app:testDebugUnitTest --tests 'com.lucasdss.ftpmusic.app.playback.*Local*'
./gradlew :app:testDebugUnitTest --tests 'com.lucasdss.ftpmusic.app.data.localaudio.*'
```

Manual QA:

1. WhatsApp opus → Open with → FTP Music → play; queue resumes after.
2. Library → On this device → grant → browse → play / play next.
3. Airplane: device play OK; Subsonic blocked.
4. Cast: local refuse toast; Cast queue unchanged.
5. Kill app after Open-with transient URI → restore without crash.

## Expected file map

**New:** ADR-0180 (done), this plan/spec (done), `LocalAudioIds`, `LocalAudioResolver`,
`LocalLibraryRepository`, DEVICE tab UI, tests as above.

**Edit:** `PlayRestrictedPermissions*`, Play policy doc, `AndroidManifest`,
`MainActivity`, `MediaService`, optionally `OfflineAwareDataSource`,
`PlaybackManager` / `PlaybackViewModel`, resumption / Cast converter / Auto ids,
`LibraryScreen` / NavHost, queue restore path.
