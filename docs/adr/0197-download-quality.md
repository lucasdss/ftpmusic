# ADR-0197: Download quality ceiling

Date: 2026-12-24  
Status: Accepted  
Related: [ADR-0002](0002-cache-architecture.md),
[ADR-0022](0022-offline-enforcement-and-download-safety.md),
[ADR-0105](0105-cellular-media-policy.md),
[specs/download-quality-spec.md](../../specs/download-quality-spec.md)

## Background and Forces

Every stream and download URL was built with `maxBitRate=320`, and nothing on
the device recorded which quality a download was requested at or what the
server actually returned. Users with self-hosted libraries want their original
files, and users on cellular want a way to shrink downloads. Promote-vs-refetch
for an auto-cached span needs a recorded level on the span.

## Decision

1. **Global ceiling.** `DownloadQuality` (`original | high | standard | saver`)
   maps to `maxBitRate = null | 320 | 160 | 96`. Default is `Original`, which
   omits `maxBitRate` (and `format`) from the stream URL. Stored in
   `SecureStorage.KEY_DOWNLOAD_QUALITY`; unknown/missing values fall back to
   Original. Included in the config backup `PREF_KEYS`.
2. **Stream baseline.** Streaming, play-queue prefetch and warm-up keep the
   default `maxBitRate=320` (`DownloadQuality.HIGH`). Stream spans written by
   ExoPlayer's `CacheDataSink` do not touch Room, so their `download_quality`
   is `null`; `requestDownload` treats `null` as the stream baseline: High,
   Standard and Saver promote the span in place, Original re-fetches it.
3. **Recorded state.**
   - `tracks.download_quality` — requested level at completion (or on
     promote).
   - `tracks.cached_format` — container token from the file header magic at
     import time (`AudioCacheValidation.codecOf`): MP3, FLAC, OGG, M4A, WAV,
     AIFF, WV.
   - `cache_queue_items.requested_quality` — level captured at enqueue.
   Database version 77 (`MIGRATION_76_77`), all nullable with no backfill.
4. **Promote vs re-fetch.** One primitive, `DownloadManager.requestDownload`:
   a completed playable span (auto-cached, or an ExoPlayer stream-only span
   with `is_auto_cached = 0`) whose stored level has `rank >= requested.rank`
   is promoted via `promoteToDownload(trackId, level)`; otherwise a priority-1
   re-fetch is enqueued at the requested level. Missing/invalid stored levels
   resolve to the stream baseline `HIGH` (rank 3), so `Original` (rank 4)
   always re-fetches. Any request mutation updates `remote_url` together with
   `requested_quality`; a worker whose `processing` row was re-pinned discards
   the stale transfer and re-queues instead of importing the old request's
   bytes. The old span stays playable until the worker's import succeeds.
   Explicit callers no longer inspect `promoteToDownload` themselves.
5. **Re-download.** Changing the setting with existing downloads prompts;
   confirming calls `redownloadAll(ids, quality)`, which resets each queue row
   with `CacheQueueDao.resetForDownload` and leaves `tracks` untouched so a
   failed or in-use replacement never loses the old file. `resetForDownload`
   preserves `processing` for an in-flight row; the worker detects the changed
   request and re-queues it without spawning a concurrent writer for the same
   row.
6. **Prefetch never downgrades a download.** The auto-cache UPDATE keeps
   `download_quality` / `cached_format` when the row is already a download
   (`CASE WHEN is_downloaded = 1 ...`).

## Consequences

- Existing downloads show size only (no codec) until re-downloaded; new
  downloads show `codec · size`, queued rows show the requested level, and
  failed re-downloads show a failed subtitle while keeping the old file.
- No format selector; the server's default downsampling format applies when it
  transcodes.
- Stream quality per network and codec preference remain follow-up work.
- System Downloads export (ADR-0170) is out of scope and keeps the stream URL.
