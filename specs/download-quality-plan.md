# Plan: Download quality control

Spec: [download-quality-spec.md](download-quality-spec.md) (settled, Q1–Q7).
Scope: Compose app only (`compose/`) against Navidrome/Subsonic. No new Platform
skills are required (no Cast, Navigation, adaptive layout or edge-to-edge
changes; `testing-setup` is optional — the plan uses the existing JUnit/Robolectric
harnesses).

Uno-reverse pass applied: the first draft (11 steps, `DownloadQualityPreference`,
`DownloadUrlPolicy`, `StreamCacheRecorder`, `forceRedownload` flag,
`watchRequestedQualities` DAO watch, `AudioFormat` file, `downloadRowMeta`
helper, duplicate migration/Compose tests) was red-teamed and collapsed to the
primitives below. Every cut is recorded in "Uno-reverse cuts applied" at the
end.

## Steps

1. **Spec + ADR.** Spec is settled. Add `docs/adr/0197-download-quality.md`
   (next free number after 0196) recording: global quality ceiling, columns
   `tracks.download_quality` / `tracks.cached_format` /
   `cache_queue_items.requested_quality`, promote-vs-refetch rule, and that
   stream auto-cache is not recorded (unknown → re-fetch for Original, promote
   for High/Standard/Saver).

2. **Preference model.**
   - `data/security/SecureStorage.kt`: `const val KEY_DOWNLOAD_QUALITY = "download_quality"`.
   - New `data/cache/DownloadQuality.kt`:
     ```kotlin
     enum class DownloadQuality(
         val key: String,
         @StringRes val labelRes: Int,
         @StringRes val hintRes: Int,
         val rank: Int,          // ORIGINAL 4 > HIGH 3 > STANDARD 2 > SAVER 1
         val maxBitRate: Int?,   // null = Original → omit param
     ) {
         ORIGINAL("original", ..., rank = 4, maxBitRate = null),
         HIGH("high", ..., rank = 3, maxBitRate = 320),
         STANDARD("standard", ..., rank = 2, maxBitRate = 160),
         SAVER("saver", ..., rank = 1, maxBitRate = 96);

         companion object {
             val DEFAULT = ORIGINAL
             fun fromKey(key: String?): DownloadQuality = fromKeyOrNull(key) ?: DEFAULT
             fun fromKeyOrNull(key: String?): DownloadQuality? = entries.firstOrNull { it.key == key }
         }
     }
     ```
     The stream baseline is `DownloadQuality.HIGH` (320) — no extra `STREAM_*`
     constants; `HIGH.key` is the literal. No `format` field (no codec selector,
     no `format` query param).
   - `data/backup/BackupKeys.kt`: add `KEY_DOWNLOAD_QUALITY` to `PREF_KEYS`
     (`BackupKeysExhaustiveTest` enforces the reflection rule). Restore reads
     via `fromKey`, so an unknown value falls back to `ORIGINAL`
     (`ConfigBackupRestoreRoundTripTest`).
   - No singleton `StateFlow`. Every caller that needs the current level reads
     `DownloadQuality.fromKey(storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY))`
     (`Store` is a plain synchronous map lookup; no suspension, no cache to
     invalidate on config restore). `DownloadManager` gets `SecureStorage` as
     a constructor dependency for this (one new arg, update its 11 test
     construction sites with `mockk(relaxed = true)`).

