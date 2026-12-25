package com.lucasdss.ftpmusic.app.data.cache

import androidx.media3.common.C
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.repository.WaveformRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import java.io.File
import java.util.TreeSet
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Plain-JVM branch coverage for [CacheService]'s lifecycle and bulk methods
 * that the primary mock test does not reach: legacy relocation/import,
 * initialize reconciliation, clearAutoCache/clearDownloads, byte accounting,
 * the span content-length guard, and download-pinning failure tolerance.
 */
class CacheServiceBranchTest {

    private val trackDao: TrackDao = mockk(relaxed = true)
    private val waveformRepo: WaveformRepository = mockk(relaxed = true)
    private val audioCache: SimpleCache = mockk(relaxed = true)
    private val evictor = AdjustableCacheEvictor { 100L * 1024 * 1024 }
    private lateinit var tempDir: File
    private lateinit var service: CacheService

    @Before
    fun setup() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "ftpmusic-branch-${System.nanoTime()}").apply { mkdirs() }
        service = CacheService(trackDao, waveformRepo, tempDir, audioCache, evictor, mockk(relaxed = true))
    }

    @After
    fun teardown() {
        tempDir.deleteRecursively()
        File(tempDir.parentFile, "${tempDir.name}_tmp").deleteRecursively()
        File(tempDir.parentFile, "${tempDir.name}_legacy").deleteRecursively()
    }

    private fun cachedSpan(file: File? = null, length: Long? = null): CacheSpan {
        val spanFile = file ?: File(tempDir, "span-${System.nanoTime()}.1").apply {
            writeBytes(fakeAudioBytes())
        }
        val len = length ?: spanFile.length().coerceAtLeast(AudioCacheValidation.MIN_CACHED_AUDIO_BYTES)
        return CacheSpan("t1", 0L, len, 0L, spanFile)
    }

    private fun holeSpan() = CacheSpan("t1", 0L, AudioCacheValidation.MIN_CACHED_AUDIO_BYTES)

    private fun spansOf(vararg spans: CacheSpan) = TreeSet<CacheSpan>().apply { addAll(spans) }

    private fun metadataReturning(flag: Long): ContentMetadata {
        val meta = mockk<ContentMetadata>(relaxed = true)
        every { meta.get(any(), any<Long>()) } returns flag
        return meta
    }

    // ── relocateLegacyFiles (companion) ─────────────────────────────────────

    @Test
    fun `relocateLegacyFiles parks legacy files and removes tmp files`() {
        val dir = File(tempDir, "cache").apply { mkdirs() }
        File(dir, "span.exo").writeBytes(ByteArray(1))
        File(dir, "dir.uid").writeBytes(ByteArray(1))
        File(dir, "cached_content_index.x").writeBytes(ByteArray(1))
        File(dir, "partial.tmp").writeBytes(ByteArray(1))
        File(dir, "track1.cache").writeBytes(ByteArray(2))
        File(dir, "track2.cache").writeBytes(ByteArray(3))
        File(dir, "other.bin").writeBytes(ByteArray(4))

        CacheService.relocateLegacyFiles(dir)

        val legacy = File(dir.parentFile, "${dir.name}_legacy")
        assertTrue(legacy.isDirectory)
        assertTrue(File(legacy, "track1.cache").exists())
        assertTrue(File(legacy, "track2.cache").exists())
        assertTrue(File(legacy, "other.bin").exists())
        assertFalse(File(dir, "partial.tmp").exists())
        assertTrue(File(dir, "span.exo").exists()) // SimpleCache-owned files untouched
        assertTrue(File(dir, "dir.uid").exists())
    }

    @Test
    fun `relocateLegacyFiles no-ops on a missing directory`() {
        CacheService.relocateLegacyFiles(File(tempDir, "does-not-exist"))
        CacheService.relocateLegacyFiles(File(tempDir, "also-missing"))
    }

    // ── initialize reconciliation ───────────────────────────────────────────

    @Test
    fun `initialize pins downloaded tracks and clears stale rows`() = runTest {
        val cached = TrackEntity(id = "t1", title = "T1", isDownloaded = true, cachedFilePath = "/x")
        val stale = TrackEntity(id = "t2", title = "T2", isDownloaded = false)
        coEvery { trackDao.getCachedPaginated(0, 100) } returns listOf(cached, stale)
        coEvery { trackDao.getCachedPaginated(100, 100) } returns emptyList()
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(cachedSpan())
        coEvery { audioCache.getCachedSpans("t2") } returns TreeSet()
        coEvery { trackDao.getTrack("t2") } returns stale
        coEvery { trackDao.update(any()) } just runs

        service.initialize()

        assertTrue(evictor.isPinned("t1"))
        coVerify { trackDao.clearCacheState("t2") }
    }

    @Test
    fun `initialize is idempotent across calls`() = runTest {
        coEvery { trackDao.getCachedPaginated(0, 100) } returns emptyList()
        service.initialize()
        service.initialize()
        coVerify(exactly = 1) { trackDao.getCachedPaginated(0, 100) }
    }

    @Test
    fun `initialize skips rows whose track vanished`() = runTest {
        val stale = TrackEntity(id = "gone", title = "G")
        coEvery { trackDao.getCachedPaginated(0, 100) } returns listOf(stale)
        coEvery { trackDao.getCachedPaginated(100, 100) } returns emptyList()
        coEvery { audioCache.getCachedSpans("gone") } returns TreeSet()
        coEvery { trackDao.getTrack("gone") } returns null

        service.initialize()

        // Targeted UPDATE is a harmless no-op when the row vanished; the old
        // read-then-write path needed an explicit null guard.
        coVerify { trackDao.clearCacheState("gone") }
    }

    @Test
    fun `initialize imports parked legacy files`() = runTest {
        val legacyDir = File(tempDir.parentFile, "${tempDir.name}_legacy").apply { mkdirs() }
        File(legacyDir, "trackA.cache").writeBytes(fakeAudioBytes())
        coEvery { trackDao.getCachedPaginated(0, 100) } returns emptyList()
        coEvery { trackDao.getTrack(any()) } returns null
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returns holeSpan()
        coEvery { audioCache.startFile(any(), any(), any()) } returns File(tempDir, "trackA.span")
        coEvery { audioCache.getCachedSpans(any()) } returns spansOf(cachedSpan(File(tempDir, "trackA.span")))
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        coEvery { trackDao.upsert(any()) } just runs

        service.initialize()

        assertFalse("legacy parking dir must be dropped after import", legacyDir.exists())
        coVerify { trackDao.ensureTrackRow("trackA") }
        coVerify { trackDao.markCachedAsAuto("trackA", any(), any(), any(), any(), any()) }
    }

    // ── clearAutoCache / clearDownloads ─────────────────────────────────────

    @Test
    fun `clearAutoCache removes auto-cached rows and unpinned keys`() = runTest {
        val auto = TrackEntity(id = "a1", title = "A", isDownloaded = false, cachedFilePath = "/x")
        val dl = TrackEntity(id = "d1", title = "D", isDownloaded = true, cachedFilePath = "/y")
        coEvery { trackDao.getCachedPaginated(0, Int.MAX_VALUE) } returns listOf(auto, dl)
        coEvery { trackDao.update(any()) } just runs
        coEvery { waveformRepo.deleteByTrackIds(any()) } just runs
        coEvery { audioCache.keys } returns linkedSetOf("a1", "d1")
        coEvery { audioCache.getContentMetadata("a1") } returns metadataReturning(0L)
        coEvery { audioCache.getContentMetadata("d1") } returns metadataReturning(1L)

        service.clearAutoCache()

        coVerify { audioCache.removeResource("a1") }
        coVerify(exactly = 0) { audioCache.removeResource("d1") } // pinned download untouched
        coVerify { waveformRepo.deleteByTrackIds(listOf("a1")) }
    }

    @Test
    fun `clearAutoCache tolerates cache failures`() = runTest {
        coEvery { trackDao.getCachedPaginated(0, Int.MAX_VALUE) } returns emptyList()
        coEvery { audioCache.keys } throws RuntimeException("boom")
        service.clearAutoCache()
    }

    @Test
    fun `clearDownloads removes downloaded tracks and unpins them`() = runTest {
        val dl = TrackEntity(id = "d1", title = "D", isDownloaded = true, cachedFilePath = "/x")
        coEvery { trackDao.getCachedPaginated(0, Int.MAX_VALUE) } returns listOf(dl)
        coEvery { trackDao.update(any()) } just runs
        coEvery { waveformRepo.deleteByTrackIds(any()) } just runs
        evictor.pin("d1")

        service.clearDownloads()

        coVerify { audioCache.removeResource("d1") }
        assertFalse("download must be unpinned", evictor.isPinned("d1"))
        coVerify { waveformRepo.deleteByTrackIds(listOf("d1")) }
    }

    // ── byte accounting ─────────────────────────────────────────────────────

    @Test
    fun `getDownloadBytes sums downloaded keys and getAutoCacheBytes subtracts`() {
        coEvery { audioCache.keys } returns linkedSetOf("d1", "a1")
        coEvery { audioCache.getContentMetadata("d1") } returns metadataReturning(1L)
        coEvery { audioCache.getContentMetadata("a1") } returns metadataReturning(0L)
        coEvery { audioCache.getCachedBytes("d1", 0, C.LENGTH_UNSET.toLong()) } returns 300L
        coEvery { audioCache.cacheSpace } returns 500L

        assertEquals(300L, service.getDownloadBytes())
        assertEquals(200L, service.getAutoCacheBytes())
    }

    @Test
    fun `getDownloadBytes returns 0 when cache throws`() {
        coEvery { audioCache.keys } throws RuntimeException("boom")
        assertEquals(0L, service.getDownloadBytes())
    }

    @Test
    fun `getTotalBytes returns 0 when cache throws`() {
        coEvery { audioCache.cacheSpace } throws RuntimeException("boom")
        assertEquals(0L, service.getTotalBytes())
    }

    // ── span content-length guard ───────────────────────────────────────────

    @Test
    fun `isStoredInCache rejects spans shorter than the content length`() {
        val span = CacheSpan("t1", 0L, 100L, 0L, File("/fake/span"))
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(span)
        val meta = mockk<ContentMetadata>(relaxed = true)
        every { meta.get(ContentMetadata.KEY_CONTENT_LENGTH, any<Long>()) } returns 200L
        coEvery { audioCache.getContentMetadata("t1") } returns meta

        assertFalse(service.isStoredInCache("t1"))
    }

    // ── markDownloaded failure tolerance ────────────────────────────────────

    @Test
    fun `promoteToDownload pins even when the metadata write fails`() = runTest {
        val auto = TrackEntity(id = "a1", title = "A", isAutoCached = true)
        coEvery { trackDao.getTrack("a1") } returns auto
        coEvery { audioCache.getCachedSpans("a1") } returns spansOf(cachedSpan())
        coEvery { audioCache.getContentMetadata("a1") } returns mockk(relaxed = true)
        coEvery {
            audioCache.applyContentMetadataMutations(
                any(),
                any<androidx.media3.datasource.cache.ContentMetadataMutations>(),
            )
        } throws RuntimeException("boom")
        coEvery { trackDao.promoteAutoCacheToDownload("a1") } returns 1

        assertTrue(service.promoteToDownload("a1"))
        assertTrue("pin must survive metadata failure", evictor.isPinned("a1"))
    }

    // ── writeCachedTrack temp-file failure ──────────────────────────────────

    @Test
    fun `writeCachedTrack aborts when the temp write fails`() = runTest {
        // Make the temp directory path collide with an existing FILE so the
        // FileOutputStream constructor throws → no cache writes happen.
        val blocker = File(tempDir, "collision_tmp").apply { writeBytes(ByteArray(1)) }
        val brokenService = CacheService(trackDao, waveformRepo, File(tempDir, "collision"), audioCache, evictor, mockk(relaxed = true))

        brokenService.writeCachedTrack("t1", ByteArray(5))

        coVerify(exactly = 0) { trackDao.upsert(any()) }
        assertFalse(File(blocker, "t1.tmp").exists())
    }
