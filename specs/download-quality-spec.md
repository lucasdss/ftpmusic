# Download Quality — Feature Spec

Status: Settled (Q1–Q7 resolved in §2.7 and §8; implementation not started)
Stack: Compose app (`compose/`)
Related: CONTEXT.md (Download / Auto-cache / Streaming Floor / Transcoding), ADR-0002 cache architecture, ADR-0022 offline enforcement and download safety, ADR-0105 cellular media policy, ADR-0117 sticky non-audio content-type.

## 1. Goal

Let the user control the audio quality of tracks/albums downloaded to the phone, and make the choice visible per download. Today every stream and download URL is built with `SubsonicAuthHelper.buildStreamUrl(..., maxBitRate = 320)` (default MP3 transcode) and nothing in Settings, the download menus, or the Downloads list exposes or records quality.

The change must answer:

- What quality is requested for new downloads?
- What does the server actually return (original vs transcoded, format, bitrate)?
- What is stored on disk, and does the Downloads UI show it?
- What happens to existing downloads when the setting changes?

Non-goals: streaming quality per network (the existing CellularMediaPolicy covers gating; a stream-quality follow-up can reuse the same resolver), bandwidth caps, server-side transcoding administration (Navidrome config), Cast quality, per-download quality override.

## 2. Product behaviour

### 2.1 Quality levels

A download quality is a **ceiling on bitrate**. Values mirror how Spotify/Apple/Plexamp present them, translated to Subsonic parameters:

| Level | UI label | Subsonic request | Expected result |
| --- | --- | --- | --- |
| Original | Original | no `format`, no `maxBitRate` (or `format=raw`) | Server's original file (FLAC/MP3/AAC/Opus), bytes as stored |
| High | High (320) | `maxBitRate=320` (no `format`, server default downsampling) | 320 kbps transcode if source > 320, else original |
| Standard | Standard (160) | `maxBitRate=160` | 160 kbps transcode if source > 160, else original |
| Saver | Saver (96) | `maxBitRate=96` | 96 kbps transcode if source > 96, else original |

Decisions:

- **Default level**: Original (Q1). Self-hosted servers often hold the user's own library; keeping the original is the least surprising and avoids server CPU for users who do not want transcoding.
- **Ceiling semantics**: if the source is already at or below the target bitrate, the server returns the original file (Navidrome: "Only maxBitRate, equal to or above the original → the original file"). The UI must not claim the file was transcoded when it was not.
- **Codec**: keep the server's default downsampling format (`DefaultDownsamplingFormat`, default `opus`). No codec selector in v1.
- **Trust the response**: `Content-Type` and the stored file determine what was downloaded; the requested level is a request, not a guarantee.

### 2.2 Where the control lives

Settings (global setting only — Q6):
- **Storage** (or **Network & data**) → "Download quality" row with a single-choice selector using the four levels above. Subtitle shows the current value and a one-line storage hint.
- Uses the existing `SectionRow` + selection sheet pattern; persisted in `SecureStorage` (new key `download_quality`), included in config backup (`BackupKeys.kt`).
- Changing the setting when at least one download exists shows a confirmation sheet: "New downloads will use _Label_. Re-download existing downloads at this quality?" Actions: **Keep existing** (default) and **Re-download N** (Q2). Re-download enqueues every existing download at the new level as a normal download request (priority 1, same worker constraints). The old file stays playable until the new file is stored successfully.

Download actions:
- Track menu, "Download album", playlist/artist download, Downloads screen re-download: always use the current global download quality. No per-download override in v1.

Downloads list (`ui/settings/DownloadsScreen.kt`):
- Each downloaded row shows **codec + size**, e.g. `FLAC · 28.4 MB`, `MP3 · 8.1 MB`, `OPUS · 2.4 MB` (Q7 — no stored-bitrate parsing, no decoded bitrate claim).
- Derived from stored metadata: `tracks.cached_format` mapped from the response `Content-Type`, and `tracks.cache_size_bytes`.
- Legacy downloads (before this feature, or files whose Content-Type was unknown): no codec, size only.
- Queued rows show the requested level in the row subtitle (e.g. "Downloading · Standard"), from `cache_queue_items.requested_quality`.

### 2.3 In-flight downloads

- A download's quality is fixed at enqueue time and stored on the queue row; changing the global setting does not alter queued rows.
- Dedup (`enqueue` idempotence) keeps the first request's quality; an explicit re-download request at a different level replaces the queued row's requested level and re-enqueues (Q2 path only).

### 2.4 Existing downloads and quality changes