3. **URL builder + call-site routing.**
   - `SubsonicAuthHelper.buildStreamUrl(..., maxBitRate: Int? = 320, format: String? = null)`:
     emit `&maxBitRate=$it` only when non-null:
     ```kotlin
     val bitRatePart = maxBitRate?.let { "&maxBitRate=$it" }.orEmpty()
     return "$serverUrl/rest/stream?id=$trackId&$params$bitRatePart$formatPart"
     ```
     Default callers (streaming, prefetch, warm-up) remain byte-identical.
     `buildStreamUrlStable` unchanged. No new `DownloadUrlPolicy` class — the
     existing `@Singleton SubsonicAuthHelper` is already the URL builder.
   - Explicit-download call sites pass
     `maxBitRate = DownloadQuality.fromKey(storage.get(KEY_DOWNLOAD_QUALITY)).maxBitRate`
     and `requestedQuality` into `DownloadManager` (Step 5). Everything else
     stays stream default 320:

     | File:line | Path | Change |
     |---|---|---|
     | `ui/album/AlbumDetailViewModel.kt:428-429` | cache warm-up pri 2 | stays stream |
     | `ui/album/AlbumDetailViewModel.kt:471-476` | user download | `requestDownload(...)` (promote helper + `enqueue` collapsed) |
     | `ui/artist/ArtistDetailViewModel.kt:776-782` | user download | `requestDownload` |
     | `ui/playlist/PlaylistDetailViewModel.kt:396-397, 613-614, 673-674` | playlist auto-download / sync | `requestDownload` |
     | `ui/playlist/PlaylistDetailViewModel.kt:808-813` | user download | `requestDownload` |
     | `data/repository/PlaylistRepository.kt:160-165, 181-186` | auto-download; `auth = SubsonicAuthHelper()` local instance | `requestDownload` with quality |
     | `ui/library/LibraryViewModel.kt:1676-1678` | download | `requestDownload` |
     | `ui/library/LibraryViewModel.kt:2827` | raw `baseUrl + "/rest/stream?id=" + t.id` | **fix**: authenticated `requestDownload` (today unauthenticated → 401) with download URL |
     | `ui/library/MixDetailScreen.kt:1005-1006, 1027-1030` | mix download | `requestDownload` |
     | `playback/PlaybackViewModel.kt:349-351` | download track | `requestDownload`; existing `alreadyPinned` pre-check stays |
     | `data/cache/MixCacheCoordinator.kt:140-142` | pri 2 warm-up | stays stream |
     | `playback/PlaybackManager.kt:2106` | play-queue prefetch `isDownload=false` | stays stream |
     | `playback/PlaybackViewModel.kt:903-905, 1169-1170` | play/queue stream URLs | stays stream |
     | `data/backup/ConfigRestoreService.kt:182-183` | post-restore heal | `requestDownload` with quality |
     | `playback/PlaybackViewModel.saveTrackToDownloads` / `exportTrackFile` (ADR-0170, system export) | out of scope — keeps stream URL |

4. **Database (v77).**
   - `Entities.kt`: `TrackEntity` +
     `@ColumnInfo(name = "download_quality") val downloadQuality: String? = null`,
     `@ColumnInfo(name = "cached_format") val cachedFormat: String? = null`.
     `CacheQueueItemEntity` +
     `@ColumnInfo(name = "requested_quality") val requestedQuality: String? = null`.
   - `AppDatabase.kt`: `version = 77`, `VERSION = 77`,
     ```kotlin
     val MIGRATION_76_77 = object : Migration(76, 77) {
         override fun migrate(db: SupportSQLiteDatabase) {
             db.execSQL("ALTER TABLE tracks ADD COLUMN download_quality TEXT")
             db.execSQL("ALTER TABLE tracks ADD COLUMN cached_format TEXT")
             db.execSQL("ALTER TABLE cache_queue_items ADD COLUMN requested_quality TEXT")
         }
     }
     val ALL_MIGRATIONS_77 = ALL_MIGRATIONS_76 + MIGRATION_76_77
     ```
     `di/DatabaseModule.kt`: `.addMigrations(*AppDatabase.ALL_MIGRATIONS_77)`.
     Export `77.json` (`AppDatabaseVersionSyncTest` requires highest schema
     matches `VERSION`). No backfill — legacy rows null.
   - `Daos.kt`:
     - `markCachedAsDownload(trackId, path, size, cachedAt, cachedFormat, downloadQuality)` —
       sets both new columns.
     - `markCachedAsAuto(trackId, path, size, cachedAt, cachedFormat, downloadQuality)` —
       `cached_format = CASE WHEN is_downloaded = 1 THEN cached_format ELSE :cachedFormat END`
       and
       `download_quality = CASE WHEN is_downloaded = 1 THEN download_quality ELSE :downloadQuality END`.
       Important: in `writeCachedTrackFromFileDetailed` `markDownloaded(trackId)`
       already runs *before* this UPDATE on the download path, so the `is_downloaded = 1`
       branch is the one taken when the existing row is an explicit download.
       Net effect: a prefetch/auto-cache write (`isDownload=false`) on a row that
       is already a download (including a just-written one) leaves that row's
       `download_quality` and `cached_format` untouched instead of downgrading
       them to `high`/new codec. For a fresh auto-cache row (`is_downloaded = 0`)
       the `ELSE` branch records `cached_format` + `download_quality`.
     - `promoteAutoCacheToDownload(trackId, level)`:
       `SET is_downloaded = 1, is_auto_cached = 0, download_quality = COALESCE(download_quality, :level)`
       (keeps the recorded span level if present).
     - `clearCacheState`, `clearAutoCacheState`, `clearDownloadState`,
       `clearStaleCachePath`, `markDownloadIntent` also null `download_quality`
       and `cached_format` (next write repopulates).
     - `populateGenresFromCachedGenreSongs` and `populateAllTrackGenres`
       (`INSERT OR REPLACE`, column list + SELECT from `t.*`): add
       `download_quality, cached_format` and `t.download_quality, t.cached_format`
       to both — otherwise the replace resets them to null.
     - `CacheQueueDao`: **one** reset query for the re-download path
       ```kotlin
       @Query("UPDATE cache_queue_items SET status = 'pending', retry_count = 0, " +
           "priority = :priority, is_download = 1, requested_quality = :quality, " +
           "remote_url = :url, created_at = :now WHERE id = :id")
       suspend fun resetForDownload(id: Int, priority: Int, quality: String, url: String, now: Long)
       ```
       plus `updateRequestedQuality(id, quality)` (used when a pending row's
       download level changes) and `getByTrackIds(ids): List<CacheQueueItemEntity>`
       (one-shot for the Downloads queued subtitle). Reuse existing
       `watchByTrackIds` / `watchByTrackId`; no new watch method.

