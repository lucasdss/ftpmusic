package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import com.lucasdss.ftpmusic.app.data.cache.AudioCacheValidation
import com.lucasdss.ftpmusic.app.data.cache.CacheSpanState
import com.lucasdss.ftpmusic.app.data.cache.fakeAudioBytes
import com.lucasdss.ftpmusic.app.data.cache.subsonicErrorJsonBytes
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Poison span + FLAG_IGNORE_CACHE_ON_ERROR while offline must not succeed via
 * upstream. Evict only on LOCAL_FAULT, then play the next cached index or stop
 * when the remainder is empty.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CorruptSpanOfflineDoesNotFallThroughToNetworkTest {

    private var stack: OfflineCachePlaybackStack? = null

    @Before
    fun setUp() {
        stack = OfflineCachePlaybackStack.open()
    }

    @After
    fun tearDown() {
        stack?.release()
        stack = null
    }

    @Test
    fun `poison span offline does not fall through and next cached index plays`() = runBlocking {
        val playback = stack!!
        val poisonId = "poison-track"
        val nextId = "next-track"
        val poison = ByteArray(AudioCacheValidation.MIN_CACHED_AUDIO_BYTES.toInt())
        subsonicErrorJsonBytes().copyInto(poison)
        val nextAudio = fakeAudioBytes()
        playback.plant(poisonId, poison)
        playback.plant(nextId, nextAudio)
        playback.offline.enable()
        assertTrue(playback.offline.isQueueEnabled())
        assertEquals(CacheSpanState.UNPLAYABLE, playback.service.spanState(poisonId))
        assertEquals(CacheSpanState.PLAYABLE, playback.service.spanState(nextId))

        val poisoned = playback.newDataSource()
        try {
            poisoned.open(playback.streamSpec(poisonId))
            assertArrayEquals(poison, readToEnd(poisoned))
        } finally {
            poisoned.close()
        }
        assertEquals(0, playback.opens.get())

        // Offline block is NETWORK even when the span is poison — do not evict.
        val blocked = evictIfLocalFault(
            playback,
            poisonId,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            CacheSpanState.UNPLAYABLE,
            "Offline mode — network blocked",
        )
        assertEquals(SourceErrorKind.NETWORK, blocked)
        assertEquals(CacheSpanState.UNPLAYABLE, playback.service.spanState(poisonId))

        // Delete the span so CacheDataSource cannot satisfy the read from disk.
        // FLAG_IGNORE_CACHE_ON_ERROR (and a hole span) open upstream; offline
        // must fail that open before the HTTP source is used.
        val spanFile = playback.spanFile(poisonId)
        assertNotNull(spanFile)
        assertTrue(spanFile!!.delete())
        val first = openFailure(poisoned, playback, poisonId)
        assertTrue(first.messages(), first.messages().contains("Offline mode"))
        assertEquals(0, playback.opens.get())
        val second = openFailure(poisoned, playback, poisonId)
        assertTrue(second.messages(), second.messages().contains("Offline mode"))
        assertEquals(0, playback.opens.get())

        val fault = evictIfLocalFault(
            playback,
            poisonId,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            CacheSpanState.UNPLAYABLE,
            null,
        )
        assertEquals(SourceErrorKind.LOCAL_FAULT, fault)
        assertEquals(CacheSpanState.NONE, playback.service.spanState(poisonId))
        assertEquals(CacheSpanState.PLAYABLE, playback.service.spanState(nextId))

        val kept = evictIfLocalFault(
            playback,
            nextId,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            CacheSpanState.PLAYABLE,
            null,
        )
        assertEquals(SourceErrorKind.UNKNOWN, kept)
        assertEquals(CacheSpanState.PLAYABLE, playback.service.spanState(nextId))

        val ids = listOf(poisonId, nextId)
        val cached = { id: String -> playback.service.hasPlayableSpan(id) }
        assertEquals(
            1,
            findNextCachedIndex(0, ids.size, { ids[it] }, cached),
        )
        val next = playback.newDataSource()
        try {
            next.open(playback.streamSpec(nextId))
            assertArrayEquals(nextAudio, readToEnd(next))
        } finally {
            next.close()
        }
        assertEquals(0, playback.opens.get())
        assertNull(
            "empty remainder stops",
            findNextCachedIndex(1, ids.size, { ids[it] }, cached),
        )
        assertNull(
            findNextCachedIndex(0, 1, { poisonId }, cached),
        )
    }

    private fun openFailure(
        source: DataSource,
        playback: OfflineCachePlaybackStack,
        trackId: String,
    ): Throwable {
        try {
            source.open(playback.streamSpec(trackId))
        } catch (thrown: IOException) {
            return thrown
        } finally {
            runCatching { source.close() }
        }
        error("open succeeded for $trackId")
    }

    /** Same gate as MediaService.handleSkipNext: removeCached only for LOCAL_FAULT. */
    private suspend fun evictIfLocalFault(
        playback: OfflineCachePlaybackStack,
        trackId: String,
        errorCode: Int,
        span: CacheSpanState,
        causeMessage: String?,
    ): SourceErrorKind {
        val kind = classifySourceError(
            errorCode = errorCode,
            httpCode = null,
            causeName = null,
            span = span,
            causeMessage = causeMessage,
        )
        if (kind == SourceErrorKind.LOCAL_FAULT) {
            playback.service.removeCached(trackId)
        }
        return kind
    }
}