- Changing the global setting never deletes or silently re-fetches existing downloads. Re-download happens only when the user picks **Re-download** in the confirmation sheet (Q2).
- Re-download enqueues tracks whose stored format/level may differ from the new quality. Server-side ceiling may return the same bytes — harmless, one extra GET; log it and keep the existing file (same format/size) without churn.
- Failure of a re-download keeps the old file and surfaces a per-track failure row.
- No automatic background upgrade/downgrade.

### 2.5 Interaction with other cache paths

| Path | Quality used | Behaviour |
| --- | --- | --- |
| Explicit download (priority 1, `isDownload=true`) | Download quality | New default |
| Play-queue urgent prefetch (priority 0) | Stream quality (today 320) | Unchanged; promote-to-download is allowed only when the stored file is at least the download quality (see below) |
| Play-queue remainder / cache warming / mix warm-up (priority 1/2, `isDownload=false`) | Stream quality | Unchanged |
| ExoPlayer stream auto-cache (CacheDataSink) | Stream quality | Unchanged |
| Offline LUFS analysis download | Stream quality | Unchanged |

**Promote vs. re-fetch (Q3)**: when a Download is requested for a track that already has a span, compare the span's stored quality with the requested download quality:

- **Same or better** → promote the existing span to a Download in place (`promoteToDownload`), no network GET. Examples: auto-cached at stream quality 320 and download quality is High (320) or Saver (96) — the 320 file satisfies the ceiling; original file already cached and download quality is any level.
- **Below requested** → do not promote; enqueue a re-fetch at the download quality (priority 1, `isDownload=true`). Example: auto-cached at 320, download quality is Original. The re-fetch replaces the span on success; failure keeps the old span and shows the failure.
- To make "stored quality" decidable, auto-cache/stream writes must record `cached_format` and the level that produced them: `Content-Type` → format, and the effective level (stream quality for prefetch/auto-cache, download quality for downloads). Add this to the stream write path (`CacheDataSink` completion / `CacheService.importIntoCache` call sites) so quality comparisons have a baseline. If a span has no recorded level (legacy), treat it as unknown → re-fetch when the requested level is not the stream default.
- Comparison uses the level ordered by ceiling: Original > High 320 > Standard 160 > Saver 96. A stored level ≥ requested level means the stored file satisfies the ceiling.
- Cost accepted by Q3: an album streamed earlier at 320 and then downloaded at Original re-fetches every track once. The Downloads list shows the queued level so the user sees it.

### 2.6 Offline mode and cellular policy

- Download quality affects only URL parameters. Existing gates in `DownloadManager.workerLoop` / `checkConstraints` (offline mode, cellular policy AUTO_CACHE/MINIMAL/LOCAL_ONLY, battery <20% and not charging) are unchanged.
- **No** Wi-Fi-only rule for Original (Q4). Original downloads follow the same cellular policy as everything else (priority 1 allowed only under AUTO_CACHE).

### 2.7 Metrics (Q7)

- Metrics sink: the existing `DiagnosticLog` (ring buffer exported via Share in Settings → About). No new analytics SDK. Add a structured, single-line `ftpmusic-download` record on:
  - **Download completed**: `metric=download_completed requested=<level> stored=<format> bytes=<n> durationMs=<n> path=<download|refetch|redownload> trackId=<id>`
  - **Download failed** (terminal): extend the existing `worker terminal` line with `requested=<level> path=<...>`.
  - **Promote vs re-fetch decision**: `metric=download_promote trackId=<id> storedLevel=<level> requested=<level> result=promoted|refetch`.
  - **Redownload batch** (setting change): `metric=download_redownload started=<n> requested=<level>`.
- `durationMs` = enqueue → completed elapsed. No PII beyond track id (consistent with existing lines). `DiagnosticLog.snapshot()` already collects tagged lines; the download lines are picked up by the existing export without header changes.

## 3. Domain terms (to add to CONTEXT.md)

- **Download Quality**: user-selected ceiling (Original / High 320 / Standard 160 / Saver 96), global, applied when a download URL is built. A ceiling: files at or below it are returned unchanged.
- **Stored Quality**: codec and level actually stored on disk for a cached track, recorded from the response `Content-Type` and the effective requested level; drives promote-vs-refetch and the Downloads chip.
- **Requested Quality**: the level recorded on a queue row at enqueue time; may differ from Stored Quality (ceiling rule, server limitations).

## 4. Technical shape

### 4.1 Preference