5. **Write path + promote/refetch primitive.**
   - `CacheService.writeCachedTrackFromFileDetailed(trackId, sourceFile, isDownload, contentType: String? = null, requestedQuality: String? = null)`:
     - `cachedFormat = AudioCacheValidation.codecOf(sourceFile)` — add
       `codecOf(file: File): String?` to the existing `AudioCacheValidation`
       object reading the header via the existing magic check:
       `ID3`/MPEG sync → `"MP3"`, `fLaC` → `"FLAC"`, `OggS` → `"OGG"`,
       `ftyp` → `"M4A"`, `RIFF`+`WAVE` → `"WAV"`, `FORM` → `"AIFF"`,
       `wvpk` → `"WV"`, else `null`. (Header inspection is more accurate than
       Content-Type and needs no `AudioFormat` file; fold its tests into
       `AudioCacheValidationTest`.)
     - `downloadQuality = requestedQuality ?: if (isDownload) DownloadQuality.fromKey(storage.get(KEY_DOWNLOAD_QUALITY)).key else DownloadQuality.HIGH.key`.
       `CacheService` has no `SecureStorage` today (ctor is `trackDao, waveformRepo, cacheDir, audioCache, evictor`) — add one `SecureStorage` constructor arg and update every test builder that constructs it (`CacheServiceTest`, `CacheServiceBranchTest`, `CacheServiceMockTest`, `CacheServiceIntegrationTest`, `DownloadsViewModelTest`, `ProxyCacheTest`, `OfflineCachePlaybackStack`) with `mockk(relaxed = true)`. For stream auto-cache the recorded level is `HIGH` (320).
     - `writeCachedTrackFromFile` wrapper keeps defaults.
     - **No `StreamCacheRecorder`.** Streaming writes go through ExoPlayer
       `CacheDataSink` (`MediaService.kt:2612-2621`) and never touch Room —
       leave that boundary intact. Consequence matches spec: stream-only spans
       have `download_quality = null` → `requestDownload` treats unknown as
       stream baseline: `HIGH/STANDARD/SAVER` promote (a 320 span satisfies the
       ceiling), `ORIGINAL` re-fetches (spec §2.5). Legacy rows show size only
       until re-downloaded. This is the spec's own "unknown → re-fetch when
       requested level is not stream default" rule.
   - `DownloadManager.downloadItem`: pass `contentType` and
     `item.requestedQuality ?: DownloadQuality.fromKey(storage.get(KEY_DOWNLOAD_QUALITY)).key`
     into `writeCachedTrackFromFileDetailed`. (When the row is a
     `isDownload=false` prefetch, pass `DownloadQuality.HIGH.key` — the queue
     param carries that.)
   - **Single promote/refetch primitive** `DownloadManager.requestDownload(trackId, url, quality: DownloadQuality = current())`:
     - completed download (`track.isDownloaded` && playable) → no-op
       (`metric=download_promote result=already`);
     - completed auto-cache (`track.isAutoCached` && playable):
       `stored = track.downloadQuality?.let(DownloadQuality::fromKeyOrNull)`;
       `stored == null || stored.rank >= quality.rank` → `cacheService.promoteToDownload(trackId, level = quality.key)` +
       `cacheQueueDao.markAsDownload` (existing row) — no re-fetch;
       else enqueue re-fetch at priority 1 with `isDownload = true`,
       `requestedQuality = quality.key`, new URL. Log
       `metric=download_promote trackId=$trackId stored=${stored?.key ?: "unknown"} requested=${quality.key} result=promoted|refetch`.
     - otherwise → `enqueue(trackId, url, priority = 1, isDownload = true, requestedQuality = quality.key)`.
     - `enqueue` gains **one** optional param
       `requestedQuality: String? = null` (defaults: for `isDownload` the
       current setting key, else `HIGH.key`); it is written into
       `CacheQueueItemEntity.requestedQuality` on insert; on the `requeued` /
       `retry_user` paths it is set to the new request's quality when the new
       request is different (via `updateRequestedQuality`). The existing
       `already_download` / `promoted` / `cached_skip_upgrade` / terminal
       branches keep their semantics (the promote branch passes the requested
       level through `promoteToDownload`).
     - All six caller-side `cacheService.promoteToDownload(...)` blocks in
       `AlbumDetailViewModel`, `ArtistDetailViewModel`, `PlaylistDetailViewModel`,
       `MixDetailScreen` (two), `PlaybackViewModel` are replaced with
       `requestDownload`; grep gate: no `promoteToDownload` under `ui/` or
       `playback/` except `CacheService` internals.
     - `CacheService.promoteToDownload(trackId, level: String? = null)`:
       forward `level` to `promoteAutoCacheToDownload`; keep pin/metadata
       logic unchanged.

