package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.data.cache.fakeAudioBytes
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Playback cache stack as MediaService wires it (~2498): a full span is served
 * from disk while offline, and a miss fails in OfflineAwareHttpDataSource
 * before the upstream HTTP source opens.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CacheHitBypassesUpstreamWhenOfflineTest {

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
    fun `full span plays and upstream open count is 0 while offline`() {
        val playback = stack!!
        val trackId = "hit-track"
        val audio = fakeAudioBytes()
        playback.plant(trackId, audio)
        playback.offline.enable()
        assertTrue(playback.offline.isQueueEnabled())

        val source = playback.newDataSource()
        try {
            source.open(playback.streamSpec(trackId))
            val played = readToEnd(source)
            assertArrayEquals(audio, played)
        } finally {
            source.close()
        }
        assertEquals(0, playback.opens.get())
        assertTrue(playback.offline.isQueueEnabled())
    }

    @Test
    fun `cache miss throws Offline mode and upstream open stays 0`() {
        val playback = stack!!
        playback.offline.enable()
        assertTrue(playback.offline.isQueueEnabled())

        val source = playback.newDataSource()
        try {
            val err = assertThrows(IOException::class.java) {
                source.open(playback.streamSpec("missing-track"))
            }
            assertTrue(err.messages().contains("Offline mode"))
        } finally {
            source.close()
        }
        assertEquals(0, playback.opens.get())
    }
}