- `SecureStorage.KEY_DOWNLOAD_QUALITY = "download_quality"`, values `original | high | standard | saver`; unknown/missing → Original.
- Enum `DownloadQuality` (in `data/cache/`): `key`, `label`, `rank` (for promote comparison), `maxBitRate: Int?`, `format: String?`.
- Key added to `BackupKeys.kt` and config backup round-trip tests.
- Exposed in `SettingsViewModel` state + setter; persisted via `persist(...)`; UI in `StorageSettingsScreen`.

### 4.2 URL building

- `SubsonicAuthHelper` stays the URL builder; add a resolver, e.g. `DownloadUrlPolicy`:
  - `buildDownloadUrl(serverUrl, trackId, user, pass, quality)` → `buildStreamUrl` with the quality's `maxBitRate`/`format`; Original omits both.
  - Streaming/prefetch keep the existing `maxBitRate = 320` default.
- All explicit download call sites route through the resolver instead of calling `buildStreamUrl` with defaults: `AlbumDetailViewModel`, `ArtistDetailViewModel`, `PlaylistDetailViewModel`, `PlaylistRepository`, `LibraryViewModel`, `DownloadsScreen` (redownload), `ConfigRestoreService`. `MixCacheCoordinator` warm-up stays stream URL.
- Prefetch/auto-cache/playback URLs unchanged; `streamCacheKey` unchanged (cache identity stays track id).

### 4.3 What is stored (Q5: Option A — columns on `tracks`)

Decision: store requested and stored quality on `tracks`; use `cache_queue_items` only for in-flight rows.

- `cache_queue_items`: nullable `requested_quality TEXT`. Written on enqueue for downloads (`isDownload=true` rows) and for stream priorities using the effective stream level. Cleared/kept on completion; not the source of truth after completion.
- `tracks`: new nullable columns
  - `download_quality TEXT` — requested level at completion (or on promote), e.g. `original | high | standard | saver`
  - `cached_format TEXT` — stored codec mapped from response `Content-Type`: `audio/mpeg→MP3`, `audio/flac→FLAC`, `audio/ogg→OPUS` (or `OGG` when codec unknown), `audio/aac`/`audio/mp4→AAC`, `audio/wav→WAV`; unknown → null
  - `cache_size_bytes` already exists (bytes written)
- Write path: `CacheService` completion (`writeCachedTrackFromFileDetailed` → `markCachedAsDownload` / `markCachedAsAuto`) records `cached_format` + `download_quality` in the same update. Stream auto-cache via `CacheDataSink` writes its span through the same `CacheService`/evictor path (or a follow-up recorder) and sets `cached_format` + the effective stream level so promote-vs-refetch has a baseline.
- Read path: `DownloadsScreen` reads from `tracks` (it already queries downloaded tracks) — no join with the queue table. Chip = `cached_format` + `formatBytes(cache_size_bytes)`; null format → size only.
- Legacy rows: columns null → size only. Metadata sync `INSERT OR REPLACE`-style paths must preserve the new columns (they already copy `t.*`; add the columns to the column lists in `Daos.kt`).
- Migration: one Room migration adding nullable columns; no data backfill.

### 4.4 Promote vs refetch check

- `DownloadManager.enqueue(..., isDownload=true, requestedQuality)` calls the comparison before promoting an existing completed auto-cache span:
  - stored level (`tracks.download_quality` / queue effective level) ≥ requested → `promoteToDownload`, emit `download_promote result=promoted`.
  - stored level below requested or unknown → enqueue a re-fetch at the requested quality (priority 1, `isDownload=true`), emit `download_promote result=refetch`.
- All `promoteToDownload` call sites (`PlaybackViewModel`, `PlaylistDetailViewModel`, `ArtistDetailViewModel`, `AlbumDetailViewModel`, `MixDetailScreen`, `DownloadManager`) go through one helper so the rule is not duplicated.

### 4.5 UI details

- `StorageSettingsScreen`: `SectionLabel` "Downloads" + `SectionRow` "Download quality" → value + chevron; selection sheet with radio list:
  - Original — "Original files from the server (largest)"
  - High — "Up to 320 kbps"
  - Standard — "Up to 160 kbps"
  - Saver — "Up to 96 kbps (smallest)"
- Setting change with existing downloads: `ConfirmationSheet` — "New downloads will use _Label_." Primary **Keep existing**, secondary **Re-download N**. Second sheet/result counts; re-download is submitted through the normal enqueue path and shown in Downloads as queued.
- `DownloadsScreen` row: codec chip (`cached_format · size`) for completed downloads; queued rows show requested level in the subtitle. No bitrate digits anywhere.
- No per-download override UI.

### 4.6 Edge cases