6. **Re-download existing downloads (Q2).**
   - `DownloadManager.redownloadAll(ids: List<String>, quality: DownloadQuality)`:
     needs server creds → `SecureStorage` (already added in Step 2) +
     `SubsonicAuthHelper` (one new ctor arg) — build URL with
     `maxBitRate = quality.maxBitRate`, call
     `redownload(id, url, quality)`:
     - `row = cacheQueueDao.getByTrackId(id)`; if present
       `cacheQueueDao.resetForDownload(row.id, 1, quality.key, url, now)` else
       `insertIgnore(CacheQueueItemEntity(trackId=id, remoteUrl=url, priority=1, isDownload=true, requestedQuality=quality.key))`;
     - `signalWork()`; **never touch `tracks`** — old file stays playable until
       the worker's `importIntoCache` succeeds (it probes the stream lock; a
       playing span returns `LOCKED`/`BUSY` → `handleRetry`, old span
       untouched; failed downloads delete tmp only);
     - `DiagnosticLog.d("ftpmusic-download", "metric=download_redownload trackId=$id requested=${quality.key}")`
       at start (and `started=<n>` once per batch).
   - `SettingsViewModel.setDownloadQuality(quality)`:
     - `if (!persist(SecureStorage.KEY_DOWNLOAD_QUALITY, quality.key)) return`
       (existing fail-closed toast; state unchanged);
     - `_state.value = _state.value.copy(downloadQuality = quality)`;
     - `val count = trackDao.getDownloadedCount()`; if `count > 0` set
       `_downloadQualityPrompt.value = DownloadQualityPrompt(quality, count)`
       else no prompt.
     - `confirmRedownload()` (collects `trackDao.getDownloadedTrackIds()`,
       calls `downloadManager.redownloadAll(ids, prompt.quality)`, clears
       prompt); `dismissRedownload()` clears prompt only.
     - `SettingsViewModel` gains **one** constructor arg (`downloadManager`,
       already imported); update `SettingsViewModelTest` (`createViewModel` +
       one direct constructor at ~1214) and `AppUpdateSettingsViewModelTest`
       (`createViewModel`) with `mockk(relaxed = true)`.
     - `SettingsUiState` gains `downloadQuality: DownloadQuality = DEFAULT`,
       seeded in `init` from `storage.get(KEY_DOWNLOAD_QUALITY)`.
   - Prompt UI in `StorageSettingsScreen`: `ConfirmationSheet` (existing
     component at `components/SettingsComponents.kt:488`) with
     title `settings_download_quality_redownload_title`,
     message formatted with label + count, `confirmLabel = "Re-download <N>"`
     → `viewModel.confirmRedownload()`, dismiss `onDismiss` →
     `viewModel.dismissRedownload()` (Keep existing).

