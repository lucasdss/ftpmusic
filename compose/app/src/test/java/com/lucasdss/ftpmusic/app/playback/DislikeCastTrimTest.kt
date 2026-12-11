package com.lucasdss.ftpmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.QueueJournalDao
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DislikeCastTrimTest {
    private val player: Player = mockk(relaxed = true)

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns Uri.EMPTY
        PlayerHolder.player = player
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
        every { player.currentMediaItem } returns null
        every { player.currentMediaItemIndex } returns 0
        every { player.mediaItemCount } returns 2
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
        PlayerHolder.player = null
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
    }

    @Test
    fun `cast dislike trim removes later entries and does not reload the receiver`() {
        val manager = PlaybackManager(
            QueueManager(mockk(relaxed = true)),
            mockk(relaxed = true),
            mockk<OfflineModeManager>(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk<QueueJournalDao>(relaxed = true),
        )
        val current = MediaItem.Builder().setMediaId("t1").setUri("http://x/t1").build()
        val tail = MediaItem.Builder().setMediaId("t2").setUri("http://x/t2").build().withAutoplay(true)
        manager.adoptPlayerTimelineAsContext(listOf(current, tail), startIndex = 0, sourceName = "Mix")
        every { player.currentMediaItem } returns current
        PlayerHolder.isCasting = true
        val actions = mutableListOf<CastQueueAction>()
        manager.castQueueListener = { actions.add(it) }

        manager.removeLaterAutoplayMatches(DislikeBan.Track("t2"), null)

        assertTrue(actions.single() is CastQueueAction.RemoveAll)
        assertTrue(actions.none { it is CastQueueAction.ClearAndPlay })
    }
}
