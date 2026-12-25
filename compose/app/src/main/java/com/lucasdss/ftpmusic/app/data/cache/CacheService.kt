package com.lucasdss.ftpmusic.app.data.cache

import androidx.media3.common.C
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.repository.WaveformRepository
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cache metadata service backed by the unified [SimpleCache].
 *
 * File storage is fully delegated to [SimpleCache] (shared with ExoPlayer,
 * DownloadManager and the Cast proxy). Room keeps track metadata
 * (title/artist/downloaded flags) and powers UI badges via [watchCacheStatus].
 *
 * Downloads are pinned in the [AdjustableCacheEvictor] so they are never
 * LRU-evicted; auto-cached tracks are normal LRU entries.
 */
@Singleton
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CacheService @Inject constructor(
    private val trackDao: TrackDao,
    private val waveformRepo: WaveformRepository,
    private val cacheDir: File,
    private val audioCache: SimpleCache,
    private val evictor: AdjustableCacheEvictor,
    private val storage: SecureStorage,
) {
    /** Directory owned by the unified [SimpleCache]. */
    val cacheDirectory: File get() = cacheDir

    /** Scratch directory for in-flight downloads — must live OUTSIDE the
     *  SimpleCache root, which deletes unrecognized files during its scan. */
    val tempDirectory: File by lazy {
        File(cacheDir.parentFile ?: cacheDir, "${cacheDir.name}_tmp").apply { mkdirs() }
    }

    /** Emits trackId and isDownload flag when a track is successfully cached or downloaded.
     *  UI collectors receive instant feedback without polling Room. */
    val cacheEventFlow = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 64)

    companion object {
        const val KB = 1024L
        const val MB = 1024L * KB
        const val GB = 1024L * MB

        /** Sibling directory where legacy (pre-SimpleCache) files are parked until import. */
        fun legacyDirectory(cacheDir: File): File = File(cacheDir.parentFile ?: cacheDir, "${cacheDir.name}_legacy")

        /**
         * Moves legacy complete files (old CacheService layout: `<trackId>.cache`) out of
         * [cacheDir] into [legacyDirectory]. MUST run before [SimpleCache] is constructed
         * on [cacheDir] — SimpleCache's initial scan deletes files it can't parse as
         * spans, which would wipe existing users' downloads on upgrade.
         * Stale legacy `.tmp` files (incomplete downloads) are deleted outright.
         */
        @JvmStatic
        fun relocateLegacyFiles(cacheDir: File) {
            val files = cacheDir.listFiles() ?: return
            var legacyDir: File? = null
            for (file in files) {
                if (!file.isFile) continue
                val name = file.name
                // SimpleCache-owned files: span files, uid marker, legacy flat index
                if (name.endsWith(".exo") || name.endsWith(".uid") ||
                    name.startsWith("cached_content_index")
                ) {
                    continue
                }
                if (name.endsWith(".tmp")) {
                    file.delete()
                    continue
                }
                val dir = legacyDir ?: legacyDirectory(cacheDir).apply { mkdirs() }
                    .also { legacyDir = it }
                val dest = File(dir, name)
                if (!file.renameTo(dest)) {
                    // Cross-filesystem fallback
                    try {
                        file.copyTo(dest, overwrite = true)
                        file.delete()
                    } catch (e: Exception) {
                        android.util.Log.w("ftpmusic-cache", "[legacy] failed to relocate $name: ${e.message}")
                        dest.delete()
                    }
                }
            }
            legacyDir?.let {
                android.util.Log.i(
                    "ftpmusic-cache",
                    "[legacy] parked ${it.listFiles()?.size ?: 0} legacy cache file(s) for import",
                )
            }
        }
    }

    private var initialized = false

    /** Reconcile Room metadata with the unified cache state on startup:
     *  pin downloaded tracks so they're never evicted, heal poison spans, and
     *  clear rows whose content no longer exists in the cache. Unknown-magic
     *  spans keep their pin (ADR-0110 hybrid heal). */
    suspend fun initialize(batchSize: Int = 100) {
        if (initialized) return
        importLegacyFiles()
        val staleIds = mutableListOf<String>()
        var offset = 0
        while (true) {
            val batch = trackDao.getCachedPaginated(offset, batchSize)
            if (batch.isEmpty()) break
            for (track in batch) {
                val file = getSpanFile(track.id)
                if (file == null) {
                    staleIds.add(track.id)
                    continue
                }
                when (AudioCacheValidation.classify(file)) {
                    AudioCacheValidation.PayloadVerdict.PLAYABLE -> {
                        if (track.isDownloaded) evictor.pin(track.id)
                    }

                    AudioCacheValidation.PayloadVerdict.POISON -> {
                        healPoisonSpan(track.id, file.length())
                    }

                    AudioCacheValidation.PayloadVerdict.UNKNOWN -> {
                        // Keep pin/file — exotic codec without matched magic.
                        if (track.isDownloaded) evictor.pin(track.id)
                        android.util.Log.i(
                            "ftpmusic-cache",
                            "[initialize] unknown magic kept for ${track.id} bytes=${file.length()}",
                        )
                    }
                }
            }
            offset += batch.size
        }
        // Clear stale rows in a second pass — avoids offset drift from mid-iteration deletions
        for (trackId in staleIds) {
            // MET-9: targeted columns only; a concurrent scrobble/star/dislike
            // write must survive this cache reconciliation.
            trackDao.clearCacheState(trackId)
        }
        initialized = true
    }

    /** Import legacy (pre-SimpleCache) files parked by [relocateLegacyFiles] into the
     *  unified cache, preserving each track's pin status from Room, then drop the
     *  parking directory. */
    private suspend fun importLegacyFiles() {
        val legacyDir = legacyDirectory(cacheDir)
        if (!legacyDir.isDirectory) return
        legacyDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val trackId = file.name.removeSuffix(".cache")
            if (trackId.isEmpty()) {
                file.delete()
                return@forEach
            }
            val isDownload = try {
                trackDao.getTrack(trackId)?.isDownloaded == true
            } catch (_: Exception) {
                false
            }
            try {
                // 2.10.2 legacy spans were fetched at the 320 stream ceiling, not
                // the current download-quality setting (ADR-0197).
                val ok = writeCachedTrackFromFile(
                    trackId,
                    file,
                    isDownload = isDownload,
                    requestedQuality = DownloadQuality.HIGH.key,
                )
                android.util.Log.d(
                    "ftpmusic-cache",
                    "[legacy] import $trackId isDownload=$isDownload ok=$ok",
                )
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-cache", "[legacy] import failed for $trackId: ${e.message}")
            }
        }
        legacyDir.deleteRecursively()
    }

    /** Write a cached track from a temp file into the unified SimpleCache.
     *  Returns true if the file was successfully cached (or already was). */
    suspend fun writeCachedTrackFromFile(
        trackId: String,
        sourceFile: File,
        isDownload: Boolean = false,
        requestedQuality: String? = null,
    ): Boolean =
        writeCachedTrackFromFileDetailed(trackId, sourceFile, isDownload, requestedQuality).isSuccess()

    /**
     * N3: same import with the failure cause preserved. The Boolean wrapper above
     * stays for the legacy call sites; DownloadManager uses this to log
     * `reason=` and to report retry exhaustion with the last cause.
     *
     * ADR-0197: records the detected container format (file magic) and the
     * quality level ([requestedQuality], else the current download setting for
     * explicit downloads, else the stream baseline HIGH for auto-cache writes).
     */
    suspend fun writeCachedTrackFromFileDetailed(
        trackId: String,
        sourceFile: File,
        isDownload: Boolean = false,
        requestedQuality: String? = null,
    ): CacheWriteOutcome {
        val size = sourceFile.length()
        if (size == 0L) {
            android.util.Log.w("ftpmusic-cache", "[writeCached] zero-length file for $trackId — deleting")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cache",
                "writeCached reject trackId=$trackId bytes=0 reason=zero_length",
            )
            sourceFile.delete()
            return CacheWriteOutcome.ZERO_LENGTH
        }
        if (AudioCacheValidation.classify(sourceFile) == AudioCacheValidation.PayloadVerdict.POISON) {
            android.util.Log.w(
                "ftpmusic-cache",
                "[writeCached] reject non-audio payload for $trackId size=$size",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cache",
                "writeCached reject trackId=$trackId bytes=$size reason=non_audio",
            )
            sourceFile.delete()
            return CacheWriteOutcome.NON_AUDIO
        }
        // ADR-0197: prefetch/auto-cache must never replace a healthy explicit
        // download's bytes (the preserved metadata would otherwise claim the
        // old quality/format for the downgraded stream payload).
        val existingTrack = try {
            trackDao.getTrack(trackId)
        } catch (_: Exception) {
            null
        }
        // Classify the existing span before import: missing and poison both fail
        // hasHealthySpan, but only poison may drop the download pin.
        val existingPinned = !isDownload && existingTrack?.isDownloaded == true
        val existingSpan = if (existingPinned) spanState(trackId) else CacheSpanState.NONE
        if (existingPinned && existingSpan == CacheSpanState.PLAYABLE) {
            android.util.Log.d(
                "ftpmusic-cache",
                "[writeCached] keep existing download span for $trackId (isDownload=false)",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-cache",
                "writeCached keepDownload trackId=$trackId reason=auto_cache_over_download",
            )
            sourceFile.delete()
            return CacheWriteOutcome.OK_ALREADY_CACHED
        }
        val replacingPoisonDownload = existingPinned && existingSpan == CacheSpanState.UNPLAYABLE
        // Probe the container header before importIntoCache moves/consumes the
        // source file (rename into the SimpleCache drops the original path).
        val cachedFormat = AudioCacheValidation.codecOf(sourceFile)
        val outcome = importIntoCache(trackId, sourceFile, size)
        if (!outcome.isSuccess()) return outcome
        if (outcome == CacheWriteOutcome.OK_ALREADY_CACHED) {
            // Another writer's span won the race and the downloaded temp file
            // was discarded. Never copy its format/size/quality onto the row.
            // An explicit download must retry so it can replace the retained
            // span at the requested level; an auto-cache already has content.
            return if (isDownload) CacheWriteOutcome.BUSY else outcome
        }
        if (isDownload) markDownloaded(trackId)

        val spanPath = getSpanFile(trackId)?.absolutePath
        val level = requestedQuality
            ?: if (isDownload) {
                DownloadQuality.fromKey(storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY)).key
            } else {
                DownloadQuality.HIGH.key
            }
        // MET-9: never REPLACE/read-copy the whole row here. ensureTrackRow is
        // INSERT OR IGNORE, so an existing metadata/weight row is preserved;
        // the follow-up UPDATE touches cache columns only.
        trackDao.ensureTrackRow(trackId)
        if (isDownload) {
            trackDao.markCachedAsDownload(
                trackId = trackId,
                path = spanPath,
                size = size.toInt(),
                cachedAt = System.currentTimeMillis(),
                cachedFormat = cachedFormat,
                downloadQuality = level,
            )
        } else if (replacingPoisonDownload) {
            // The old explicit-download span was poison and its bytes are now
            // replaced by a stream-quality payload: demote consistently instead
            // of keeping stale is_downloaded / quality / format metadata.
            trackDao.markCachedAsAutoReplacingDownload(
                trackId = trackId,
                path = spanPath,
                size = size.toInt(),
                cachedAt = System.currentTimeMillis(),
                cachedFormat = cachedFormat,
                downloadQuality = level,
            )
            try {
                evictor.unpin(trackId)
            } catch (_: Exception) {
            }
            try {
                val mutations = ContentMetadataMutations()
                mutations.set(AdjustableCacheEvictor.METADATA_IS_DOWNLOADED, 0L)
                audioCache.applyContentMetadataMutations(trackId, mutations)
            } catch (_: Exception) {
            }
        } else {
            trackDao.markCachedAsAuto(
                trackId = trackId,
                path = spanPath,
                size = size.toInt(),
                cachedAt = System.currentTimeMillis(),
                cachedFormat = cachedFormat,
                downloadQuality = level,
            )
        }

        android.util.Log.d("ftpmusic-cache", "[writeCached] $trackId ${size}B isDownload=$isDownload")
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cache",
            "writeCached trackId=$trackId bytes=$size isDownload=$isDownload",
        )
        cacheEventFlow.tryEmit(Pair(trackId, isDownload))
        return outcome
    }

    /** Write track data from memory (test/proxy path). */
    suspend fun writeCachedTrack(trackId: String, data: ByteArray, isDownload: Boolean = false) {
        val tmp = File(tempDirectory, "$trackId.tmp")
        try {
            FileOutputStream(tmp).use { out -> out.write(data) }
        } catch (_: Exception) {
            tmp.delete()
            return
        }
        writeCachedTrackFromFile(trackId, tmp, isDownload)
    }

    /** Moves [sourceFile] into the SimpleCache as a single full span for [trackId]. */
    private fun importIntoCache(trackId: String, sourceFile: File, length: Long): CacheWriteOutcome {
        var holeSpan: CacheSpan? = null
        var backup: File? = null
        var removedExisting = false
        return try {
            // Never contend with another writer. SimpleCache has no
            // isResourceLocked(), so probe with a non-blocking acquisition.
            // A cached result means position 0 already has data and carries no
            // write lock; a hole result carries the lock and must be released.
            // Null means another writer owns the resource, so defer the import.
            val probe = audioCache.startReadWriteNonBlocking(trackId, 0, length)
            if (probe == null) {
                android.util.Log.w("ftpmusic-cache", "[import] $trackId is locked (streaming?) — deferring import")
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-cache",
                    "cacheImport trackId=$trackId bytes=$length result=locked",
                )
                sourceFile.delete()
                return CacheWriteOutcome.LOCKED
            }
            // A partial resource may already cover position 0. In that case
            // SimpleCache returns a cached span, not a lock-bearing hole span;
            // releaseHoleSpan(cachedSpan) throws IllegalStateException.
            if (probe.isHoleSpan) {
                audioCache.releaseHoleSpan(probe)
            } else {
                // ADR-0197 Q2/Q3: keep the old playable file until the
                // replacement write commits. Copy aside before removeResource.
                backup = backupExistingSpan(trackId, probe)
            }
            // Drop stale/partial spans so we get a hole covering the full resource
            audioCache.removeResource(trackId)
            removedExisting = true
            val span = audioCache.startReadWriteNonBlocking(trackId, 0, length)
            if (span == null || span.isCached) {
                // Another writer holds the lock (or content re-appeared) — abort
                android.util.Log.w("ftpmusic-cache", "[import] cache busy for $trackId — skipping")
                val result = if (span?.isCached == true) CacheWriteOutcome.OK_ALREADY_CACHED else CacheWriteOutcome.BUSY
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-cache",
                    "cacheImport trackId=$trackId bytes=$length result=${result.reason()}",
                )
                restoreBackupIfVacant(trackId, backup, result)
                sourceFile.delete()
                return result
            }
            holeSpan = span
            val mutations = ContentMetadataMutations()
            ContentMetadataMutations.setContentLength(mutations, length)
            audioCache.applyContentMetadataMutations(trackId, mutations)

            val cacheFile = audioCache.startFile(trackId, 0, length)
            if (!sourceFile.renameTo(cacheFile)) {
                // Cross-filesystem fallback
                sourceFile.copyTo(cacheFile, overwrite = true)
                sourceFile.delete()
            }
            audioCache.commitFile(cacheFile, length)
            CacheWriteOutcome.OK
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-cache", "[import] failed for $trackId: ${e::class.simpleName}: ${e.message}")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cache",
                "cacheImport trackId=$trackId bytes=$length result=io err=${e.javaClass.simpleName}",
            )
            // SimpleCache holds a range lock on the hole span until
            // releaseHoleSpan; restore must run after releasing it or
            // restoreSpanFromFile's non-blocking acquire fails and the backup
            // is deleted in finally.
            holeSpan?.let {
                try {
                    audioCache.releaseHoleSpan(it)
                } catch (_: Exception) {}
                holeSpan = null
            }
            if (removedExisting) restoreBackupIfVacant(trackId, backup, CacheWriteOutcome.IO)
            sourceFile.delete()
            CacheWriteOutcome.IO
        } finally {
            holeSpan?.let {
                try {
                    audioCache.releaseHoleSpan(it)
                } catch (_: Exception) {}
            }
            backup?.delete()
        }
    }

    /**
     * Copy a playable/existing span to the scratch dir so a failed replacement
     * can put the old bytes back. Missing or unreadable files skip the backup
     * and fall through to the previous replace path.
     */
    private fun backupExistingSpan(trackId: String, probe: CacheSpan): File? {
        return try {
            val src = probe.file?.takeIf { it.isFile && it.length() > 0L }
                ?: getSpanFile(trackId)?.takeIf { it.isFile && it.length() > 0L }
                ?: return null
            val dest = File(tempDirectory, "$trackId.replace.bak")
            src.copyTo(dest, overwrite = true)
            dest.takeIf { it.isFile && it.length() > 0L }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * After [removeResource], put the copied span back when the cache is vacant.
     * A reappeared cached span is left alone. Room metadata is not touched.
     */
    private fun restoreBackupIfVacant(trackId: String, backup: File?, reason: CacheWriteOutcome) {
        if (backup == null || !backup.isFile || backup.length() <= 0L) return
        if (reason == CacheWriteOutcome.OK_ALREADY_CACHED) return
        try {
            if (getSpanFile(trackId) != null) return
            val occupied = try {
                audioCache.getCachedSpans(trackId).any { it.isCached && it.position == 0L }
            } catch (_: Exception) {
                false
            }
            if (occupied) return
            restoreSpanFromFile(trackId, backup)
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-cache", "[import] restore failed for $trackId: ${e.message}")
        }
    }

    /** Commit [source] into SimpleCache without updating Room. */
    private fun restoreSpanFromFile(trackId: String, source: File) {
        val length = source.length()
        if (length <= 0L) return
        var holeSpan: CacheSpan? = null
        try {
            val probe = audioCache.startReadWriteNonBlocking(trackId, 0, length) ?: return
            if (!probe.isHoleSpan) return
            audioCache.releaseHoleSpan(probe)
            val span = audioCache.startReadWriteNonBlocking(trackId, 0, length)
            if (span == null || span.isCached) {
                if (span?.isHoleSpan == true) {
                    try {
                        audioCache.releaseHoleSpan(span)
                    } catch (_: Exception) {}
                }
                return
            }
            holeSpan = span
            val mutations = ContentMetadataMutations()
            ContentMetadataMutations.setContentLength(mutations, length)
            audioCache.applyContentMetadataMutations(trackId, mutations)
            val cacheFile = audioCache.startFile(trackId, 0, length)
            source.copyTo(cacheFile, overwrite = true)
            audioCache.commitFile(cacheFile, length)
        } finally {
            holeSpan?.let {
                try {
                    audioCache.releaseHoleSpan(it)
                } catch (_: Exception) {}
            }
        }
    }

    private fun markDownloaded(trackId: String) {
        try {
            val mutations = ContentMetadataMutations()
                .set(AdjustableCacheEvictor.METADATA_IS_DOWNLOADED, 1L)
            audioCache.applyContentMetadataMutations(trackId, mutations)
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-cache", "[markDownloaded] $trackId: ${e.message}")
        }
        evictor.pin(trackId)
    }

    /** True if the full resource for [trackId] is present in the unified cache. */
    fun isStoredInCache(trackId: String): Boolean = getSpanFile(trackId) != null

    /**
     * True when a complete span exists and is not a poison/error payload.
     * Includes UNKNOWN exotic codecs (ADR-0110) so prefetch never overwrites a
     * healthy download that lacks recognized magic.
     */
    fun hasHealthySpan(trackId: String): Boolean {
        val file = getSpanFile(trackId) ?: return false
        return AudioCacheValidation.classify(file) != AudioCacheValidation.PayloadVerdict.POISON
    }

    /**
     * Sync check for offline/BT seek: span exists and classifies as [PayloadVerdict.PLAYABLE].
     * Does not heal — safe to call from the main thread.
     */
    fun hasPlayableSpan(trackId: String): Boolean {
        val file = getSpanFile(trackId) ?: return false
        return AudioCacheValidation.classify(file) == AudioCacheValidation.PayloadVerdict.PLAYABLE
    }

    /**
     * N11-2: three-valued span state for the Source-error classifier. Unlike
     * [hasPlayableSpan] this keeps "no local span" and "poison local span"
     * distinguishable, so a remote 404 never evicts and a corrupt span still heals.
     * Read-only; the caller must not run this on the main thread (it reads the file).
     */
    fun spanState(trackId: String): CacheSpanState {
        val file = getSpanFile(trackId) ?: return CacheSpanState.NONE
        return when (AudioCacheValidation.classify(file)) {
            AudioCacheValidation.PayloadVerdict.PLAYABLE,
            AudioCacheValidation.PayloadVerdict.UNKNOWN,
            -> CacheSpanState.PLAYABLE

            AudioCacheValidation.PayloadVerdict.POISON -> CacheSpanState.UNPLAYABLE
        }
    }

    /**
     * True when a span is present AND the payload looks like playable audio.
     * Heals [PayloadVerdict.POISON] only; [PayloadVerdict.UNKNOWN] returns false
     * without deleting the span or clearing the download pin (ADR-0110).
     */
    suspend fun isPlayableCached(trackId: String): Boolean = playableSpanFile(trackId) != null

    /** Returns the playable span file (healing poison, keeping UNKNOWN) or null. */
    private suspend fun playableSpanFile(trackId: String): File? {
        val file = getSpanFile(trackId) ?: return null
        return when (AudioCacheValidation.classify(file)) {
            AudioCacheValidation.PayloadVerdict.PLAYABLE -> file

            AudioCacheValidation.PayloadVerdict.POISON -> {
                healPoisonSpan(trackId, file.length())
                null
            }

            AudioCacheValidation.PayloadVerdict.UNKNOWN -> {
                android.util.Log.i(
                    "ftpmusic-cache",
                    "[isPlayableCached] unknown magic kept for $trackId bytes=${file.length()}",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-cache",
                    "unknownMagic keep trackId=$trackId bytes=${file.length()}",
                )
                null
            }
        }
    }

    /**
     * Mix ownership / enqueue gate (ADR-0112): span is "present enough" when
     * PLAYABLE or UNKNOWN (keep pin, do not re-download churn). POISON heals
     * and returns false so the mix can re-enqueue a real payload.
     */
    suspend fun hasMixOwnedSpan(trackId: String): Boolean {
        val file = getSpanFile(trackId) ?: return false
        return when (AudioCacheValidation.classify(file)) {
            AudioCacheValidation.PayloadVerdict.PLAYABLE,
            AudioCacheValidation.PayloadVerdict.UNKNOWN,
            -> true

            AudioCacheValidation.PayloadVerdict.POISON -> {
                healPoisonSpan(trackId, file.length())
                false
            }
        }
    }

    private suspend fun healPoisonSpan(trackId: String, bytes: Long) {
        android.util.Log.w("ftpmusic-cache", "[isPlayableCached] healing poison span for $trackId")
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-cache",
            "healPoison trackId=$trackId bytes=$bytes",
        )
        try {
            audioCache.removeResource(trackId)
        } catch (_: Exception) {
        }
        try {
            // Poison payload is not a real download — clear both cache flags so
            // the UI re-queues. Targeted write keeps metrics/ratings intact.
            trackDao.clearCacheState(trackId)
            evictor.unpin(trackId)
        } catch (_: Exception) {
        }
    }

    /** Returns the on-disk span file for a fully cached track, or null. */
    private fun getSpanFile(trackId: String): File? {
        return try {
            val spans = audioCache.getCachedSpans(trackId)
            val span = spans.firstOrNull { it.isCached && it.position == 0L && it.file != null }
                ?: return null
            val contentLength = ContentMetadata.getContentLength(audioCache.getContentMetadata(trackId))
            if (contentLength != C.LENGTH_UNSET.toLong() && span.length < contentLength) return null
            span.file
        } catch (_: Exception) {
            null
        }
    }

    /** Path to the cached audio file (served by the Cast proxy), or null if not fully cached. */
    suspend fun getCachedPath(trackId: String): String? {
        val file = getSpanFile(trackId) ?: return null
        return if (file.exists()) file.absolutePath else null
    }

    suspend fun getTrackEntity(trackId: String): TrackEntity? = trackDao.getTrack(trackId)

    suspend fun getTracksByIds(trackIds: List<String>): List<TrackEntity> = trackDao.getTracksByIds(trackIds)

    fun watchCacheStatus(trackId: String) = trackDao.watchCacheStatus(trackId)

    /** Total bytes stored in the unified cache. */
    fun getTotalBytes(): Long = try {
        audioCache.cacheSpace
    } catch (_: Exception) {
        0L
    }

    /** Bytes held by permanent downloads (pinned entries). */
    fun getDownloadBytes(): Long = try {
        audioCache.keys.sumOf { key ->
            val downloaded = audioCache.getContentMetadata(key)
                .get(AdjustableCacheEvictor.METADATA_IS_DOWNLOADED, 0L) != 0L
            if (downloaded) audioCache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong()) else 0L
        }
    } catch (_: Exception) {
        0L
    }

    /** Bytes held by LRU-evictable auto-cached entries. */
    fun getAutoCacheBytes(): Long = (getTotalBytes() - getDownloadBytes()).coerceAtLeast(0L)

    suspend fun clearAutoCache() {
        val cached = trackDao.getCachedPaginated(0, Int.MAX_VALUE)
        cached.filter { !it.isDownloaded }.forEach {
            try {
                audioCache.removeResource(it.id)
            } catch (_: Exception) {}
            trackDao.clearAutoCacheState(it.id)
        }
        waveformRepo.deleteByTrackIds(cached.filter { !it.isDownloaded }.map { it.id })
        // Also drop unpinned cache entries that have no Room row (e.g. stream spans)
        try {
            audioCache.keys.toList().forEach { key ->
                val downloaded = audioCache.getContentMetadata(key)
                    .get(AdjustableCacheEvictor.METADATA_IS_DOWNLOADED, 0L) != 0L
                if (!downloaded) audioCache.removeResource(key)
            }
        } catch (_: Exception) {}
    }

    suspend fun clearDownloads() {
        val cached = trackDao.getCachedPaginated(0, Int.MAX_VALUE)
        cached.filter { it.isDownloaded }.forEach {
            try {
                audioCache.removeResource(it.id)
            } catch (_: Exception) {}
            evictor.unpin(it.id)
            trackDao.clearDownloadState(it.id)
        }
        waveformRepo.deleteByTrackIds(cached.filter { it.isDownloaded }.map { it.id })
    }

    /** User-initiated single download removal (Downloads screen). */
    suspend fun removeDownload(trackId: String) {
        val existing = trackDao.getTrack(trackId) ?: return
        if (!existing.isDownloaded) return
        try {
            audioCache.removeResource(trackId)
        } catch (_: Exception) {}
        evictor.unpin(trackId)
        trackDao.clearDownloadState(trackId)
        waveformRepo.deleteByTrackIds(listOf(trackId))
    }

    /**
     * If Room still has [cached_file_path] but SimpleCache has no span, clear the
     * stale path. Keeps [isDownloaded] so the UI can show re-download affordance.
     * Returns true when a heal was applied.
     */
    suspend fun healStaleCachePath(trackId: String): Boolean {
        val existing = trackDao.getTrack(trackId) ?: return false
        if (existing.cachedFilePath.isNullOrBlank()) return false
        if (isStoredInCache(trackId)) return false
        trackDao.clearStaleCachePath(trackId)
        android.util.Log.i("ftpmusic-cache", "[healStale] cleared path for $trackId")
        return true
    }

    /** Remove a track's cached content through SimpleCache (keeps the span index
     *  consistent — never delete span files directly) and clear Room metadata.
     *
     *  Downloads are sacred: a healthy pinned download is NEVER removed through
     *  this path. Exception (ADR-0112): a pinned span that classifies as
     *  [PayloadVerdict.POISON] is force-healed so Source-error auto-skip cannot
     *  leave poison stuck under `isDownloaded=true`. User-initiated deletions
     *  of healthy downloads go through [clearDownloads]. */
    suspend fun removeCached(trackId: String) {
        val existing = try {
            trackDao.getTrack(trackId)
        } catch (_: Exception) {
            null
        }
        // N2: `result=ok` is emitted even when no span existed, so the burst's 58
        // identical lines proved calls, not evictions. hadSpan/bytes makes the two
        // distinguishable without another log line.
        val spanFile = getSpanFile(trackId)
        val hadSpan = spanFile != null
        val spanBytes = spanFile?.length() ?: 0L
        if (existing?.isDownloaded == true) {
            val file = spanFile
            if (file != null &&
                AudioCacheValidation.classify(file) == AudioCacheValidation.PayloadVerdict.POISON
            ) {
                android.util.Log.w(
                    "ftpmusic-cache",
                    "[removeCached] $trackId pinned but poison — force-healing",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-cache",
                    "removeCached trackId=$trackId result=heal_poison_pinned hadSpan=$hadSpan bytes=$spanBytes",
                )
                healPoisonSpan(trackId, file.length())
                return
            }
            android.util.Log.i("ftpmusic-cache", "[removeCached] $trackId is a pinned download — refusing to delete")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cache",
                "removeCached trackId=$trackId result=refused_pinned hadSpan=$hadSpan bytes=$spanBytes",
            )
            return
        }
        try {
            audioCache.removeResource(trackId)
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-cache",
                "removeCached trackId=$trackId result=ok hadSpan=$hadSpan bytes=$spanBytes",
            )
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-cache", "[removeCached] $trackId: ${e.message}")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cache",
                "removeCached trackId=$trackId result=fail hadSpan=$hadSpan bytes=$spanBytes",
                e,
            )
        }
        evictor.unpin(trackId)
        trackDao.clearCacheState(trackId)
        waveformRepo.deleteByTrackIds(listOf(trackId))
    }

    /**
     * Promote an auto-cached track to permanent download (no re-download needed).
     * [level] is the requested quality key recorded when the cached row has no
     * stored level yet (stream-only span treated as satisfying High+; ADR-0197).
     */
    suspend fun promoteToDownload(trackId: String, level: String? = null): Boolean {
        val existing = trackDao.getTrack(trackId) ?: return false
        if (existing.isDownloaded) return true // already downloaded
        // ADR-0197: stream-only spans from ExoPlayer never set is_auto_cached;
        // any complete playable span is promotable (unknown level = High baseline).
        val spanFile = playableSpanFile(trackId) ?: return false // missing or poison payload
        val spanPath = spanFile.absolutePath
        val spanSize = spanFile.length().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val spanFormat = AudioCacheValidation.codecOf(spanFile)

        markDownloaded(trackId)
        // Guarded UPDATE: only flips a still-not-downloaded row. If the guard
        // lost the race, unpin the SimpleCache entry we just marked so it cannot
        // become an untracked pinned orphan.
        if (trackDao.promoteAutoCacheToDownload(trackId, level) > 0) {
            // Stream-only rows have no is_auto_cached flag to guard a concurrent
            // clear/remove; verify the span survived before keeping the pin.
            if (isPlayableCached(trackId)) {
                try {
                    trackDao.recordPromotedSpanMetadata(
                        trackId = trackId,
                        path = spanPath,
                        size = spanSize,
                        cachedFormat = spanFormat,
                        cachedAt = System.currentTimeMillis(),
                    )
                } catch (_: Exception) {
                }
                return true
            }
            try {
                trackDao.clearDownloadState(trackId)
            } catch (_: Exception) {
            }
        }
        if (trackDao.getTrack(trackId)?.isDownloaded == true) return true
        // Undo the SimpleCache download marker too: initialize()/onSpanTouched
        // can otherwise re-pin the orphan from content metadata after restart.
        try {
            val mutations = ContentMetadataMutations()
                .set(AdjustableCacheEvictor.METADATA_IS_DOWNLOADED, 0L)
            audioCache.applyContentMetadataMutations(trackId, mutations)
        } catch (_: Exception) {
        }
        evictor.unpin(trackId)
        return false
    }
}