7. **Metrics (DiagnosticLog, tag `ftpmusic-download`; spec §2.7).**
   - `downloadItem` success: replace
     `worker completed trackId=... bytes=... priority=...` with
     `metric=download_completed trackId=<id> requested=<level> stored=<format|unknown> bytes=<n> durationMs=<now - item.createdAt> path=<download|refetch|redownload>`.
     `path`: read `trackDao.getTrack(trackId)` **once at the start of
     `downloadItem`** (before the write) and call a pure helper
     `internal fun classifyDownloadPath(isDownload: Boolean, wasDownloaded: Boolean, wasAutoCached: Boolean)`:
     - `redownload` — `isDownload && wasDownloaded` (replacing a completed download);
     - `refetch` — `isDownload && !wasDownloaded && wasAutoCached` (replacing an auto-cache span);
     - `download` — otherwise.
     No extra marker column; the pre-write row state is sufficient. `durationMs`
     = `now - item.createdAt` (both downloads and redownloads create fresh rows;
     a requeued failed item keeps its original `created_at`, acceptable for a
     best-effort metric).
   - `failTerminal`: extend
     `worker terminal trackId=... priority=... reason=content_type` with
     `requested=<item.requestedQuality ?: "unknown"> path=<...>`.
   - `handleRetry` exhaustion: extend
     `worker terminal ... reason=retry_exhausted` with `requested=` / `path=`.
   - `download_promote` (Step 5) and `download_redownload` (Step 6) lines
     complete the spec §2.7 set: promote, completed, terminal, redownload.
   - Only ids/counts/levels/formats; no URLs/titles (assert in test).

8. **UI.**
   - `res/values/strings_settings.xml`: `settings_download_quality`,
     `settings_download_quality_original|high|standard|saver`,
     `…_original_hint|high_hint|standard_hint|saver_hint`,
     `settings_download_quality_redownload_title|_msg|_redownload|_keep`.
   - `StorageSettingsScreen`: new section label `settings_download_quality` +
     `SectionCard { SectionRow(label = "Download quality", value = state.downloadQuality.label) }`
     clickable, `testTag("settings_download_quality")`; opens a
     `ModalBottomSheet` radio list (existing pattern in settings screens — reuse
     what `CustomDailyMixesScreen` has). Selecting calls
     `viewModel.setDownloadQuality(q)`; prompt from state renders the
     `ConfirmationSheet` above. `SettingsAnchors`: add `DOWNLOAD_QUALITY = "download_quality"`
     and attach `Modifier.bringIntoViewRequester` on the row; `SettingsIndex`
     storage node (`SettingsIndex.kt:192-207`): add keywords `"download quality"`,
     `"quality"`, `"bitrate"` and `keywordAnchors` entries
     `"download quality"`/`"quality"` → `SettingsAnchors.DOWNLOAD_QUALITY`.
   - `DownloadsScreen`:
     - `DownloadsUiState` + `queuedLevels: Map<String, String>` filled in
       `fetchPage` from one `cacheQueueDao.getByTrackIds(page.map { it.id })`
       (`DownloadsViewModel` gains `cacheQueueDao` ctor arg; one new arg in
       `DownloadsViewModelTest`). `downloadsRowStatus(stale)` unchanged.
     - `DownloadRow(..., queuedLevel: String? = null)`:
       subtitle appends `listOfNotNull(track.cachedFormat, track.cacheSizeBytes?.let(::formatBytes)).joinToString(" · ")`
       (only when non-empty); if `queuedLevel != null` append
       `"Downloading · ${DownloadQuality.fromKeyOrNull(queuedLevel)?.label ?: queuedLevel}"`.
     - No per-row re-download button (Q2 only asks for the setting-change
       sheet). Remove button unchanged.

