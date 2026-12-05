package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.session.MediaSession
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.party.PartyHostState
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.party.PartySessionController
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.ExecutionException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MediaSessionCallbackPartyTest {

    @Test
    fun startListenAlongFailsFutureAndDoesNotReplaceQueue() {
        val controller = controller(PartyHostState())
        coEvery {
            controller.startParty(
                displayName = any(),
                listeningMode = any(),
            )
        } returns PartyHostState(active = true, listeningMode = PartyListeningMode.ListenAlong)
        val playback = mockk<PlaybackManager>(relaxed = true)
        val callback = callback(controller, playback)

        try {
            callback.onSetMediaItems(
                mockk(relaxed = true),
                mockk(relaxed = true),
                listOf(item(AutoBrowseIds.PARTY_START_LISTEN_ALONG)),
                0,
                0L,
            ).get()
            fail("future must fail so Media3 does not replace the playing timeline")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is IllegalStateException)
            assertTrue(e.cause?.message?.contains("Party start") == true)
        }

        coVerify(exactly = 1) {
            controller.startParty(
                displayName = "Host",
                listeningMode = PartyListeningMode.ListenAlong,
            )
        }
        verify(exactly = 0) { playback.mergedMediaItems() }
        verify(exactly = 0) { playback.playQueueItem(any()) }
    }

    @Test
    fun startHostSpeakerFailsFutureAndDoesNotReplaceQueue() {
        val controller = controller(PartyHostState())
        coEvery {
            controller.startParty(displayName = any(), listeningMode = any())
        } returns PartyHostState(active = true, listeningMode = PartyListeningMode.HostSpeaker)
        val playback = mockk<PlaybackManager>(relaxed = true)
        val callback = callback(controller, playback)

        try {
            callback.onSetMediaItems(
                mockk(relaxed = true),
                mockk(relaxed = true),
                listOf(item(AutoBrowseIds.PARTY_START_HOST_SPEAKER)),
                0,
                0L,
            ).get()
            fail("future must fail so Media3 does not replace the playing timeline")
        } catch (_: ExecutionException) {
            // Failed future — queue stays seated.
        }

        coVerify(exactly = 1) {
            controller.startParty(
                displayName = "Host",
                listeningMode = PartyListeningMode.HostSpeaker,
            )
        }
        verify(exactly = 0) { playback.mergedMediaItems() }
    }

    @Test
    fun activePartyDoesNotStartAgain() {
        val flow = MutableStateFlow(PartyHostState(active = true, joinCode = "1234"))
        val controller = mockk<PartySessionController>(relaxed = true)
        every { controller.state } returns flow
        coEvery {
            controller.startParty(displayName = any(), listeningMode = any())
        } returns PartyHostState(active = true)
        val callback = callback(controller, mockk(relaxed = true))
        val ids = listOf(
            AutoBrowseIds.PARTY_START_LISTEN_ALONG,
            AutoBrowseIds.PARTY_START_HOST_SPEAKER,
        )
        for (id in ids) {
            assertFutureFails(callback, id)
        }
        flow.value = PartyHostState(starting = true)
        for (id in ids) {
            assertFutureFails(callback, id)
        }
        coVerify(exactly = 0) {
            controller.startParty(displayName = any(), listeningMode = any())
        }
    }

    @Test
    fun addPartyIdsReturnsEmpty() {
        val callback = callback(controller = null, playback = null)
        for (id in listOf(
            AutoBrowseIds.PARTY,
            AutoBrowseIds.PARTY_START_LISTEN_ALONG,
            AutoBrowseIds.PARTY_START_HOST_SPEAKER,
            AutoBrowseIds.PARTY_ACTIVE_INFO,
        )) {
            val added = callback.onAddMediaItems(
                mockk(relaxed = true),
                mockk(relaxed = true),
                listOf(item(id)),
            ).get()
            assertEquals(emptyList<MediaItem>(), added)
        }
    }

    @Test
    fun partyChildrenFollowHostState() {
        val flow = MutableStateFlow(PartyHostState())
        val controller = mockk<PartySessionController>(relaxed = true)
        every { controller.state } returns flow
        val callback = callback(controller, playback = null)

        val idle = children(callback, AutoBrowseIds.PARTY)
        assertEquals(
            listOf(
                AutoBrowseIds.PARTY_START_LISTEN_ALONG,
                AutoBrowseIds.PARTY_START_HOST_SPEAKER,
            ),
            idle.map { it.mediaId },
        )

        flow.value = PartyHostState(active = true, joinCode = "AB12")
        val live = children(callback, AutoBrowseIds.PARTY)
        assertEquals(listOf(AutoBrowseIds.PARTY_ACTIVE_INFO), live.map { it.mediaId })
        assertEquals("Join code AB12", live.single().mediaMetadata.title.toString())

        flow.value = PartyHostState(starting = true)
        val starting = children(callback, AutoBrowseIds.PARTY)
        assertEquals(listOf(AutoBrowseIds.PARTY_ACTIVE_INFO), starting.map { it.mediaId })
        assertEquals("Starting party…", starting.single().mediaMetadata.title.toString())

        val rootPage1 = children(callback, AutoBrowseIds.ROOT, page = 1)
        assertFalse(rootPage1.any { it.mediaId == AutoBrowseIds.PARTY })
        assertEquals(11, rootPage1.size)
    }

    private fun assertFutureFails(callback: MediaSessionCallback, mediaId: String) {
        try {
            callback.onSetMediaItems(
                mockk(relaxed = true),
                mockk(relaxed = true),
                listOf(item(mediaId)),
                0,
                0L,
            ).get()
            fail("future must fail for $mediaId")
        } catch (_: ExecutionException) {
            // expected — Media3 must not apply a timeline
        } catch (e: CancellationException) {
            val cause = e.cause
            assertTrue(cause == null || cause is IllegalStateException || cause is CancellationException)
        }
    }

    private fun children(
        callback: MediaSessionCallback,
        parentId: String,
        page: Int = 0,
    ): List<MediaItem> {
        val result = callback.onGetChildren(
            mockk(relaxed = true),
            mockk(relaxed = true),
            parentId,
            page,
            50,
            null,
        ).get()
        return result.value.orEmpty()
    }

    private fun item(mediaId: String): MediaItem = MediaItem.Builder().setMediaId(mediaId).build()

    private fun controller(state: PartyHostState): PartySessionController {
        val controller = mockk<PartySessionController>(relaxed = true)
        every { controller.state } returns MutableStateFlow(state)
        return controller
    }

    private fun callback(
        controller: PartySessionController?,
        playback: PlaybackManager?,
    ): MediaSessionCallback = MediaSessionCallback(
        trackDao = mockk(relaxed = true),
        metadataDao = mockk(relaxed = true),
        authHelper = SubsonicAuthHelper(),
        api = mockk<SubsonicApi>(relaxed = true),
        playlistDao = mockk(relaxed = true),
        playbackManager = playback,
        partySessionController = controller,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        mainDispatcher = Dispatchers.Unconfined,
    )
}
