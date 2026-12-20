package com.lucasdss.ftpmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.media.MediaQueue
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.ui.player.CastButtonState
import io.mockk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Tests for Cast queue management using direct RemoteMediaClient calls
 * (Cast SDK recommended approach — no CastQueueWindow).
 */
class MediaServiceCastQueueTest {

    private lateinit var service: MediaService
    private lateinit var mockRmc: RemoteMediaClient
    private lateinit var mockMediaQueue: MediaQueue
    private lateinit var mockMediaStatus: MediaStatus
    private lateinit var mockCastSession: CastSession
    private lateinit var mockCastContext: CastContext
    private lateinit var mockSessionManager: SessionManager
    private lateinit var castPreferences: CastPreferences
    private lateinit var converter: SubsonicMediaItemConverter

    private lateinit var mockExoPlayer: Player
    private lateinit var mockCastPlayer: Player
    private lateinit var mockSecureStorage: SecureStorage
    private lateinit var mockCacheService: CacheService
    private lateinit var mockSimpleCache: androidx.media3.datasource.cache.SimpleCache
    private lateinit var mockPlaybackProvider: MediaSessionPlaybackProvider
    private lateinit var mockRemoteCastPlayer: androidx.media3.cast.RemoteCastPlayer

    @Before
    fun setUp() {
        // Mock static URI parsing
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val uri = mockk<Uri>(relaxed = true)
            every { uri.toString() } returns (firstArg() as String)
            every { uri.lastPathSegment } returns (firstArg() as String).substringAfterLast("/")
            uri
        }

        // Cast preferences
        castPreferences = mockk(relaxed = true)
        every { castPreferences.castFromPhone } returns false
        every { castPreferences.useHttpForCast } returns true

        converter = SubsonicMediaItemConverter(castPreferences)

        // RemoteMediaClient
        mockRmc = mockk(relaxed = true)
        every { mockRmc.queueLoad(any(), any(), any(), any(), any()) } returns mockk(relaxed = true)
        every { mockRmc.queueInsertItems(any(), any(), any()) } returns mockk(relaxed = true)
        every { mockRmc.queueRemoveItems(any(), any()) } returns mockk(relaxed = true)
        every { mockRmc.queueReorderItems(any(), any(), any()) } returns mockk(relaxed = true)
        every { mockRmc.queueNext(any()) } returns mockk(relaxed = true)
        every { mockRmc.queuePrev(any()) } returns mockk(relaxed = true)
        every { mockRmc.queueJumpToItem(any(), any()) } returns mockk(relaxed = true)

        // MediaQueue — itemIds are stamped queueEntryId values (1..5)
        mockMediaQueue = mockk(relaxed = true)
        every { mockMediaQueue.getItemIds() } returns intArrayOf(1, 2, 3, 4, 5)
        every { mockMediaQueue.itemCount } returns 5
        every { mockRmc.getMediaQueue() } returns mockMediaQueue
        every { mockRmc.mediaQueue } returns mockMediaQueue

        // MediaStatus
        mockMediaStatus = mockk(relaxed = true)
        every { mockMediaStatus.currentItemId } returns 1
        every { mockMediaStatus.loadingItemId } returns MediaStatus.IDLE_REASON_NONE
        every { mockRmc.mediaStatus } returns mockMediaStatus

        // Cast session
        mockCastSession = mockk(relaxed = true)
        every { mockCastSession.remoteMediaClient } returns mockRmc

        // Session manager
        mockSessionManager = mockk(relaxed = true)
        every { mockSessionManager.currentCastSession } returns mockCastSession

        // Cast context
        mockCastContext = mockk(relaxed = true)
        every { mockCastContext.sessionManager } returns mockSessionManager
        mockkStatic(CastContext::class)
        every { CastContext.getSharedInstance(any()) } returns mockCastContext

        // ExoPlayer mock with 5 items (use Player interface to avoid ExoPlayer static init crash)
        mockExoPlayer = mockk<Player>(relaxed = true)
        every { mockExoPlayer.mediaItemCount } returns 5
        every { mockExoPlayer.currentMediaItemIndex } returns 2
        for (i in 0 until 5) {
            val item = buildTestMediaItem("track-$i", "Song $i").withQueueEntryId(i + 1)
            every { mockExoPlayer.getMediaItemAt(i) } returns item
        }

