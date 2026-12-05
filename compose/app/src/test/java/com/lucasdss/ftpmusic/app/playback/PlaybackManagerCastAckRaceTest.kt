package com.lucasdss.ftpmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.QueueJournalDao
import com.lucasdss.ftpmusic.app.data.model.Track
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * One optimistic snapshot: an older Cast ack must not roll back a newer edit.
 */
class PlaybackManagerCastAckRaceTest {

    private val mockAppContext: android.app.Application = mockk(relaxed = true)
    private val mockPlayer: Player = mockk(relaxed = true)
    private val queueManager = QueueManager(mockk())
    private val mockPersistenceManager: QueuePersistenceManager = mockk(relaxed = true)
    private val mockOfflineModeManager: OfflineModeManager = mockk(relaxed = true)
    private val mockDownloadManager: DownloadManager = mockk(relaxed = true)
    private val castPreferences: CastPreferences = mockk(relaxed = true)
    private val mockQueueJournalDao: QueueJournalDao = mockk(relaxed = true)

    private fun manager(): PlaybackManager = PlaybackManager(
        queueManager,
        mockPersistenceManager,
        mockOfflineModeManager,
        mockDownloadManager,
        castPreferences,
        mockAppContext,
        mockQueueJournalDao,
    )

    @Before
    fun setup() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns Uri.EMPTY
        PlayerHolder.player = mockPlayer
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
    }

    @After
    fun teardown() {
        unmockkStatic(Uri::class)
        PlayerHolder.player = null
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
    }

    @Test
    fun onCastCommandAck_olderFailAfterNewerEdit_keepsNewerQueue() {
        val m = manager()
        val base = listOf(
            Track("a", "A", duration = 100),
            Track("b", "B", duration = 100),
        )
        assertTrue(
            m.restoreQueue(
                base,
                listOf("http://s/a", "http://s/b"),
                startIndex = 0,
            ),
        )
        assertEquals(listOf("a", "b"), m.currentQueueMediaIdList())

        PlayerHolder.isCasting = true
        val exo = mockk<Player>(relaxed = true)
        PlayerHolder.exoPlayer = exo
        every { mockPlayer.currentMediaItem } returns
            MediaItem.Builder().setMediaId("a").setUri("http://s/a").build()
        every { mockPlayer.currentMediaItemIndex } returns 0
        every { mockPlayer.mediaItemCount } returns 2

        m.playNext(Track("n", "Next", duration = 100), "http://s/n")
        val playNextRev = m.getLastQueueSnapshot()!!.revision
        assertEquals(1L, playNextRev)

        m.addToQueue(Track("q", "Queued", duration = 100), "http://s/q")
        val addRev = m.getLastQueueSnapshot()!!.revision
        assertEquals(2L, addRev)
        val afterEdit = m.currentQueueMediaIdList()
        assertEquals(listOf("a", "n", "q", "b"), afterEdit)

        clearMocks(exo, answers = false, recordedCalls = true)
        m.onCastCommandAck(playNextRev, success = false)

        assertEquals(afterEdit, m.currentQueueMediaIdList())
        assertEquals(addRev, m.getLastQueueSnapshot()?.revision)
        verify(exactly = 0) { exo.setMediaItems(any(), any(), any()) }
    }
}