| Edge | Behaviour |
| --- | --- |
| Server has file below ceiling | Server returns original; stored chip shows actual codec, not "Standard" |
| Server transcode differs from expected format (e.g. Opus default) | Chip uses response Content-Type; no error |
| `format` unsupported by server | Navidrome falls back to `DefaultDownsamplingFormat`; content-type validation still applies |
| Download of track already cached at different level | Refetch per §4.4; replace span on success; failure keeps old file and shows failed state |
| Auto-cache span has no recorded level (legacy) | Treat unknown → refetch when requested level differs from stream default |
| Download enqueued, then setting changed | Queued row keeps its recorded level |
| Re-download while track is playing | `importIntoCache` replace semantics already handle a playing track (verify against existing tests); if unsafe, defer replacement to next enqueue |
| Original download exceeds disk | Existing IO failure → retry exhausted → `failed`; user sees failure row |
| Offline mode on | Worker loop blocks all priorities as today |
| Cellular MINIMAL/LOCAL_ONLY | Priority 1 blocked as today |
| Battery <20% and not charging | Priority 1 blocked as today |
| Legacy downloaded tracks | No codec chip, size only; eligible for Re-download |
| Config backup restore | Key round-trips; unknown value falls back to Original |

## 5. Files touched (candidate)

- `data/security/SecureStorage.kt` — new key
- `data/backup/BackupKeys.kt` — include key
- `data/cache/DownloadQuality.kt` (new), `DownloadUrlPolicy` (new or in `SubsonicAuthHelper.kt`)
- `data/cache/DownloadManager.kt` — `enqueue(..., requestedQuality)`, row level, promote-vs-refetch helper, metrics lines
- `data/cache/CacheService.kt` — record `cached_format` + `download_quality` on completion; promote helper
- `data/db/Entities.kt`, `Daos.kt`, `AppDatabase.kt` — `tracks` + `cache_queue_items` columns, migration, DAO updates
- `ui/settings/SettingsViewModel.kt`, `StorageSettingsScreen.kt`, `DownloadsScreen.kt`
- Download call sites: `AlbumDetailViewModel`, `ArtistDetailViewModel`, `PlaylistDetailViewModel`, `PlaylistRepository`, `LibraryViewModel`, `PlaybackViewModel`, `MixDetailScreen` (promote helper)
- Tests: `DownloadManagerTest` / `DownloadManagerBranchTest`, new `DownloadQualityTest`, settings VM tests, backup round-trip tests, migration test, Downloads screen state mapping tests.

## 6. Testing

- Unit: `DownloadQuality` → params mapping (Original omits params; levels set `maxBitRate`); `buildDownloadUrl` output per level; default fallback for missing/unknown pref; backup round-trip.
- Unit: `enqueue` records requested quality; dedup keeps first request; setting change does not mutate queued rows.
- Unit: promote-vs-refetch decision table (stored ≥ requested → promote; stored < requested / unknown → refetch); all call sites use the helper.
- Unit: Content-Type → `cached_format` mapping (MP3/FLAC/OPUS/AAC/WAV/unknown).
- Unit: metric line formats (`download_completed`, `download_promote`, `download_failed`, `download_redownload`) parse and contain no URLs.
- UI state: `SettingsViewModel.setDownloadQuality` persists; confirmation shown only when downloads > 0; Re-download enqueues N tracks.
- Migration: old DB opens, new columns nullable, existing rows keep working.
- Manual: download album at Saver then Original on Wi-Fi; verify chip and file size change; stream a track at 320 then download at Original → refetch observed; keep network down mid-download; change setting mid-queue.

## 7. Rollout

- Default Original for fresh installs and upgrades (no forced re-download).
- No server-side change required.
- Follow-up specs: stream quality per network (Wi-Fi/cellular) using the same resolver; codec preference; Wi-Fi-only default for Original if data shows complaints.

## 8. Decisions log (Q1–Q7)

| # | Question | Decision |
| --- | --- | --- |
| Q1 | Default download quality | **Original** |
| Q2 | Re-download existing on setting change | **Included** — confirmation sheet action "Re-download N"; old file kept until success |
| Q3 | Auto-cached span promoted to Download | **Re-fetch if stored quality is below requested**; promote in place only when stored ≥ requested |
| Q4 | Wi-Fi-only for Original | **No** — follows existing cellular policy gates |
| Q5 | Where to store quality | **`tracks` columns** (`download_quality`, `cached_format`) + `cache_queue_items.requested_quality` for in-flight rows; see §4.3 |
| Q6 | Per-download override | **No** — global setting only |
| Q7 | Stored bitrate in UI | **No** — codec + size only; add download metrics via `DiagnosticLog` (§2.7) |