9. **Tests (written with each step; existing harnesses only).**
   - `DownloadQualityTest` (new, JVM): key round-trip, `fromKey(null|"bogus") ==
     ORIGINAL`, rank order, `maxBitRate` mapping.
   - `SubsonicAuthHelperTest` (add): Original URL has no `maxBitRate` and no
     `format`; High/Standard/Saver emit `maxBitRate=320|160|96`; no-arg default
     unchanged (`maxBitRate=320`); `buildStreamUrlStable` unchanged.
   - `AudioCacheValidationTest` (add): `codecOf` table — ID3v2/MPEG sync →
     MP3, fLaC → FLAC, OggS → OGG, ftyp → M4A, RIFF/WAVE → WAV, FORM/AIFF →
     AIFF, wvpk → WV, unknown/short → null.
   - `AppDatabaseMigrationsTest` (add): `MIGRATION_76_77` runs the three
     ALTERs. `Room76To77MigrationTest` (new, Robolectric real SQLite, same
     shape as `Room74To76MigrationTest`): open v76 DB with seeded `tracks` +
     `cache_queue_items`, migrate, assert new nullable columns and intact rows.
     `AppDatabaseVersionSyncTest` passes with exported `77.json`.
   - `DownloadManagerTest` / `DownloadManagerBranchTest`: `requestDownload`
     matrix — completed download → no-op; completed auto-cache with stored
     `high` + requested `standard` → promote (no enqueue); stored `high` +
     requested `original` → refetch enqueue with `requestedQuality="original"`
     and URL without `maxBitRate`; stored `null` + requested `original` →
     refetch; stored `null` + requested `high` → promote; plain miss →
     enqueue priority 1 `isDownload=true` with requested quality; enqueue
     dedup keeps first quality, different explicit download level updates it;
     `resetForDownload` used by `redownloadAll` (status pending, retry 0,
     priority 1, is_download 1, quality, url, created_at refreshed) and
     `tracks` untouched; `downloadItem` passes contentType/requestedQuality to
     `writeCachedTrackFromFileDetailed`; metric lines contain
     `requested=`/`stored=`/`path=`/`durationMs=` and no `http`.
   - `CacheServiceTest` / `CacheServiceBranchTest`: `writeCachedTrackFromFileDetailed`
     passes `codecOf` format and level to DAO; stream auto-cache writes
     `HIGH`; explicit download writes requested level.
   - `SettingsViewModelTest`: `setDownloadQuality` persists under
     `KEY_DOWNLOAD_QUALITY`, updates state, emits prompt only when
     `getDownloadedCount() > 0`, no prompt on count 0; persist failure keeps
     old state; `confirmRedownload` calls `redownloadAll(ids, q)` once and
     clears prompt; `dismissRedownload` clears without calling.
   - `DownloadsViewModelTest`: `queuedLevels` populated from
     `getByTrackIds`; `downloadsRowStatus` tests unchanged.
   - `BackupKeysExhaustiveTest` + `ConfigBackupRestoreRoundTripTest` for
     `download_quality` (round-trip; unknown → Original).
   - `ConfigRestoreServiceTest`: heal enqueues via `requestDownload` with
     download URL (no `maxBitRate` for Original) and requested quality.
   - `SettingsLeavesSmokeComposeTest`: storage leaf renders the Download
     quality row (one assertion; sheet behavior covered by ViewModel test).
   - Room DAO assertions (reuse whichever InMemory/Robolectric DAO test
     exists for `TrackDao`/`CacheQueueDao`; if none, fold into
     `Room76To77MigrationTest`'s open DB): `markCachedAsAuto` keeps
     `download_quality`/`cached_format` when `is_downloaded = 1`; clear
     methods null new columns; `promoteAutoCacheToDownload` sets
     `download_quality`; both populate queries preserve the new columns;
     `resetForDownload` rewrites the row fields.
   - Manual matrix (spec §6): Saver → Original album re-download on Wi-Fi;
     stream at 320 → download Original ⇒ refetch; legacy downloaded row shows
     size only; queued row shows level; cellular MINIMAL blocks; offline
     blocks; server down mid-redownload keeps old file playable; settings
     search finds "Download quality".

10. **Verification & wrap-up.**
    - `cd compose && ./gradlew :app:testDebugUnitTest --tests "*DownloadQuality*" --tests "*DownloadManager*" --tests "*CacheService*" --tests "*Downloads*" --tests "*SettingsViewModel*" --tests "*Migration*" --tests "*Backup*" --tests "*SubsonicAuth*" --tests "*AudioCacheValidation*"` then full unit suite; `:app:assembleDebug`.
    - Update `CONTEXT.md` domain terms (Download Quality, Requested Quality,
      Stored Quality).
    - `git status` — include `77.json`, ADR, spec/plan; commit/push per flow.

## Uno-reverse cuts applied

All cuts verified against code (no spec Q1–Q7 decision changed):

| Draft element | Cut / collapse | Replacement |
|---|---|---|
| `StreamCacheRecorder` + `CacheDataSource` listener/wrapper + `applyStreamQuality` DAO + `knownKeys` | Cut — new ExoPlayer→Room write path | No stream recording; unknown level = stream baseline (High/Standard/Saver promote, Original refetches) per spec §2.5/§4.4. Codec comes from `AudioCacheValidation.codecOf(file)` at the single import point |
| `DownloadQualityPreference` singleton StateFlow | Cut — no cross-thread consumer like Coil | `DownloadQuality.fromKey(storage.get(KEY))` at call sites; `SecureStorage` injected into `DownloadManager` / `CacheService` |
| `DownloadUrlPolicy` class + `format` field | Collapse — one-line delegate to existing `@Singleton SubsonicAuthHelper` | Callers pass `maxBitRate = quality.maxBitRate`; `format` dropped everywhere (always null) |
| `STREAM_LEVEL` + `STREAM_QUALITY_KEY` second constant | Cut | `DownloadQuality.HIGH.key` |
| `AudioFormat` file + test file | Fold into `AudioCacheValidation.codecOf(file)` + `AudioCacheValidationTest` | Header-magic mapping |
| `forceRedownload` flag on `requestDownload`/`enqueue` | Cut (single-caller flag) | Internal `DownloadManager.redownload(id, url, quality)` used only by `redownloadAll` |
| `updateRequestedQuality` + `updateRemoteUrl` + `updateStatus` + `updatePriority` + `updateRetryCount` + `markAsDownload` sequence for redownload | Collapse | One `CacheQueueDao.resetForDownload(id, priority, quality, url, now)` |
| `watchRequestedQualities()` | Cut | Existing `watchByTrackIds`, plus one-shot `getByTrackIds` for the Downloads page |
| `downloadRowMeta` pure helper + test; two Compose sheet tests | Cut | Inline `DownloadRow` buildString; ViewModel prompt tests cover the sheet logic |
| Duplicate migration/DAO migration assertions | Fold | One `Room76To77MigrationTest` + `AppDatabaseMigrationsTest` ALTER checks (as elsewhere) |
| "Keep existing `worker completed` line for compatibility" | Cut | Replace with the spec metric line; update tests |
| Step count 11 | Folded to 10 | ADR + pref + URL + DB + write/promote + redownload + metrics + UI + tests + verify |

## Plan challenge mitigations

| Failure | Mitigation |
|---------|------------|
| Original URL | `buildStreamUrl` emits `maxBitRate` only when non-null; unit test asserts no `maxBitRate`/`format` for Original and unchanged 320 stream default |
| Auto-cache overwrites download level | `markCachedAsAuto` CASE keeps `download_quality` when `is_downloaded = 1` |
| Promote check duplicated / callers diverge | Single `DownloadManager.requestDownload`; six caller promote blocks removed; grep check |
| `enqueue` no-op blocks re-download | Separate `redownload` path using `resetForDownload`; `tracks` untouched; old span playable until import succeeds |
| Lost old file on re-download failure | Worker writes tmp then `importIntoCache`; `removeResource` only after tmp fully written; failure path deletes tmp only |
| Playing track during span replacement | Existing `importIntoCache` probe returns `LOCKED`/`BUSY` → `handleRetry`; old span kept; next retry succeeds |
| Room migration / version sync | `MIGRATION_76_77` in `ALL_MIGRATIONS_77` + `DatabaseModule`; `VERSION = 77`; `77.json`; `AppDatabaseVersionSyncTest` + `Room76To77MigrationTest` |
| Metadata INSERT-OR-REPLACE drops new columns | Add `download_quality, cached_format` to column lists + `t.*` SELECT in both populate queries |
| Constructor ripple | `DownloadManager` +1 (`SecureStorage`, `SubsonicAuthHelper`), `CacheService` +1 if absent, `SettingsViewModel` +1 (`downloadManager`), `DownloadsViewModel` +1 (`cacheQueueDao`); tests use `mockk(relaxed = true)` |
| Settings persist fail-open | Existing `persist()` fail-closed; state + prompt unchanged on failure |
| Unauthenticated URL at `LibraryViewModel:2827` | Replaced with `requestDownload` authenticated URL; URL test |
| Backup key missing | `PREF_KEYS` + `BackupKeysExhaustiveTest`; unknown → Original |
| Metric leaks PII | ids/counts/levels/formats only; assertion in test |
| Scope creep | System Downloads export, per-download override, stream-quality setting explicitly out of scope |