// ── writeCachedTrackFromFile entity-state combinations ────────────────────

    @Test
    fun `writeCachedTrackFromFile keeps download pin when missing span is replaced by auto-cache`() = runTest {
        val existing = TrackEntity(
            id = "t1",
            title = "T",
            isDownloaded = true,
            isAutoCached = false,
            downloadQuality = "original",
            cachedFormat = "FLAC",
        )
        coEvery { trackDao.getTrack("t1") } returns existing
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returns holeSpan()
        coEvery { audioCache.startFile(any(), any(), any()) } returns File(tempDir, "t1.span")
        // No local span before import: missing is not poison, so the pin stays.
        coEvery { audioCache.getCachedSpans("t1") } returns TreeSet()
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        coEvery { trackDao.upsert(any()) } just runs
        val source = File(tempDir, "src-dl.tmp").apply { writeBytes(fakeAudioBytes()) }

        val ok = service.writeCachedTrackFromFile("t1", source, isDownload = false)

        assertTrue(ok)
        coVerify { trackDao.markCachedAsAuto("t1", any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsAutoReplacingDownload("t1", any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsDownload(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `writeCachedTrackFromFile demotes download metadata when poison span is replaced by auto-cache`() = runTest {
        val existing = TrackEntity(id = "t1", title = "T", isDownloaded = true, isAutoCached = false)
        val poisonFile = File(tempDir, "t1.poison").apply { writeBytes(ByteArray(64) { 1 }) }
        coEvery { trackDao.getTrack("t1") } returns existing
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returns holeSpan()
        coEvery { audioCache.startFile(any(), any(), any()) } returns File(tempDir, "t1.span")
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(
            CacheSpan("t1", 0L, poisonFile.length(), 0L, poisonFile),
        )
        val meta = mockk<ContentMetadata>(relaxed = true)
        every { meta.get(ContentMetadata.KEY_CONTENT_LENGTH, any<Long>()) } returns C.LENGTH_UNSET.toLong()
        coEvery { audioCache.getContentMetadata(any()) } returns meta
        coEvery { trackDao.upsert(any()) } just runs
        val source = File(tempDir, "src-poison.tmp").apply { writeBytes(fakeAudioBytes()) }

        val ok = service.writeCachedTrackFromFile("t1", source, isDownload = false)

        assertTrue(ok)
        coVerify { trackDao.markCachedAsAutoReplacingDownload("t1", any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsAuto("t1", any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { trackDao.markCachedAsDownload(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `writeCachedTrackFromFile marks auto-cached when nothing was downloaded before`() = runTest {
        val existing = TrackEntity(id = "t1", title = "T", isDownloaded = false, isAutoCached = false)
        coEvery { trackDao.getTrack("t1") } returns existing
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returns holeSpan()
        coEvery { audioCache.startFile(any(), any(), any()) } returns File(tempDir, "t1.span")
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(cachedSpan(File(tempDir, "t1.span")))
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        coEvery { trackDao.upsert(any()) } just runs
        val source = File(tempDir, "src-auto.tmp").apply { writeBytes(fakeAudioBytes()) }

        service.writeCachedTrackFromFile("t1", source, isDownload = false)

        coVerify { trackDao.markCachedAsAuto("t1", any(), any(), any(), any(), any()) }
    }

    // ── importIntoCache lock/busy/exception paths ───────────────────────────

    @Test
    fun `import aborts when the write lock is taken after the probe`() = runTest {
        val probe = holeSpan()
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returnsMany listOf(probe, null)
        val source = File(tempDir, "busy.tmp").apply { writeBytes(fakeAudioBytes()) }

        val ok = service.writeCachedTrackFromFile("t1", source, isDownload = false)

        assertFalse(ok)
        assertFalse(source.exists())
        coVerify(exactly = 0) { trackDao.upsert(any()) }
    }

    @Test
    fun `import returns true when content reappeared as cached`() = runTest {
        val probe = holeSpan()
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returnsMany listOf(probe, cachedSpan())
        val source = File(tempDir, "reappeared.tmp").apply { writeBytes(fakeAudioBytes()) }

        val ok = service.writeCachedTrackFromFile("t1", source, isDownload = false)

        assertTrue("content already cached counts as success", ok)
        coVerify { audioCache.releaseHoleSpan(any()) }
    }

    @Test
    fun `download import that reappeared as cached retries instead of recording temp metadata`() = runTest {
        val probe = holeSpan()
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returnsMany listOf(probe, cachedSpan())
        val source = File(tempDir, "already-download.tmp").apply { writeBytes(fakeAudioBytes()) }

        val outcome = service.writeCachedTrackFromFileDetailed("t1", source, isDownload = true)

        assertEquals(CacheWriteOutcome.BUSY, outcome)
        assertFalse(source.exists())
        coVerify(exactly = 0) { trackDao.markCachedAsDownload(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { trackDao.ensureTrackRow(any()) }
        assertFalse(evictor.isPinned("t1"))
    }

    @Test
    fun `auto-cache already-cached import leaves existing track metadata untouched`() = runTest {
        val probe = holeSpan()
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returnsMany listOf(probe, cachedSpan())
        val source = File(tempDir, "already-auto.tmp").apply { writeBytes(fakeAudioBytes()) }

        val outcome = service.writeCachedTrackFromFileDetailed("t1", source, isDownload = false)

        assertEquals(CacheWriteOutcome.OK_ALREADY_CACHED, outcome)
        assertFalse(source.exists())
        coVerify(exactly = 0) { trackDao.markCachedAsAuto(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { trackDao.ensureTrackRow(any()) }
    }

    @Test
    fun `import replaces partial cached span without releasing it as a hole`() = runTest {
        val partial = cachedSpan(File(tempDir, "partial.span"))
        val writeHole = holeSpan()
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returnsMany listOf(partial, writeHole)
        coEvery { audioCache.startFile(any(), any(), any()) } returns File(tempDir, "complete.span")
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(cachedSpan(File(tempDir, "complete.span")))
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns null
        coEvery { trackDao.upsert(any()) } just runs
        val source = File(tempDir, "partial-replacement.tmp").apply { writeBytes(fakeAudioBytes()) }

        val ok = service.writeCachedTrackFromFile("t1", source, isDownload = false)

        assertTrue("partial cache must be replaceable by completed download", ok)
        coVerify(exactly = 1) { audioCache.releaseHoleSpan(writeHole) }
        coVerify(exactly = 0) { audioCache.releaseHoleSpan(partial) }
        coVerify { audioCache.removeResource("t1") }
    }

    @Test
    fun `failed replacement import restores the previous download bytes`() = runTest {
        val oldBytes = fakeAudioBytes()
        val oldFile = File(tempDir, "old-download.span").apply { writeBytes(oldBytes) }
        val probe = cachedSpan(oldFile)
        val restoreProbe = holeSpan()
        val restoreWrite = holeSpan()
        val restored = File(tempDir, "restored.span")
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returnsMany listOf(
            probe,
            null,
            restoreProbe,
            restoreWrite,
        )
        var removed = false
        coEvery { audioCache.removeResource("t1") } answers { removed = true }
        coEvery { audioCache.getCachedSpans("t1") } answers {
            when {
                removed && restored.exists() -> spansOf(cachedSpan(restored))
                removed -> TreeSet()
                else -> spansOf(probe)
            }
        }
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        coEvery { audioCache.startFile(any(), any(), any()) } returns restored
        every { audioCache.applyContentMetadataMutations(any(), any()) } returns Unit
        every { audioCache.commitFile(any(), any()) } returns Unit
        val source = File(tempDir, "replacement.tmp").apply { writeBytes(fakeAudioBytes(fill = 0x55)) }

        val outcome = service.writeCachedTrackFromFileDetailed("t1", source, isDownload = true)

        assertEquals(CacheWriteOutcome.BUSY, outcome)
        assertTrue(restored.exists())
        assertArrayEquals(oldBytes, restored.readBytes())
        coVerify(exactly = 0) { trackDao.markCachedAsDownload(any(), any(), any(), any(), any(), any()) }
        assertFalse(File(service.tempDirectory, "t1.replace.bak").exists())
    }

    @Test
    fun `import swallows cache exceptions and deletes the source`() = runTest {
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } throws RuntimeException("cache broken")
        val source = File(tempDir, "crash.tmp").apply { writeBytes(fakeAudioBytes()) }

        val ok = service.writeCachedTrackFromFile("t1", source, isDownload = false)

        assertFalse(ok)
        assertFalse(source.exists())
    }

    @Test
    fun `import tolerates hole-span release failure in finally`() = runTest {
        val probe = holeSpan()
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returnsMany listOf(probe, holeSpan())
        // First release (probe) succeeds; the finally-block release throws
        var releaseCount = 0
        coEvery { audioCache.releaseHoleSpan(any()) } answers {
            releaseCount++
            if (releaseCount == 2) throw RuntimeException("release broken")
        }
        coEvery { audioCache.startFile(any(), any(), any()) } returns File(tempDir, "t1.span")
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(cachedSpan(File(tempDir, "t1.span")))
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns null
        coEvery { trackDao.upsert(any()) } just runs
        val source = File(tempDir, "release.tmp").apply { writeBytes(fakeAudioBytes()) }

        val ok = service.writeCachedTrackFromFile("t1", source, isDownload = false)

        assertTrue(ok)
    }

    // ── getSpanFile predicate / getCachedPath ───────────────────────────────

    @Test
    fun `isStoredInCache rejects cached spans without a file`() {
        val span = CacheSpan("t1", 0L, 100L, 0L, null) // isCached but file == null
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(span)
        assertFalse(service.isStoredInCache("t1"))
    }

    @Test
    fun `getCachedPath returns null when the span file is missing on disk`() = runTest {
        val missing = File(tempDir, "no-such-span")
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(cachedSpan(missing))
        coEvery { audioCache.getContentMetadata("t1") } returns mockk(relaxed = true)
        assertNull(service.getCachedPath("t1"))
    }

    // ── legacy import details ───────────────────────────────────────────────

    @Test
    fun `relocateLegacyFiles no-ops when nothing to relocate`() {
        val dir = File(tempDir, "cache-empty").apply { mkdirs() }
        File(dir, "span.exo").writeBytes(ByteArray(1))
        CacheService.relocateLegacyFiles(dir)
        assertFalse(File(dir.parentFile, "cache-empty_legacy").exists())
    }

    @Test
    fun `initialize skips legacy import when the parking path is not a directory`() = runTest {
        val legacyFile = File(tempDir.parentFile, "${tempDir.name}_legacy").apply { writeBytes(ByteArray(1)) }
        coEvery { trackDao.getCachedPaginated(0, 100) } returns emptyList()
        service.initialize()
        coVerify(exactly = 0) { trackDao.upsert(any()) }
        legacyFile.delete()
    }

    @Test
    fun `initialize imports a legacy download as pinned`() = runTest {
        val legacyDir = File(tempDir.parentFile, "${tempDir.name}_legacy").apply { mkdirs() }
        File(legacyDir, "trackD.cache").writeBytes(fakeAudioBytes())
        coEvery { trackDao.getCachedPaginated(0, 100) } returns emptyList()
        coEvery { trackDao.getTrack(any()) } returns TrackEntity(id = "trackD", title = "D", isDownloaded = true)
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returns holeSpan()
        coEvery { audioCache.startFile(any(), any(), any()) } returns File(tempDir, "trackD.span")
        coEvery { audioCache.getCachedSpans(any()) } returns spansOf(cachedSpan(File(tempDir, "trackD.span")))
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        coEvery { trackDao.upsert(any()) } just runs

        service.initialize()

        assertTrue("legacy download must be pinned", evictor.isPinned("trackD"))
        legacyDir.deleteRecursively()
    }

    // ── promoteToDownload edge ──────────────────────────────────────────────

    @Test
    fun `promoteToDownload returns false when the track row is missing`() = runTest {
        coEvery { trackDao.getTrack("ghost") } returns null
        assertFalse(service.promoteToDownload("ghost"))
    }

    @Test
    fun `isStoredInCache ignores hole spans`() {
        val hole = CacheSpan("t1", 0L, 10L) // hole span → isCached == false
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(hole)
        assertFalse(service.isStoredInCache("t1"))
    }

    // ── ADR-0197: container format + quality level recorded on write ────────

    private fun stubSuccessfulImport(trackId: String) {
        val created = File(tempDir, "$trackId.span")
        coEvery { trackDao.getTrack(trackId) } returns TrackEntity(id = trackId, title = "T")
        coEvery { audioCache.keys } returns linkedSetOf(trackId)
        coEvery { audioCache.startReadWriteNonBlocking(any(), any(), any()) } returns holeSpan()
        coEvery { audioCache.startFile(any(), any(), any()) } answers {
            created
        }
        coEvery { audioCache.getCachedSpans(trackId) } returns spansOf(cachedSpan(created))
        coEvery { audioCache.getContentMetadata(any()) } returns mockk(relaxed = true)
        every { audioCache.applyContentMetadataMutations(any(), any()) } returns Unit
        coEvery { trackDao.upsert(any()) } just runs
    }

    private fun flacBytes(size: Int = AudioCacheValidation.MIN_CACHED_AUDIO_BYTES.toInt()): ByteArray =
        ByteArray(size) { 0x7F }.also { bytes ->
            bytes[0] = 'f'.code.toByte()
            bytes[1] = 'L'.code.toByte()
            bytes[2] = 'a'.code.toByte()
            bytes[3] = 'C'.code.toByte()
        }

    @Test
    fun `download write records detected codec and explicit requested level`() = runTest {
        stubSuccessfulImport("flac1")
        val source = File(tempDir, "flac1.tmp").apply { writeBytes(flacBytes()) }

        val outcome = service.writeCachedTrackFromFileDetailed(
            "flac1",
            source,
            isDownload = true,
            requestedQuality = "original",
        )

        assertTrue(outcome.isSuccess())
        coVerify {
            trackDao.markCachedAsDownload(
                trackId = "flac1",
                path = any(),
                size = flacBytes().size,
                cachedAt = any(),
                cachedFormat = "FLAC",
                downloadQuality = "original",
            )
        }
    }

    @Test
    fun `download write without explicit level falls back to current setting`() = runTest {
        val store: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
        every { store.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "standard"
        service = CacheService(trackDao, waveformRepo, tempDir, audioCache, evictor, store)
        stubSuccessfulImport("dl2")
        val source = File(tempDir, "dl2.tmp").apply { writeBytes(fakeAudioBytes()) }

        val outcome = service.writeCachedTrackFromFileDetailed("dl2", source, isDownload = true)

        assertTrue(outcome.isSuccess())
        coVerify {
            trackDao.markCachedAsDownload(
                trackId = "dl2",
                path = any(),
                size = any(),
                cachedAt = any(),
                cachedFormat = "MP3",
                downloadQuality = "standard",
            )
        }
    }

    @Test
    fun `download write falls back to Original when setting is unknown`() = runTest {
        val store: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
        every { store.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "bogus"
        service = CacheService(trackDao, waveformRepo, tempDir, audioCache, evictor, store)
        stubSuccessfulImport("dl3")
        val source = File(tempDir, "dl3.tmp").apply { writeBytes(fakeAudioBytes()) }

        val outcome = service.writeCachedTrackFromFileDetailed("dl3", source, isDownload = true)

        assertTrue(outcome.isSuccess())
        coVerify {
            trackDao.markCachedAsDownload(
                trackId = "dl3",
                path = any(),
                size = any(),
                cachedAt = any(),
                cachedFormat = "MP3",
                downloadQuality = "original",
            )
        }
    }

    @Test
    fun `stream auto-cache write records stream baseline HIGH and ignores setting`() = runTest {
        val store: com.lucasdss.ftpmusic.app.data.security.SecureStorage = mockk(relaxed = true)
        every { store.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "saver"
        service = CacheService(trackDao, waveformRepo, tempDir, audioCache, evictor, store)
        stubSuccessfulImport("auto1")
        val source = File(tempDir, "auto1.tmp").apply { writeBytes(flacBytes()) }

        val outcome = service.writeCachedTrackFromFileDetailed("auto1", source, isDownload = false)

        assertTrue(outcome.isSuccess())
        coVerify {
            trackDao.markCachedAsAuto(
                trackId = "auto1",
                path = any(),
                size = any(),
                cachedAt = any(),
                cachedFormat = "FLAC",
                downloadQuality = "high",
            )
        }
    }

    @Test
    fun `auto-cache write with explicit requested level records that level`() = runTest {
        stubSuccessfulImport("auto2")
        val source = File(tempDir, "auto2.tmp").apply { writeBytes(fakeAudioBytes()) }

        val outcome = service.writeCachedTrackFromFileDetailed(
            "auto2",
            source,
            isDownload = false,
            requestedQuality = "saver",
        )

        assertTrue(outcome.isSuccess())
        coVerify {
            trackDao.markCachedAsAuto(
                trackId = "auto2",
                path = any(),
                size = any(),
                cachedAt = any(),
                cachedFormat = "MP3",
                downloadQuality = "saver",
            )
        }
    }

    @Test
    fun `near-miss audio header writes cache but records null format`() = runTest {
        stubSuccessfulImport("odd1")
        // "ftyp" at offset 4 is the M4A/MP4 signature checked by codecOf, but
        // hasAudioMagic also requires an audio container. A real payload with
        // a near-miss header (e.g. an ID3 prefix without numeric version) is
        // what the null branch covers; use a plain 0x7F header: classify() is
        // UNKNOWN rather than POISON, so it is cached without a codec token.
        val bytes = ByteArray(AudioCacheValidation.MIN_CACHED_AUDIO_BYTES.toInt()) { 0x7F }
        val source = File(tempDir, "odd1.tmp").apply { writeBytes(bytes) }

        val outcome = service.writeCachedTrackFromFileDetailed("odd1", source, isDownload = true)

        assertTrue(outcome.isSuccess())
        coVerify {
            trackDao.markCachedAsDownload(
                trackId = "odd1",
                path = any(),
                size = bytes.size,
                cachedAt = any(),
                cachedFormat = null,
                downloadQuality = "original",
            )
        }
    }

    @Test
    fun `codec is recorded for m4a ftyp header`() = runTest {
        stubSuccessfulImport("m4a1")
        val bytes = ByteArray(AudioCacheValidation.MIN_CACHED_AUDIO_BYTES.toInt()) { 0x7F }.also { b ->
            b[4] = 'f'.code.toByte()
            b[5] = 't'.code.toByte()
            b[6] = 'y'.code.toByte()
            b[7] = 'p'.code.toByte()
        }
        val source = File(tempDir, "m4a1.tmp").apply { writeBytes(bytes) }
        val dbgOut = service.writeCachedTrackFromFileDetailed("m4a1", source, isDownload = true)
        assertTrue(dbgOut.isSuccess())
        coVerify {
            trackDao.markCachedAsDownload(
                trackId = "m4a1",
                path = any(),
                size = any(),
                cachedAt = any(),
                cachedFormat = "M4A",
                downloadQuality = any(),
            )
        }
    }

    @Test
    fun `isStoredInCache skips the length check when content length is unset`() {
        val span = CacheSpan("t1", 0L, 100L, 0L, File("/fake/span"))
        coEvery { audioCache.getCachedSpans("t1") } returns spansOf(span)
        val meta = mockk<ContentMetadata>(relaxed = true)
        every { meta.get(ContentMetadata.KEY_CONTENT_LENGTH, any<Long>()) } returns C.LENGTH_UNSET.toLong()
        coEvery { audioCache.getContentMetadata("t1") } returns meta
        assertTrue(service.isStoredInCache("t1"))
    }
}