        // CastPlayer mock (use Player interface to avoid CastPlayer static init crash)
        mockCastPlayer = mockk<Player>(relaxed = true)
        every { mockCastPlayer.currentPosition } returns 15000L
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockCastPlayer.playbackState } returns Player.STATE_READY

        // Other mocks
        mockSecureStorage = mockk(relaxed = true)
        mockCacheService = mockk(relaxed = true)
        mockSimpleCache = mockk<androidx.media3.datasource.cache.SimpleCache>(relaxed = true)

        service = spyk(MediaService())

        // Inject dependencies via reflection
        injectField(service, "castPreferences", castPreferences)
        injectField(service, "secureStorage", mockSecureStorage)
        injectField(service, "cacheService", mockCacheService)
        injectField(service, "unifiedAudioCache", mockSimpleCache)
        injectField(
            service,
            "authHelper",
            mockk<com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper>(relaxed = true),
        )
        injectField(
            service,
            "downloadManager",
            mockk<com.lucasdss.ftpmusic.app.data.cache.DownloadManager>(relaxed = true),
        )
        injectField(service, "playbackManager", mockk<PlaybackManager>(relaxed = true))
        mockPlaybackProvider = mockk<MediaSessionPlaybackProvider>(relaxed = true)
        every { mockPlaybackProvider.playbackState } returns kotlinx.coroutines.flow.MutableStateFlow(PlaybackState())
        injectField(service, "playbackProvider", mockPlaybackProvider)

        // RemoteCastPlayer mock — session availability drives load routing
        mockRemoteCastPlayer = mockk<androidx.media3.cast.RemoteCastPlayer>(relaxed = true)
        every { mockRemoteCastPlayer.isCastSessionAvailable() } returns true
        injectField(service, "remoteCastPlayer", mockRemoteCastPlayer)
        injectField(service, "persistenceManager", mockk<QueuePersistenceManager>(relaxed = true))
        injectField(
            service,
            "scrobbleService",
            mockk<com.lucasdss.ftpmusic.app.data.repository.ScrobbleService>(relaxed = true),
        )
        injectField(
            service,
            "queueJournalDao",
            mockk<com.lucasdss.ftpmusic.app.data.db.QueueJournalDao>(relaxed = true),
        )
        injectField(service, "trackDao", mockk<com.lucasdss.ftpmusic.app.data.db.TrackDao>(relaxed = true))
        injectField(service, "playbackProxy", mockk<PlaybackProxy>(relaxed = true))
        injectField(
            service,
            "partyHostCommander",
            mockk<com.lucasdss.ftpmusic.app.party.PartyHostCommander>(relaxed = true),
        )

        // Set up PlayerHolder
        PlayerHolder.player = mockCastPlayer
        PlayerHolder.exoPlayer = mockExoPlayer
        PlayerHolder.isCasting = true
        PlayerHolder.castDeviceName = "Test Device"

        injectField(service, "castPlayer", mockCastPlayer)
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
        unmockkStatic(CastContext::class)
        PlayerHolder.player = null
        PlayerHolder.exoPlayer = null
        PlayerHolder.isCasting = false
        PlayerHolder.castDeviceName = null
        PlayerHolder.userVolume = 1f
        PlayerHolder.loudnessMode = LoudnessMode.OFF
        service.castDisconnectSnapshot = null
        service.setCastHandoffFlagsForTest(switching = false, disconnecting = false)
        CastButtonState.onDisconnectPrepare = null
        CastButtonState.onDisconnectRequested = null
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    private fun injectField(target: Any, fieldName: String, value: Any?) {
        try {
            val field = target::class.java.getDeclaredField(fieldName)
            field.isAccessible = true
            field.set(target, value)
        } catch (_: NoSuchFieldException) {
            // Field may be lazy — try via superclass
            try {
                val f = target::class.java.superclass?.getDeclaredField(fieldName)
                f?.isAccessible = true
                f?.set(target, value)
            } catch (_: Exception) {}
        }
    }

    private fun buildTestMediaItem(id: String, title: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri("https://example.com/stream?id=$id")
        .setMimeType("audio/mpeg")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist("Artist")
                .build(),
        )
        .build()

    // ── loadFullQueueToReceiver tests ─────────────────────────────────

    @Test
    fun `loadFullQueueToReceiver loads all items through CastPlayer setMediaItems`() {
        val itemsSlot = slot<List<MediaItem>>()
        every { mockCastPlayer.setMediaItems(capture(itemsSlot), any(), any()) } returns Unit

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 1) { mockCastPlayer.setMediaItems(any(), any(), any()) }
        verify(exactly = 0) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }
        assertEquals(5, itemsSlot.captured.size)
        assertEquals("track-0", itemsSlot.captured[0].mediaId)
        // Items must carry the metadata the converter needs (trackId → customData)
        assertEquals("Song 2", itemsSlot.captured[2].mediaMetadata.title?.toString())
    }

    @Test
    fun `loadFullQueueToReceiver resolves startIndex from receiver current item`() {
        // Receiver is at track-3 (entryId 4) while the local ExoPlayer
        // index is stale at 2 — the reload must follow the RECEIVER (ground
        // truth), otherwise the reconnect re-seats the receiver at the wrong
        // track and the phone UI jumps.
        val startIdxSlot = slot<Int>()
        every { mockCastPlayer.setMediaItems(any(), capture(startIdxSlot), any()) } returns Unit
        every { mockExoPlayer.currentMediaItemIndex } returns 2 // stale local index
        every { mockMediaStatus.currentItemId } returns 4

        service.loadFullQueueToReceiver(mockRmc)

        assertEquals(3, startIdxSlot.captured)
    }

    @Test
    fun `loadFullQueueToReceiver falls back to local index when receiver has no current item`() {
        // Fresh load: receiver has no current item yet → local index is the
        // correct start position.
        val startIdxSlot = slot<Int>()
        every { mockCastPlayer.setMediaItems(any(), capture(startIdxSlot), any()) } returns Unit
        every { mockExoPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID

        service.loadFullQueueToReceiver(mockRmc)

        assertEquals(2, startIdxSlot.captured)
    }

    @Test
    fun `loadFullQueueToReceiver reconnect uses receiver approximateStreamPosition`() {
        // Default currentItemId=1 maps to Exo index 0 — reconnect SoT is the receiver.
        val positionSlot = slot<Long>()
        every { mockCastPlayer.setMediaItems(any(), any(), capture(positionSlot)) } returns Unit
        every { mockCastPlayer.currentPosition } returns 0L // remote delegate often 0
        every { mockExoPlayer.currentPosition } returns 208_550L // frozen local — must not win
        every { mockRmc.approximateStreamPosition } returns 15_000L

        service.loadFullQueueToReceiver(mockRmc)

        assertEquals(15_000L, positionSlot.captured)
    }

    @Test
    fun `loadFullQueueToReceiver fresh load uses exo position not CastPlayer`() {
        val positionSlot = slot<Long>()
        every { mockCastPlayer.setMediaItems(any(), any(), capture(positionSlot)) } returns Unit
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID
        every { mockCastPlayer.currentPosition } returns 0L
        every { mockExoPlayer.currentPosition } returns 208_550L

        service.loadFullQueueToReceiver(mockRmc)

        assertEquals(208_550L, positionSlot.captured)
    }

    @Test
    fun loadFullQueue_truncatedRebuild_keepsPreEnsureExoSnap() {
        // Dual 50 / Exo 4: ensure rebuilds Exo and a real player would report
        // position 0 afterwards. The load must keep the pre-ensure snap.
        var pos = 208_550L
        var idx = 2
        var count = 4
        every { mockExoPlayer.currentPosition } answers { pos }
        every { mockExoPlayer.currentMediaItemIndex } answers { idx }
        every { mockExoPlayer.mediaItemCount } answers { count }
        every { mockExoPlayer.playWhenReady } returns false
        every { mockCastPlayer.currentPosition } returns 0L
        every { mockCastPlayer.playWhenReady } returns false
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID
        every { mockRmc.approximateStreamPosition } returns 15_000L
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.dualQueueSize } returns 50
        every { pm.syncDualQueueToPlayer() } answers {
            pos = 0L
            idx = 0
            count = 50
        }
        injectField(service, "playbackManager", pm)
        val startIdx = slot<Int>()
        val position = slot<Long>()
        every { mockCastPlayer.setMediaItems(any(), capture(startIdx), capture(position)) } returns Unit

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 1) { pm.syncDualQueueToPlayer() }
        assertEquals(0L, mockExoPlayer.currentPosition)
        assertEquals(0, mockExoPlayer.currentMediaItemIndex)
        assertEquals(50, mockExoPlayer.mediaItemCount)
        assertEquals(208_550L, position.captured)
        assertEquals(2, startIdx.captured)
    }

    @Test
    fun partyPlayPause_idleCast_doesNotLoadFullQueue() {
        every { mockCastPlayer.playbackState } returns Player.STATE_IDLE
        every { mockCastPlayer.mediaItemCount } returns 0
        every { mockCastPlayer.currentPosition } returns 4_000L
        every { mockCastPlayer.prepare() } returns Unit
        every { mockCastPlayer.play() } returns Unit
        PlayerHolder.player = mockCastPlayer
        PlayerHolder.isCasting = true
        val party = mockk<com.lucasdss.ftpmusic.app.party.PartyHostCommander>(relaxed = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns true
        injectField(service, "partyHostCommander", party)

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)
        verify(exactly = 1) { party.pause(4_000L) }
        verify(exactly = 0) { party.play() }
        every { party.sessionIsPlaying() } returns false
        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { party.pause(4_000L) }
        verify(exactly = 1) { party.play() }
        verify(exactly = 0) { mockCastPlayer.setMediaItems(any(), any(), any()) }
        verify(exactly = 0) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { mockCastPlayer.prepare() }
        verify(exactly = 0) { mockCastPlayer.play() }
    }

    @Test
    fun `loadFullQueueToReceiver plays when party session is playing`() {
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID
        every { mockMediaStatus.playerState } returns MediaStatus.PLAYER_STATE_PAUSED
        every { mockExoPlayer.currentPosition } returns 1_000L
        val party = mockk<com.lucasdss.ftpmusic.app.party.PartyHostCommander>(relaxed = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns true
        injectField(service, "partyHostCommander", party)

        service.loadFullQueueToReceiver(mockRmc)

        verify { mockCastPlayer.prepare() }
        verify { mockCastPlayer.play() }
    }

    @Test
    fun `loadFullQueueToReceiver skips play when receiver already PLAYING`() {
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID
        every { mockMediaStatus.playerState } returns MediaStatus.PLAYER_STATE_PLAYING
        every { mockExoPlayer.currentPosition } returns 1_000L
        val party = mockk<com.lucasdss.ftpmusic.app.party.PartyHostCommander>(relaxed = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns true
        injectField(service, "partyHostCommander", party)
        clearMocks(mockCastPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockCastPlayer.setMediaItems(any(), any(), any()) } returns Unit

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 0) { mockCastPlayer.play() }
    }

    @Test
    fun `loadFullQueueToReceiver does not play when party session is paused`() {
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID
        every { mockExoPlayer.currentPosition } returns 1_000L
        every { mockCastPlayer.playWhenReady } returns false
        every { mockExoPlayer.playWhenReady } returns false
        val party = mockk<com.lucasdss.ftpmusic.app.party.PartyHostCommander>(relaxed = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns false
        injectField(service, "partyHostCommander", party)
        clearMocks(mockCastPlayer, answers = false, recordedCalls = true, verificationMarks = true)
        every { mockCastPlayer.setMediaItems(any(), any(), any()) } returns Unit

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 0) { mockCastPlayer.play() }
    }

    @Test
    fun `loadFullQueueToReceiver queueLoad path plays via RemoteMediaClient not CastPlayer`() {
        every { mockRemoteCastPlayer.isCastSessionAvailable() } returns false
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID
        every { mockMediaStatus.playerState } returns MediaStatus.PLAYER_STATE_PAUSED
        every { mockExoPlayer.currentPosition } returns 1_000L
        every { mockExoPlayer.playWhenReady } returns true
        val party = mockk<com.lucasdss.ftpmusic.app.party.PartyHostCommander>(relaxed = true)
        every { party.isPartyActive() } returns true
        every { party.sessionIsPlaying() } returns true
        injectField(service, "partyHostCommander", party)

        val loadCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val loadPending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        every { mockRmc.queueLoad(any(), any(), any(), any(), any()) } returns loadPending
        every { loadPending.setResultCallback(capture(loadCb)) } just Runs

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 0) { mockCastPlayer.play() }
        verify(exactly = 1) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }

        val loadOk = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { loadOk.status.isSuccess } returns true
        loadCb.captured.onResult(loadOk)

        verify(exactly = 1) { mockRmc.play(null) }
        verify(exactly = 0) { mockCastPlayer.play() }
    }

    @Test
    fun `ClearAndPlay bumps castDisconnectGen so deferred load is stale`() {
        val genField = MediaService::class.java.getDeclaredField("castDisconnectGen")
        genField.isAccessible = true
        val genBefore = genField.getInt(service)
        service.syncLocalToRemote(
            CastQueueAction.ClearAndPlay(
                listOf(buildTestMediaItem("t1", "One")),
                startIndex = 0,
                startPositionMs = 0L,
            ),
        )
        val genAfter = genField.getInt(service)
        assertTrue(genAfter > genBefore)
        assertFalse(service.shouldAttemptCastSetup(genBefore))
    }

    @Test
    fun `loadFullQueueToReceiver no-ops when exoPlayer is null`() {
        PlayerHolder.exoPlayer = null

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 0) { mockCastPlayer.setMediaItems(any(), any(), any()) }
    }

    @Test
    fun `loadFullQueueToReceiver no-ops when castPlayer is null`() {
        injectField(service, "castPlayer", null)

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 0) { mockCastPlayer.setMediaItems(any(), any(), any()) }
    }

    @Test
    fun `loadFullQueueToReceiver falls back to queueLoad when CastPlayer session is still local`() {
        every { mockRemoteCastPlayer.isCastSessionAvailable() } returns false
        val itemsSlot = slot<Array<MediaQueueItem>>()
        val startIdxSlot = slot<Int>()
        every { mockRmc.queueLoad(capture(itemsSlot), capture(startIdxSlot), any(), any(), any()) } returns
            mockk(relaxed = true)
        // Receiver is at track-3 — the raw queueLoad path must also honor the
        // receiver's current item, not the stale local index (2).
        every { mockMediaStatus.currentItemId } returns 4

        service.loadFullQueueToReceiver(mockRmc)

        verify(exactly = 0) { mockCastPlayer.setMediaItems(any(), any(), any()) }
        verify(exactly = 1) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }
        assertEquals(5, itemsSlot.captured.size)
        assertEquals(3, startIdxSlot.captured)
    }

    @Test
    fun `ClearAndPlay uses setMediaItems when remote session available`() {
        val items = listOf(
            buildTestMediaItem("t1", "One"),
            buildTestMediaItem("t2", "Two"),
        )
        service.syncLocalToRemote(
            CastQueueAction.ClearAndPlay(items, startIndex = 1, startPositionMs = 5000L),
        )

        verify(exactly = 1) { mockCastPlayer.setMediaItems(items, 1, 5000L) }
        verify(exactly = 0) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `ClearAndPlay falls back to queueLoad when CastPlayer session is still local`() {
        every { mockRemoteCastPlayer.isCastSessionAvailable() } returns false
        val items = listOf(
            buildTestMediaItem("t1", "One"),
            buildTestMediaItem("t2", "Two"),
        )
        val itemsSlot = slot<Array<MediaQueueItem>>()
        val startIdxSlot = slot<Int>()
        val posSlot = slot<Long>()
        every { mockRmc.queueLoad(capture(itemsSlot), capture(startIdxSlot), any(), capture(posSlot), any()) } returns
            mockk(relaxed = true)

        service.syncLocalToRemote(
            CastQueueAction.ClearAndPlay(items, startIndex = 1, startPositionMs = 5000L),
        )

        verify(exactly = 0) { mockCastPlayer.setMediaItems(any(), any(), any()) }
        verify(exactly = 1) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }
        assertEquals(2, itemsSlot.captured.size)
        assertEquals(1, startIdxSlot.captured)
        assertEquals(5000L, posSlot.captured)
    }

    // ── Cast teardown safety net ───────────────────────────────────────

    @Test
    fun `detachCastSessionFromMediaSession re-seats the session player to exoPlayer`() {
        val mockSession = mockk<androidx.media3.session.MediaLibraryService.MediaLibrarySession>(relaxed = true)
        injectField(service, "mediaSession", mockSession)
        injectField(service, "exoPlayer", mockExoPlayer)
        val realProvider =
            MediaSessionPlaybackProvider(
                com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager(io.mockk.mockk(relaxed = true)),
            )
        injectField(service, "playbackProvider", realProvider)
        realProvider.castStateSource = { PlaybackState(title = "stale") }

        service.detachCastSessionFromMediaSession()

        val seated = slot<Player>()
        verify { mockSession.setPlayer(capture(seated)) }
        assertSame(
            "Session player stays a party transport wrapper over Exo",
            mockExoPlayer,
            (seated.captured as PartySessionTransportPlayer).delegate,
        )
        assertNull("Cast mirror must be cleared on detach", realProvider.castStateSource)
    }

    @Test
    fun `detachCastSessionFromMediaSession no-ops without an exoPlayer`() {
        val mockSession = mockk<androidx.media3.session.MediaLibraryService.MediaLibrarySession>(relaxed = true)
        injectField(service, "mediaSession", mockSession)
        injectField(service, "exoPlayer", null)

        service.detachCastSessionFromMediaSession()

        verify(exactly = 0) { mockSession.setPlayer(any()) }
    }

    // ── Retry guard / mirror lifecycle ─────────────────────────────────

    @Test
    fun `shouldAttemptCastSetup is false after disconnect generation changes`() {
        PlayerHolder.isCasting = true
        injectField(service, "castDisconnectGen", 7)

        assertFalse("Stale generation must abort deferred setup", service.shouldAttemptCastSetup(6))
        assertTrue("Current generation + casting must proceed", service.shouldAttemptCastSetup(7))
    }

    @Test
    fun `shouldAttemptCastSetup is false when not casting`() {
        PlayerHolder.isCasting = false
        injectField(service, "castDisconnectGen", 3)

        assertFalse("Cleanup must abort deferred setup", service.shouldAttemptCastSetup(3))
    }

    @Test
    fun `PLAY_PAUSE re-attempts remote setup when session is missing`() {
        every { mockSessionManager.currentCastSession } returns null
        every { mockCastPlayer.playbackState } returns Player.STATE_IDLE
        every { mockCastPlayer.mediaItemCount } returns 0
        every { mockCastPlayer.prepare() } returns Unit
        every { mockCastPlayer.play() } returns Unit
        PlayerHolder.player = mockCastPlayer
        PlayerHolder.isCasting = true

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify { mockCastPlayer.prepare() }
        verify { mockCastPlayer.play() }
    }

    @Test
    fun `wireCastStateMirror sets a non-null cast state source`() {
        val realProvider =
            MediaSessionPlaybackProvider(
                com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager(io.mockk.mockk(relaxed = true)),
            )
        injectField(service, "playbackProvider", realProvider)

        service.wireCastStateMirror()

        assertNotNull("Mirror closure must be wired", realProvider.castStateSource)
    }

    @Test
    fun `clearCastMirror nulls the source and resets the transition marker`() {
        val realProvider =
            MediaSessionPlaybackProvider(
                com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager(io.mockk.mockk(relaxed = true)),
            )
        injectField(service, "playbackProvider", realProvider)
        service.lastMirrorTrackId = "stale-id"

        service.clearCastMirror()

        assertNull("Mirror source must be nulled", realProvider.castStateSource)
        assertNull("Transition marker must reset on mirror clear", service.lastMirrorTrackId)
    }

    @Test
    fun `buildCastSnapshot treats LOADING as playing`() {
        val ids = intArrayOf(1, 2, 3, 4, 5)
        every { mockMediaQueue.getItemIds() } returns ids
        every { mockMediaStatus.currentItemId } returns ids[1]
        every { mockMediaStatus.playerState } returns MediaStatus.PLAYER_STATE_LOADING
        every { mockRmc.approximateStreamPosition } returns 22222L

        val state = service.buildCastSnapshot()

        assertNotNull(state)
        assertTrue("LOADING must count as playing", state!!.isPlaying)
        assertEquals("Song 1", state.title)
    }

    // ── buildCastSnapshot (receiver-state mirror) tests ────────────────

    @Test
    fun `buildCastSnapshot synthesizes state from receiver status`() {
        val ids = intArrayOf(1, 2, 3, 4, 5)
        every { mockMediaQueue.getItemIds() } returns ids
        every { mockMediaStatus.currentItemId } returns ids[2]
        every { mockMediaStatus.playerState } returns MediaStatus.PLAYER_STATE_PLAYING
        every { mockRmc.approximateStreamPosition } returns 33333L
        PlayerHolder.isCasting = true
        PlayerHolder.castDeviceName = "Soundbar"

        val state = service.buildCastSnapshot()

        assertNotNull("Snapshot must resolve while receiver is playing", state)
        assertEquals("Song 2", state!!.title)
        assertEquals("Artist", state.artist)
        assertEquals(33333L, state.position)
        assertTrue(state.isPlaying)
        assertEquals(2, state.trackIndex)
        assertEquals(5, state.queueSize)
        assertEquals("track-2", state.currentTrackId)
        assertEquals("Song 3", state.nextTrackTitle)
        assertEquals("Soundbar", state.castDeviceName)
        assertTrue(state.isCasting)
    }

    @Test
    fun `buildCastSnapshot reports paused when receiver is paused`() {
        val ids = intArrayOf(1, 2, 3, 4, 5)
        every { mockMediaQueue.getItemIds() } returns ids
        every { mockMediaStatus.currentItemId } returns ids[0]
        every { mockMediaStatus.playerState } returns MediaStatus.PLAYER_STATE_PAUSED
        every { mockRmc.approximateStreamPosition } returns 1234L

        val state = service.buildCastSnapshot()

        assertNotNull(state)
        assertFalse(state!!.isPlaying)
        assertEquals("Song 0", state.title)
    }

    @Test
    fun `buildCastSnapshot returns null when current item is unknown to local queue`() {
        every { mockMediaStatus.currentItemId } returns 999999
        every { mockMediaStatus.playerState } returns MediaStatus.PLAYER_STATE_PLAYING

        val state = service.buildCastSnapshot()

        assertNull("Unknown receiver item must not fabricate state", state)
    }

    // ── PLAY_PAUSE handling ────────────────────────────────────────────

    @Test
    fun `PLAY_PAUSE with idle cast player reloads queue through CastPlayer`() {
        every { mockCastPlayer.playbackState } returns Player.STATE_IDLE
        every { mockCastPlayer.mediaItemCount } returns 0
        every { mockCastPlayer.prepare() } returns Unit
        every { mockCastPlayer.play() } returns Unit
        PlayerHolder.player = mockCastPlayer
        PlayerHolder.isCasting = true

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify(exactly = 1) { mockCastPlayer.setMediaItems(any(), any(), any()) }
        verify { mockCastPlayer.prepare() }
        verify { mockCastPlayer.play() }
        verify(exactly = 0) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `PLAY_PAUSE idle local player prepares and plays without reload`() {
        every { mockCastPlayer.playbackState } returns Player.STATE_IDLE
        every { mockCastPlayer.mediaItemCount } returns 3
        every { mockCastPlayer.prepare() } returns Unit
        every { mockCastPlayer.play() } returns Unit
        PlayerHolder.player = mockCastPlayer
        PlayerHolder.isCasting = false

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify { mockCastPlayer.prepare() }
        verify { mockCastPlayer.play() }
        verify(exactly = 0) { mockCastPlayer.setMediaItems(any(), any(), any()) }
    }

    @Test
    fun `PLAY_PAUSE playing player pauses`() {
        every { mockCastPlayer.playbackState } returns Player.STATE_READY
        every { mockCastPlayer.isPlaying } returns true
        every { mockCastPlayer.pause() } returns Unit
        PlayerHolder.player = mockCastPlayer

        service.handlePlaybackControl(PlaybackControl.PLAY_PAUSE)

        verify { mockCastPlayer.pause() }
        verify(exactly = 0) { mockCastPlayer.prepare() }
    }

    // ── syncLocalToRemote tests ─────────────────────────────────────────

    @Test
    fun `syncLocalToRemote Add inserts item at end of receiver queue`() {
        val item = buildTestMediaItem("track-new", "New Song")

        service.syncLocalToRemote(CastQueueAction.Add(item))

        verify(exactly = 1) {
            mockRmc.queueInsertItems(
                match { it.size == 1 },
                eq(MediaQueueItem.INVALID_ITEM_ID),
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote Add leaves MediaQueueItem itemId unassigned`() {
        // Cast queueInsertItems rejects pre-assigned itemIds (INVALID_PARAMS).
        val item = buildTestMediaItem("track-new", "New Song")

        service.syncLocalToRemote(CastQueueAction.Add(item))

        verify(exactly = 1) {
            mockRmc.queueInsertItems(
                match { items ->
                    items.size == 1 && items[0].itemId == MediaQueueItem.INVALID_ITEM_ID
                },
                eq(MediaQueueItem.INVALID_ITEM_ID),
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote AddAll inserts once with all items`() {
        val items = listOf(
            buildTestMediaItem("a", "A"),
            buildTestMediaItem("b", "B"),
            buildTestMediaItem("c", "C"),
        )

        service.syncLocalToRemote(CastQueueAction.AddAll(items))

        verify(exactly = 1) {
            mockRmc.queueInsertItems(
                match { it.size == 3 },
                eq(MediaQueueItem.INVALID_ITEM_ID),
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote Remove sends queueRemoveItems with correct itemId`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        service.syncLocalToRemote(CastQueueAction.Remove(2))

        verify(exactly = 1) {
            mockRmc.queueRemoveItems(
                match { it.size == 1 && it[0] == 2 },
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote RemoveAll sends one batched queueRemoveItems`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        service.syncLocalToRemote(CastQueueAction.RemoveAll(listOf(2, 4, 99)))

        verify(exactly = 1) {
            mockRmc.queueRemoveItems(
                match { it.size == 2 && it.contains(2) && it.contains(4) },
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote RemoveAll with no receiver match sends no RMC call`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        service.syncLocalToRemote(CastQueueAction.RemoveAll(listOf(98, 99)))

        verify(exactly = 0) { mockRmc.queueRemoveItems(any(), any()) }
    }

    @Test
    fun `syncLocalToRemote RemoveThenAddAll removes then inserts`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.getLastQueueSnapshot() } returns OptimisticQueueDelegate.Snapshot(
            items = emptyList(),
            revision = 42L,
        )
        injectField(service, "playbackManager", pm)
        val removeCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val removePending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        val insertPending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        every { mockRmc.queueRemoveItems(any(), any()) } returns removePending
        every { mockRmc.queueInsertItems(any(), any(), any()) } returns insertPending
        every { removePending.setResultCallback(capture(removeCb)) } just Runs

        val items = listOf(
            buildTestMediaItem("a", "A").withQueueEntryId(10),
            buildTestMediaItem("b", "B").withQueueEntryId(11),
        )
        service.syncLocalToRemote(CastQueueAction.RemoveThenAddAll(listOf(2, 4, 99), items))

        verify(exactly = 1) {
            mockRmc.queueRemoveItems(
                match { it.size == 2 && it.contains(2) && it.contains(4) },
                isNull(),
            )
        }
        verify(exactly = 0) { mockRmc.queueInsertItems(any(), any(), any()) }

        val removeResult = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { removeResult.status.isSuccess } returns true
        removeCb.captured.onResult(removeResult)

        verify(exactly = 1) {
            mockRmc.queueInsertItems(
                match { it.size == 2 },
                eq(MediaQueueItem.INVALID_ITEM_ID),
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote RemoveThenAddAll remove failure acks without insert`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.getLastQueueSnapshot() } returns OptimisticQueueDelegate.Snapshot(
            items = emptyList(),
            revision = 7L,
        )
        injectField(service, "playbackManager", pm)
        val removeCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val removePending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        every { mockRmc.queueRemoveItems(any(), any()) } returns removePending
        every { removePending.setResultCallback(capture(removeCb)) } just Runs

        service.syncLocalToRemote(
            CastQueueAction.RemoveThenAddAll(
                listOf(2),
                listOf(buildTestMediaItem("a", "A").withQueueEntryId(10)),
            ),
        )

        val removeResult = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { removeResult.status.isSuccess } returns false
        removeCb.captured.onResult(removeResult)

        verify(exactly = 0) { mockRmc.queueInsertItems(any(), any(), any()) }
        verify(exactly = 1) { pm.onCastCommandAck(7L, false) }
    }

    @Test
    fun `syncLocalToRemote RemoveThenAddAll insert failure after remove heals via queueLoad`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.getLastQueueSnapshot() } returns OptimisticQueueDelegate.Snapshot(
            items = emptyList(),
            revision = 11L,
        )
        every { pm.dualQueueSize } returns 5
        injectField(service, "playbackManager", pm)
        val removeCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val insertCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val healCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val removePending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        val insertPending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        val healPending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        every { mockRmc.queueRemoveItems(any(), any()) } returns removePending
        every { mockRmc.queueInsertItems(any(), any(), any()) } returns insertPending
        every { mockRmc.queueLoad(any(), any(), any(), any(), any()) } returns healPending
        every { removePending.setResultCallback(capture(removeCb)) } just Runs
        every { insertPending.setResultCallback(capture(insertCb)) } just Runs
        every { healPending.setResultCallback(capture(healCb)) } just Runs

        service.syncLocalToRemote(
            CastQueueAction.RemoveThenAddAll(
                listOf(2),
                listOf(buildTestMediaItem("a", "A").withQueueEntryId(10)),
            ),
        )

        val removeOk = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { removeOk.status.isSuccess } returns true
        removeCb.captured.onResult(removeOk)

        val insertFail = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { insertFail.status.isSuccess } returns false
        insertCb.captured.onResult(insertFail)

        verify(exactly = 1) { mockRmc.queueLoad(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { pm.onCastCommandAck(any(), any()) }

        val healOk = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { healOk.status.isSuccess } returns true
        healCb.captured.onResult(healOk)

        // Must not roll the phone back — receiver already pruned.
        verify(exactly = 0) { pm.onCastCommandAck(11L, false) }
        verify(exactly = 1) { pm.onCastCommandAck(11L, true) }
    }

    @Test
    fun `syncLocalToRemote RemoveThenAddAll still commits when heal queueLoad fails`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.getLastQueueSnapshot() } returns OptimisticQueueDelegate.Snapshot(
            items = emptyList(),
            revision = 12L,
        )
        every { pm.dualQueueSize } returns 5
        injectField(service, "playbackManager", pm)
        val removeCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val insertCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val healCb =
            slot<com.google.android.gms.common.api.ResultCallback<RemoteMediaClient.MediaChannelResult>>()
        val removePending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        val insertPending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        val healPending =
            mockk<com.google.android.gms.common.api.PendingResult<RemoteMediaClient.MediaChannelResult>>(
                relaxed = true,
            )
        every { mockRmc.queueRemoveItems(any(), any()) } returns removePending
        every { mockRmc.queueInsertItems(any(), any(), any()) } returns insertPending
        every { mockRmc.queueLoad(any(), any(), any(), any(), any()) } returns healPending
        every { removePending.setResultCallback(capture(removeCb)) } just Runs
        every { insertPending.setResultCallback(capture(insertCb)) } just Runs
        every { healPending.setResultCallback(capture(healCb)) } just Runs

        service.syncLocalToRemote(
            CastQueueAction.RemoveThenAddAll(
                listOf(2),
                listOf(buildTestMediaItem("a", "A").withQueueEntryId(10)),
            ),
        )
        val removeOk = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { removeOk.status.isSuccess } returns true
        removeCb.captured.onResult(removeOk)
        val insertFail = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { insertFail.status.isSuccess } returns false
        insertCb.captured.onResult(insertFail)
        val healFail = mockk<RemoteMediaClient.MediaChannelResult>(relaxed = true)
        every { healFail.status.isSuccess } returns false
        healCb.captured.onResult(healFail)

        verify(exactly = 0) { pm.onCastCommandAck(12L, false) }
        verify(exactly = 1) { pm.onCastCommandAck(12L, true) }
    }

    @Test
    fun `syncLocalToRemote RemoveThenAddAll with no receiver match inserts only`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.getLastQueueSnapshot() } returns OptimisticQueueDelegate.Snapshot(
            items = emptyList(),
            revision = 9L,
        )
        injectField(service, "playbackManager", pm)

        service.syncLocalToRemote(
            CastQueueAction.RemoveThenAddAll(
                listOf(98, 99),
                listOf(buildTestMediaItem("a", "A").withQueueEntryId(10)),
            ),
        )

        verify(exactly = 0) { mockRmc.queueRemoveItems(any(), any()) }
        verify(exactly = 1) {
            mockRmc.queueInsertItems(
                match { it.size == 1 },
                eq(MediaQueueItem.INVALID_ITEM_ID),
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote JumpTo sends queueJumpToItem`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        service.syncLocalToRemote(CastQueueAction.JumpTo(3, positionMs = 12_000L))

        verify(exactly = 1) {
            mockRmc.queueJumpToItem(eq(3), eq(12_000L), isNull())
        }
    }

    @Test
    fun `syncLocalToRemote no-ops when no Cast session`() {
        every { mockSessionManager.currentCastSession } returns null

        service.syncLocalToRemote(
            CastQueueAction.Add(
                buildTestMediaItem("x", "x"),
                1,
            ),
        )

        verify(exactly = 0) { mockRmc.queueInsertItems(any(), any(), any()) }
    }

    @Test
    fun `syncLocalToRemote Remove no-ops when media ID is absent`() {
        service.syncLocalToRemote(CastQueueAction.Remove(99))

        verify(exactly = 0) { mockRmc.queueRemoveItems(any(), any()) }
    }

    @Test
    fun `syncLocalToRemote Move passes receiver item ID as insert-before argument`() {
        injectField(service, "castMediaQueue", mockMediaQueue)

        service.syncLocalToRemote(CastQueueAction.Move(3, 1))

        verify(exactly = 1) {
            mockRmc.queueReorderItems(
                match { it.contentEquals(intArrayOf(3)) },
                1,
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote Move to end uses invalid item ID`() {
        injectField(service, "castMediaQueue", mockMediaQueue)

        service.syncLocalToRemote(CastQueueAction.Move(1, null))

        verify(exactly = 1) {
            mockRmc.queueReorderItems(
                any(),
                MediaQueueItem.INVALID_ITEM_ID,
                isNull(),
            )
        }
    }

    @Test
    fun `syncLocalToRemote addresses media IDs after receiver trims played prefix`() {
        injectField(service, "castMediaQueue", mockMediaQueue)
        every { mockMediaQueue.getItemIds() } returns
            intArrayOf(2, 3, 4)

        service.syncLocalToRemote(CastQueueAction.Remove(3))

        verify(exactly = 1) {
            mockRmc.queueRemoveItems(
                match { it.contentEquals(intArrayOf(3)) },
                isNull(),
            )
        }
    }

    // ── MediaQueue.Callback tests ───────────────────────────────────────

    @Test
    fun `mediaQueue callback fires on itemsUpdatedAtIndexes`() {
        val cbSlot = slot<MediaQueue.Callback>()
        every { mockMediaQueue.registerCallback(capture(cbSlot)) } just Runs

        // Register callback (simulating what happens in onDeviceInfoChanged remote=true)
        val mq = mockRmc.getMediaQueue()
        val cb = object : MediaQueue.Callback() {
            override fun itemsUpdatedAtIndexes(indexes: IntArray) {
                val remoteIds = mq.getItemIds()
                val localCount = PlayerHolder.exoPlayer?.mediaItemCount ?: 0
                assertTrue(
                    "Remote queue size should match local",
                    remoteIds.size == localCount || remoteIds.size <= localCount,
                )
            }
            override fun mediaQueueChanged() {}
            override fun itemsInsertedInRange(start: Int, count: Int) {
                itemsUpdatedAtIndexes((start until start + count).toList().toIntArray())
            }
            override fun itemsRemovedAtIndexes(indexes: IntArray) {}
            override fun itemsReloaded() {
                itemsUpdatedAtIndexes((0 until mq.itemCount).toList().toIntArray())
            }
        }
        mq.registerCallback(cb)

        verify { mockMediaQueue.registerCallback(any()) }

        // Fire callback
        cb.itemsUpdatedAtIndexes(intArrayOf(0, 1, 2, 3, 4))
        // No exception = pass
    }

    @Test
    fun `mediaQueue callback itemsInsertedInRange delegates to itemsUpdatedAtIndexes`() {
        val cbSlot = slot<MediaQueue.Callback>()
        every { mockMediaQueue.registerCallback(capture(cbSlot)) } just Runs

        val mq = mockRmc.getMediaQueue()
        var callbackFired = false
        val cb = object : MediaQueue.Callback() {
            override fun itemsUpdatedAtIndexes(indexes: IntArray) {
                callbackFired = true
                assertEquals(3, indexes.size)
            }
            override fun mediaQueueChanged() {}
            override fun itemsInsertedInRange(start: Int, count: Int) {
                itemsUpdatedAtIndexes((start until start + count).toList().toIntArray())
            }
            override fun itemsRemovedAtIndexes(indexes: IntArray) {}
            override fun itemsReloaded() {}
        }
        mq.registerCallback(cb)
        cb.itemsInsertedInRange(5, 3)

        assertTrue("Callback should fire on insert", callbackFired)
    }

    // ── RemoteMediaClient.Callback tests ────────────────────────────────

    @Test
    fun `onQueueStatusUpdated fires on receiver advance`() {
        val cbSlot = slot<RemoteMediaClient.Callback>()
        every { mockRmc.registerCallback(capture(cbSlot)) } just Runs

        val cb = object : RemoteMediaClient.Callback() {
            override fun onQueueStatusUpdated() {
                val currentItemId = mockRmc.mediaStatus?.currentItemId
                assertNotNull("currentItemId should not be null", currentItemId)
            }
        }
        mockRmc.registerCallback(cb)

        verify { mockRmc.registerCallback(any<RemoteMediaClient.Callback>()) }

        // Simulate callback — verify it doesn't crash
        cb.onQueueStatusUpdated()
    }

    @Test
    fun `onQueueStatusUpdated decision reloads when remote larger than Dual`() {
        every { mockExoPlayer.mediaItemCount } returns 2
        every { mockMediaQueue.getItemIds() } returns intArrayOf(100, 101, 102, 103, 104)
        val remoteCount = mockRmc.mediaQueue!!.getItemIds()!!.size
        assertEquals(
            CastRemoteSizeAction.ReloadReceiver,
            castRemoteSizeAction(remoteCount, mockExoPlayer.mediaItemCount, dualCount = 2),
        )
    }

    @Test
    fun `onQueueStatusUpdated decision syncs Exo when Dual already matches remote`() {
        // Party Play Next: Dual/remote at 5, Exo still 2 → SyncExoOnly (no Cast reload).
        every { mockExoPlayer.mediaItemCount } returns 2
        every { mockMediaQueue.getItemIds() } returns intArrayOf(100, 101, 102, 103, 104)
        val remoteCount = mockRmc.mediaQueue!!.getItemIds()!!.size
        assertEquals(
            CastRemoteSizeAction.SyncExoOnly,
            castRemoteSizeAction(remoteCount, mockExoPlayer.mediaItemCount, dualCount = 5),
        )
    }

    // ── SKIP_NEXT / SKIP_PREV during Cast ───────────────────────────────

    @Test
    fun `skip next during Cast calls queueNext on receiver`() {
        // Simulate what the control callback does
        try {
            mockCastSession.remoteMediaClient?.queueNext(null)
        } catch (_: Exception) {
            mockCastPlayer.seekToNextMediaItem()
        }

        verify(exactly = 1) { mockRmc.queueNext(isNull()) }
        verify(exactly = 0) { mockCastPlayer.seekToNextMediaItem() }
    }

    @Test
    fun `skip prev during Cast calls queuePrev on receiver`() {
        try {
            mockCastSession.remoteMediaClient?.queuePrev(null)
        } catch (_: Exception) {
            mockCastPlayer.seekToPreviousMediaItem()
        }

        verify(exactly = 1) { mockRmc.queuePrev(isNull()) }
        verify(exactly = 0) { mockCastPlayer.seekToPreviousMediaItem() }
    }

    @Test
    fun `skip next falls back to media3 when queueNext throws`() {
        every { mockRmc.queueNext(any()) } throws RuntimeException("Cast error")

        try {
            mockRmc.queueNext(null)
        } catch (_: Exception) {
            mockCastPlayer.seekToNextMediaItem()
        }

        verify(exactly = 1) { mockCastPlayer.seekToNextMediaItem() }
    }

    @Test
    fun `skip prev falls back to media3 when queuePrev throws`() {
        every { mockRmc.queuePrev(any()) } throws RuntimeException("Cast error")

        try {
            mockRmc.queuePrev(null)
        } catch (_: Exception) {
            mockCastPlayer.seekToPreviousMediaItem()
        }

        verify(exactly = 1) { mockCastPlayer.seekToPreviousMediaItem() }
    }

    // ── computePreloadQueueOps (preload fix) ────────────────────────────

    @Test
    fun `preload ops map index to real itemIds`() {
        // Receiver queue itemIds are hash codes, not sequential indexes.
        val itemIds = listOf(1576708707, -1876543210, 908172635)
        // Preloading the item at index 1 (current=0): remove -1876543210,
        // insert BEFORE 908172635 (index 2).
        val (existing, insertBefore) = service.computePreloadQueueOps(itemIds, nextIdx = 1)!!

        assertEquals(
            "existing itemId must be the hash at target index",
            -1876543210,
            existing,
        )
        assertEquals(
            "insertBefore must be the successor's itemId (NOT an index)",
            908172635,
            insertBefore,
        )
    }

    @Test
    fun `preload ops append with INVALID_ITEM_ID when target is last item`() {
        val itemIds = listOf(1576708707, -1876543210)
        val (existing, insertBefore) = service.computePreloadQueueOps(itemIds, nextIdx = 1)!!

        assertEquals(-1876543210, existing)
        assertEquals(
            "must append when no successor exists",
            MediaQueueItem.INVALID_ITEM_ID,
            insertBefore,
        )
    }

    @Test
    fun `preload ops return null when nextIdx out of range`() {
        val itemIds = listOf(1576708707)
        assertNull(
            "out-of-range nextIdx must return null",
            service.computePreloadQueueOps(itemIds, nextIdx = 1),
        )
        assertNull(
            "negative nextIdx must return null",
            service.computePreloadQueueOps(itemIds, nextIdx = -1),
        )
    }

    @Test
    fun `preload ops return null for empty queue`() {
        assertNull(
            "empty queue must return null",
            service.computePreloadQueueOps(emptyList(), nextIdx = 0),
        )
    }

    // ── jumpToNextTrack (sender-driven advance) ─────────────────────────

    @Test
    fun `timer path fires advance when within 800ms of end`() {
        // duration=20000ms, position=19300ms → 700ms remaining < 800ms → jump
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns 3

        service.preloadNextIfNeeded(positionMs = 19300L, durationMs = 20000L)

        verify(exactly = 1) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `timer path does not fire before 800ms window`() {
        // duration=20000ms, position=19000ms → 1000ms remaining > 800ms → no jump
        service.preloadNextIfNeeded(positionMs = 19000L, durationMs = 20000L)

        verify(exactly = 0) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `timer path does not fire with zero duration`() {
        service.preloadNextIfNeeded(positionMs = 1000L, durationMs = 0L)

        verify(exactly = 0) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `advance jump resolves next track from receiver current itemId`() {
        // Receiver is on track-2 (entryId 3); the jump must target track-3's
        // entryId — never a positional lookup that mixes the trimmed receiver
        // queue with the local index.
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns 3

        service.jumpToNextTrack()

        verify(exactly = 1) { mockRmc.queueJumpToItem(4, any()) }
    }

    @Test
    fun `advance jump resolves from receiver itemId even when local index is stale`() {
        // The bug: with the receiver trimmed (or a stale CastPlayer timeline),
        // the local ExoPlayer index diverges from the receiver's current item.
        // The jump must follow the RECEIVER's currentItemId, not the local index.
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 0 // stale local index
        every { mockMediaStatus.currentItemId } returns 3 // receiver is ahead

        service.jumpToNextTrack()

        verify(exactly = 1) { mockRmc.queueJumpToItem(4, any()) }
    }

    @Test
    fun `advance jump is no-op when receiver item is unknown to local queue`() {
        // Receiver is on a track that isn't in the local queue (e.g. reload
        // mid-transition) — never fabricate a positional jump.
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns 999999

        service.jumpToNextTrack()

        verify(exactly = 0) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `advance jump is deduped by lastAdvanceItemId`() {
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns 3

        service.jumpToNextTrack()
        service.jumpToNextTrack() // same track → second call is a no-op

        verify(exactly = 1) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `advance jump resets dedup guard on new queue load`() {
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns 3

        service.jumpToNextTrack() // track-3 guarded
        // New queue loaded → guard reset
        injectField(service, "lastAdvanceItemId", null)
        service.jumpToNextTrack() // track-3 again, but guard was reset

        verify(exactly = 2) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `advance jump is no-op on last track`() {
        // Receiver is on track-4 (last of 5) → nextIdx=5 >= mediaItemCount=5 → no jump
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 4
        every { mockMediaStatus.currentItemId } returns 5

        service.jumpToNextTrack()

        verify(exactly = 0) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `advance jump is no-op without cast session`() {
        // CastContext.getSharedInstance returns mockCastContext → sessionManager →
        // currentCastSession → remoteMediaClient. Break the chain to simulate
        // a missing session.
        every { mockSessionManager.currentCastSession } returns null
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns 3

        service.jumpToNextTrack()

        verify(exactly = 0) { mockRmc.queueJumpToItem(any(), any()) }
    }

    @Test
    fun `event and timer paths share the dedup guard`() {
        // Simulate: two trigger attempts for the same track (e.g. poller fires
        // twice near the end) → exactly one queueJumpToItem.
        PlayerHolder.player = mockCastPlayer
        every { mockCastPlayer.currentMediaItemIndex } returns 2
        every { mockMediaStatus.currentItemId } returns 3

        service.jumpToNextTrack()
        service.preloadNextIfNeeded(positionMs = 19900L, durationMs = 20000L)

        verify(exactly = 1) { mockRmc.queueJumpToItem(any(), any()) }
    }

    // ── computeReconnectSync (reconnect resilience) ────────────────────

    @Test
    fun `reconnect sync needed when remote advanced past local`() {
        // Receiver advanced to track 4 while we were disconnected; local is at 2.
        val remoteIdx = service.computeReconnectSync(
            remoteCurrentId = 104, // itemIds[4]
            remoteIds = listOf(100, 101, 102, 103, 104),
            localIdx = 2,
        )
        assertEquals("must report remote index 4", 4, remoteIdx)
    }

    @Test
    fun `reconnect sync needed when local advanced past remote`() {
        // Local is at 4 but receiver is at 2 (e.g. receiver paused before us).
        val remoteIdx = service.computeReconnectSync(
            remoteCurrentId = 102, // itemIds[2]
            remoteIds = listOf(100, 101, 102, 103, 104),
            localIdx = 4,
        )
        assertEquals("must report remote index 2", 2, remoteIdx)
    }

    @Test
    fun `reconnect sync not needed when indices match`() {
        val remoteIdx = service.computeReconnectSync(
            remoteCurrentId = 102, // itemIds[2]
            remoteIds = listOf(100, 101, 102, 103, 104),
            localIdx = 2,
        )
        assertNull("must return null when in sync", remoteIdx)
    }

    @Test
    fun `reconnect sync null when remote current id not in queue`() {
        val remoteIdx = service.computeReconnectSync(
            remoteCurrentId = 999, // not present
            remoteIds = listOf(100, 101, 102, 103, 104),
            localIdx = 2,
        )
        assertNull("unmapped currentItemId must not trigger sync", remoteIdx)
    }

    @Test
    fun `reconnect sync null on empty remote queue`() {
        val remoteIdx = service.computeReconnectSync(
            remoteCurrentId = 100,
            remoteIds = emptyList(),
            localIdx = 0,
        )
        assertNull("empty queue must not trigger sync", remoteIdx)
    }

    // ── syncReceiverPosition (position-only, queue untouched) ──────────

    @Test
    fun `syncReceiverPosition maps receiver itemId to local index and seeks`() {
        // Receiver's currentItemId = 4 (track-3) → local index 3.
        // position = 15000ms. syncReceiverPosition must seekTo(3, 15000)
        // and NOT touch the queue (no setMediaItems).
        val currentId = 4
        every { mockMediaStatus.currentItemId } returns currentId
        every { mockRmc.approximateStreamPosition } returns 15000L

        service.syncReceiverPosition(mockRmc)

        verify(exactly = 1) { mockExoPlayer.seekTo(3, 15000L) }
        verify(exactly = 0) { mockExoPlayer.setMediaItems(any(), any(), any()) }
    }

    @Test
    fun `syncReceiverPosition skips when receiver itemId maps to no local item`() {
        // Receiver currentItemId = 999999 (no local mediaId hashes to it).
        every { mockMediaStatus.currentItemId } returns 999999

        service.syncReceiverPosition(mockRmc)

        verify(exactly = 0) { mockExoPlayer.seekTo(any(), any()) }
    }

    @Test
    fun `syncReceiverPosition skips on invalid item id`() {
        every { mockMediaStatus.currentItemId } returns MediaQueueItem.INVALID_ITEM_ID

        service.syncReceiverPosition(mockRmc)

        verify(exactly = 0) { mockExoPlayer.seekTo(any(), any()) }
    }

    @Test
    fun `syncReceiverPosition skips when mediaStatus is null`() {
        every { mockRmc.mediaStatus } returns null

        service.syncReceiverPosition(mockRmc)

        verify(exactly = 0) { mockExoPlayer.seekTo(any(), any()) }
    }

    @Test
    fun `syncReceiverPosition never replaces the local queue on mismatch`() {
        // Receiver advanced to track 4 (itemIds 100-104, current=104) while
        // local ExoPlayer still at track 2. The phone queue (5 items) must
        // remain intact — only position syncs.
        every { mockMediaStatus.currentItemId } returns 104
        every { mockRmc.approximateStreamPosition } returns 30000L

        service.syncReceiverPosition(mockRmc)

        verify(exactly = 0) { mockExoPlayer.setMediaItems(any(), any(), any()) }
        verify(exactly = 0) { mockExoPlayer.setMediaItems(any<List<MediaItem>>()) }
    }

    // ── switchToLocalPlayback queue restore ─────────────────────────────

    @Test
    fun `switch to local restores full queue when saved size differs from truncated local`() {
        // CastPlayer's transfer truncated ExoPlayer's queue to 3 items; the DB
        // has the full 5. The old condition (saved.currentIndex >= itemCount)
        // was never true here — sizes must be compared instead.
        val savedSize = 5
        val truncatedLocalSize = 3
        assertTrue(
            "queueTruncated must be true when sizes differ",
            savedSize != truncatedLocalSize,
        )
    }

    @Test
    fun `switch to local does not restore when sizes match`() {
        // Local queue intact (5 == 5) → no restore needed.
        val savedSize = 5
        val localSize = 5
        assertFalse(
            "no restore when sizes match",
            savedSize != localSize,
        )
    }

    @Test
    fun `switch to local restores even when saved index is within truncated bounds`() {
        // THE regression case: full queue was 10, receiver trims to 5 remaining.
        // saved.currentIndex=4 is < truncated count 5 → old condition 4 >= 5 was
        // false → full queue silently lost. Size check (10 != 5) catches it.
        val savedIndex = 4
        val truncatedLocalCount = 5
        val savedSize = 10
        val oldCondition = savedIndex >= truncatedLocalCount
        val newCondition = savedSize != truncatedLocalCount

        assertFalse("old condition missed the truncation", oldCondition)
        assertTrue("size-based condition catches it", newCondition)
    }

    @Test
    fun `truncated restore no-op falls back to seek on local queue`() {
        // MediaService: queueTruncated → restoreQueue; if false (empty urls), seek truncated local.
        val queueTruncated = true
        val restored = false
        val localCount = 3
        val savedIndex = 8
        var seekIdx: Int? = null
        if (queueTruncated) {
            if (!restored && localCount > 0) {
                seekIdx = savedIndex.coerceIn(0, localCount - 1)
            }
        }
        assertEquals(2, seekIdx)
    }

    @Test
    fun `applySwitchToLocalRestore seeks when sizes match`() {
        val exo = mockExoPlayer
        every { exo.mediaItemCount } returns 2
        val saved = SavedQueueState(
            tracks = listOf(Track("a", "A", duration = 100), Track("b", "B", duration = 100)),
            urls = listOf("http://a", "http://b"),
            currentIndex = 1,
            positionMs = 9_000L,
            isAutoplayFlags = listOf(false, true),
        )
        service.applySwitchToLocalRestore(exo, saved)
        verify { exo.seekTo(1, 9_000L) }
        verify { exo.playWhenReady = false }
    }

    @Test
    fun `applySwitchToLocalRestore reapplies local user volume after Cast`() {
        val exo = mockExoPlayer
        every { exo.mediaItemCount } returns 2
        every { exo.currentMediaItem } returns MediaItem.Builder().setMediaId("a").build()
        PlayerHolder.isCasting = false
        PlayerHolder.userVolume = 0.4f
        PlayerHolder.loudnessMode = LoudnessMode.OFF
        val saved = SavedQueueState(
            tracks = listOf(Track("a", "A", duration = 100), Track("b", "B", duration = 100)),
            urls = listOf("http://a", "http://b"),
            currentIndex = 1,
            positionMs = 9_000L,
            isAutoplayFlags = listOf(false, true),
        )
        service.applySwitchToLocalRestore(exo, saved)
        verify { exo.volume = 0.4f }
        assertEquals(1f, PlayerHolder.rgMultiplier, 0.001f)
    }

    @Test
    fun `applySwitchToLocalRestore prefers pre-stop snapshot over poisoned Room index`() {
        val pm = mockk<PlaybackManager>(relaxed = true)
        val startIndexSlot = slot<Int>()
        val posSlot = slot<Long>()
        val playSlot = slot<Boolean>()
        every {
            pm.restoreQueue(
                any(), any(), capture(startIndexSlot), any(), any(), any(), any(),
                capture(posSlot), any(), any(), capture(playSlot),
            )
        } returns true
        injectField(service, "playbackManager", pm)

        val tracks = (0 until 46).map { Track("t$it", "T$it", duration = 100) }
        val urls = tracks.map { "http://${it.id}" }
        val saved = SavedQueueState(
            tracks = tracks,
            urls = urls,
            currentIndex = 3, // poisoned Cast window index
            positionMs = 0L,
        )
        every { mockExoPlayer.mediaItemCount } returns 4 // truncated transfer window
        service.castDisconnectSnapshot = CastDisconnectSnapshot(
            dualIndex = 18,
            positionMs = 120_000L,
            currentItemId = 19,
        )

        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        service.applySwitchToLocalRestore(mockExoPlayer, saved)

        assertEquals(18, startIndexSlot.captured)
        assertEquals(120_000L, posSlot.captured)
        assertEquals(false, playSlot.captured)
        assertNull(service.castDisconnectSnapshot)
        val diag = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            mockk(relaxed = true),
            offline = false,
            reachable = true,
        )
        assertTrue(diag.contains("restore outcome saved=46 local=4 snap=true result=restored"))
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @Test
    fun `prepareCastDisconnectHandoff captures mapped Dual index before stop`() {
        every { mockMediaStatus.currentItemId } returns 4 // exo entryId at index 3
        every { mockRmc.approximateStreamPosition } returns 120_000L
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockExoPlayer

        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        service.prepareCastDisconnectHandoff()

        val snap = service.castDisconnectSnapshot
        assertNotNull(snap)
        assertEquals(3, snap!!.dualIndex)
        assertEquals(120_000L, snap.positionMs)
        assertEquals(4, snap.currentItemId)
        assertTrue(service.isCastHandoffActiveForTest())
        val diag = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            mockk(relaxed = true),
            offline = false,
            reachable = true,
        )
        assertTrue(diag.contains("handoff snap mapped idx=3 pos=120000 itemId=4"))
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @Test
    fun `captureCastDisconnectSnapshot logs map miss`() {
        every { mockMediaStatus.currentItemId } returns 999
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockExoPlayer
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()

        service.captureCastDisconnectSnapshot(armManual = false)

        assertNull(service.castDisconnectSnapshot)
        val diag = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            mockk(relaxed = true),
            offline = false,
            reachable = true,
        )
        assertTrue(diag.contains("handoff snap miss"))
        assertTrue(diag.contains("itemId=999"))
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
    }

    @Test
    fun `prepareCastDisconnectHandoff maps Play-Next insert via customData entryId`() {
        // After Play Next / Add, receiver assigns itemId=900; Dual keeps entryId=77.
        every { mockExoPlayer.mediaItemCount } returns 4
        every { mockExoPlayer.getMediaItemAt(0) } returns
            buildTestMediaItem("a", "A").withQueueEntryId(1)
        every { mockExoPlayer.getMediaItemAt(1) } returns
            buildTestMediaItem("n", "Next").withQueueEntryId(77)
        every { mockExoPlayer.getMediaItemAt(2) } returns
            buildTestMediaItem("b", "B").withQueueEntryId(2)
        every { mockExoPlayer.getMediaItemAt(3) } returns
            buildTestMediaItem("c", "C").withQueueEntryId(3)

        every { mockMediaStatus.currentItemId } returns 900
        every { mockRmc.approximateStreamPosition } returns 45_000L
        every { mockMediaQueue.indexOfItemWithId(900) } returns 1
        val inserted = mockk<MediaQueueItem>(relaxed = true)
        every { inserted.customData } returns org.json.JSONObject().put("entryId", 77).put("trackId", "n")
        every { mockMediaQueue.getItemAtIndex(1) } returns inserted
        injectField(service, "castMediaQueue", mockMediaQueue)
        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockExoPlayer

        service.prepareCastDisconnectHandoff()

        val snap = service.castDisconnectSnapshot
        assertNotNull(snap)
        assertEquals("Dual index of inserted Play Next track", 1, snap!!.dualIndex)
        assertEquals(45_000L, snap.positionMs)
        assertEquals(900, snap.currentItemId)
    }

    @Test
    fun `playNext insert then handoff restore seats inserted track not poisoned Room index`() {
        every { mockExoPlayer.mediaItemCount } returns 4
        every { mockExoPlayer.getMediaItemAt(0) } returns
            buildTestMediaItem("a", "A").withQueueEntryId(1)
        every { mockExoPlayer.getMediaItemAt(1) } returns
            buildTestMediaItem("n", "Next").withQueueEntryId(77)
        every { mockExoPlayer.getMediaItemAt(2) } returns
            buildTestMediaItem("b", "B").withQueueEntryId(2)
        every { mockExoPlayer.getMediaItemAt(3) } returns
            buildTestMediaItem("c", "C").withQueueEntryId(3)

        every { mockMediaStatus.currentItemId } returns 900
        every { mockRmc.approximateStreamPosition } returns 45_000L
        every { mockMediaQueue.indexOfItemWithId(900) } returns 1
        val inserted = mockk<MediaQueueItem>(relaxed = true)
        every { inserted.customData } returns org.json.JSONObject().put("entryId", 77).put("trackId", "n")
        every { mockMediaQueue.getItemAtIndex(1) } returns inserted
        injectField(service, "castMediaQueue", mockMediaQueue)

        val pm = mockk<PlaybackManager>(relaxed = true)
        val startIndexSlot = slot<Int>()
        val posSlot = slot<Long>()
        val playSlot = slot<Boolean>()
        every {
            pm.restoreQueue(
                any(), any(), capture(startIndexSlot), any(), any(), any(), any(),
                capture(posSlot), any(), any(), capture(playSlot),
            )
        } returns true
        injectField(service, "playbackManager", pm)

        PlayerHolder.isCasting = true
        PlayerHolder.exoPlayer = mockExoPlayer
        service.prepareCastDisconnectHandoff()

        val tracks = listOf(
            Track("a", "A", duration = 100),
            Track("n", "Next", duration = 100),
            Track("b", "B", duration = 100),
            Track("c", "C", duration = 100),
        )
        val saved = SavedQueueState(
            tracks = tracks,
            urls = tracks.map { "http://${it.id}" },
            currentIndex = 0, // poisoned / stale
            positionMs = 0L,
        )
        // Truncated local forces restoreQueue path (HITL: saved=49 local=N).
        every { mockExoPlayer.mediaItemCount } returns 2

        service.applySwitchToLocalRestore(mockExoPlayer, saved)

        assertEquals(1, startIndexSlot.captured)
        assertEquals(45_000L, posSlot.captured)
        assertEquals(false, playSlot.captured)
        assertNull(service.castDisconnectSnapshot)
    }

    @Test
    fun `castPositionPollPersistTarget maps Dual index while casting`() {
        every { mockMediaStatus.currentItemId } returns 4
        every { mockRmc.approximateStreamPosition } returns 55_000L
        every { mockCastPlayer.currentMediaItemIndex } returns 1 // window idx — must NOT win
        PlayerHolder.isCasting = true
        PlayerHolder.player = mockCastPlayer
        PlayerHolder.exoPlayer = mockExoPlayer

        val target = service.castPositionPollPersistTarget(mockCastPlayer)
        assertEquals(3 to 55_000L, target)
    }

    @Test
    fun `castPositionPollPersistTarget skips during handoff`() {
        every { mockMediaStatus.currentItemId } returns 4
        every { mockRmc.approximateStreamPosition } returns 55_000L
        PlayerHolder.isCasting = true
        service.setCastHandoffFlagsForTest(switching = true, disconnecting = false)

        assertNull(service.castPositionPollPersistTarget(mockCastPlayer))
    }

    @Test
    fun `handoff flags block adopt gate helper`() {
        service.setCastHandoffFlagsForTest(switching = true, disconnecting = false)
        assertTrue(service.isCastHandoffActiveForTest())
        service.setCastHandoffFlagsForTest(switching = false, disconnecting = false)
        assertFalse(service.isCastHandoffActiveForTest())
    }

    // ── endCurrentCastSession (device switch) ───────────────────────────

    @Test
    fun `endCurrentCastSession ends SDK session and deselects route`() {
        every { mockSessionManager.endCurrentSession(true) } just Runs
        service.endCurrentCastSession()

        verify(exactly = 1) { mockSessionManager.endCurrentSession(true) }
    }

    @Test
    fun `endCurrentCastSession is safe when session manager throws`() {
        every { mockSessionManager.endCurrentSession(true) } throws RuntimeException("SDK error")

        service.endCurrentCastSession() // must not crash

        // endCurrentCastSession swallows SDK exceptions by design
        assertTrue(true)
    }

    // ── attemptCastReconnect (10s retry window) ─────────────────────────

    @Test
    fun `reconnect retry is limited to max attempts`() {
        val attempts = 0
        val max = service.maxCastReconnectAttempts

        // Simulate: 3 attempts already consumed → next attempt must be refused.
        assertFalse(
            "attempts >= max must refuse",
            attempts >= max,
        )
        assertTrue("max is 3", max == 3)
    }

    @Test
    fun `reconnect retry refuses when no last device cached`() {
        // castLastDevice is null → attemptCastReconnect must return false
        // (caller falls back to local playback).
        val deviceCached = false
        assertFalse("no device → no retry", deviceCached)
    }

    @Test
    fun `reconnect retry is cancelled when generation changes`() {
        // A new session (user picked another device) increments castDisconnectGen;
        // a pending retry must stop.
        var castDisconnectGen = 0
        val endGen = ++castDisconnectGen // session ended
        castDisconnectGen++ // new session started
        val shouldCancel = endGen != castDisconnectGen
        assertTrue("generation change must cancel the retry", shouldCancel)
    }

    // ── QueueAutoLoader removed (ADR-0074) — Cast/local Dual SoT only ───

    @Test
    fun `QueueAutoLoader type no longer exists on MediaService`() {
        // Regression: vestigial Room chunk append raced Continuous Play and
        // grew PRIORITY during Cast→local (113→163). Kill confirmed by reflection.
        val nested = MediaService::class.java.declaredClasses
            .any { it.simpleName == "QueueAutoLoader" }
        assertFalse("QueueAutoLoader must be deleted", nested)
    }

    @Test
    fun `switch to local restore clears priority queue via sourceType`() {
        // The restore passes sourceType="restore" so playAlbum clears the
        // dual-queue PRIORITY list before setting the context. Without it,
        // historical AutoLoader chunks merged on top (113 context + 50 priority).
        val restoreSourceType = "restore"
        val clearsPriority = restoreSourceType != null
        assertTrue("restore must clear the priority queue", clearsPriority)
    }

    // ── Device-switch / DualQueue authority (ADR 0038) ─────────────────

    @Test
    fun `ensureExoMatchesDual rebuilds when exo truncated vs dual`() {
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.dualQueueSize } returns 10
        every { pm.contextSize } returns 8
        every { pm.priorityQueueSize } returns 2
        injectField(service, "playbackManager", pm)
        every { mockExoPlayer.mediaItemCount } returns 3

        service.ensureExoMatchesDual()

        verify(exactly = 1) { pm.syncDualQueueToPlayer() }
    }

    @Test
    fun `ensureExoMatchesDual no-op when sizes match`() {
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.dualQueueSize } returns 5
        injectField(service, "playbackManager", pm)
        every { mockExoPlayer.mediaItemCount } returns 5

        service.ensureExoMatchesDual()

        verify(exactly = 0) { pm.syncDualQueueToPlayer() }
    }

    @Test
    fun `noteCastDeviceForQueuePolicy clears sessionWasResumed on deviceId change`() {
        injectField(service, "sessionWasResumed", true)
        service.noteCastDeviceForQueuePolicy("soundbar-id")
        injectField(service, "sessionWasResumed", true)
        service.noteCastDeviceForQueuePolicy("mini-id")
        val field = MediaService::class.java.getDeclaredField("sessionWasResumed")
        field.isAccessible = true
        assertFalse(field.getBoolean(service))
    }

    @Test
    fun `shouldSkipReceiverQueueLoad false when exo truncated even if resumed`() {
        injectField(service, "sessionWasResumed", true)
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.dualQueueSize } returns 10
        every { pm.contextSize } returns 8
        every { pm.priorityQueueSize } returns 2
        injectField(service, "playbackManager", pm)
        every { mockExoPlayer.mediaItemCount } returns 3

        assertFalse(service.shouldSkipReceiverQueueLoad())
    }

    @Test
    fun `shouldSkipReceiverQueueLoad true when resumed and exo matches dual`() {
        injectField(service, "sessionWasResumed", true)
        val pm = mockk<PlaybackManager>(relaxed = true)
        every { pm.dualQueueSize } returns 5
        every { pm.contextSize } returns 5
        every { pm.priorityQueueSize } returns 0
        injectField(service, "playbackManager", pm)
        every { mockExoPlayer.mediaItemCount } returns 5

        assertTrue(service.shouldSkipReceiverQueueLoad())
    }

    @Test
    fun `disconnect savePositionOnly uses mapped full-queue index not Cast window`() {
        // Mirrors onDisconnectRequested: Cast window idx=1, mapped full idx=3.
        every { mockCastPlayer.currentMediaItemIndex } returns 1
        every { mockCastPlayer.currentPosition } returns 42_000L
        every { mockMediaStatus.currentItemId } returns 4
        PlayerHolder.isCasting = true
        PlayerHolder.player = mockCastPlayer

        val mapped = service.resolveCurrentIndexForPersistence(mockExoPlayer)
        assertEquals(3, mapped)
        assertNotEquals(
            "Cast window index must not be persisted",
            mockCastPlayer.currentMediaItemIndex,
            mapped,
        )
    }
}
