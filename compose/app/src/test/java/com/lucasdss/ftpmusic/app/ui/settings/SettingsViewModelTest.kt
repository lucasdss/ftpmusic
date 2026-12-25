package com.lucasdss.ftpmusic.app.ui.settings

import android.content.Context
import android.content.SharedPreferences
import com.lucasdss.ftpmusic.app.data.cache.AdjustableCacheEvictor
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cache.CellularMediaPolicy
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyHolder
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.cover.CoverStylePackPreference
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.GenreMixDao
import com.lucasdss.ftpmusic.app.data.db.LyricsCacheDao
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.SyncStatus
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.repository.WaveformRepository
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.data.update.AppUpdateChecker
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.ui.components.formatBytes
import com.lucasdss.ftpmusic.app.ui.components.formatDurationMs
import com.lucasdss.ftpmusic.app.ui.components.timeAgo
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val cacheService: CacheService = mockk(relaxed = true)
    private val audioCacheEvictor: AdjustableCacheEvictor = mockk(relaxed = true)
    private val castPreferences: CastPreferences = mockk(relaxed = true)
    /** In-memory store so per-test `put`/`get` stubs never collide with a setUp default. */
    private val persistedValues = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val storage: SecureStorage = mockk<SecureStorage>(relaxed = true).also { s ->
        every { s.get(any()) } answers { persistedValues[firstArg<String>()] }
        every { s.put(any(), any()) } answers {
            val k: String = firstArg()
            val v: String = secondArg()
            persistedValues[k] = v
            true
        }
        every { s.putAll(any()) } answers {
            persistedValues.putAll(firstArg<Map<String, String>>())
            true
        }
        every { s.remove(any()) } answers { persistedValues.remove(firstArg<String>()) }
    }
    private val offlineModeManager: OfflineModeManager = mockk(relaxed = true)
    private val networkPolicyHolder: NetworkPolicyHolder = mockk(relaxed = true)
    private val coverArtFallback: CoverArtFallbackService = mockk(relaxed = true)
    private val playbackManager: PlaybackManager = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)
    private val prefs: SharedPreferences = mockk(relaxed = true)
    private val prefsEditor: SharedPreferences.Editor = mockk(relaxed = true)
    private val metadataDao: CachedMetadataDao = mockk(relaxed = true)
    private val lyricsCacheDao: LyricsCacheDao = mockk(relaxed = true)
    private val playlistDao: PlaylistDao = mockk(relaxed = true)
    private val trackDao: TrackDao = mockk(relaxed = true)
    private val genreMixDao: GenreMixDao = mockk(relaxed = true)
    private val metadataSyncWorker: MetadataSyncWorker = mockk(relaxed = true)
    private val serverConfigStore: com.lucasdss.ftpmusic.app.di.ServerConfigStore = mockk(relaxed = true)
    private val serverProbe: com.lucasdss.ftpmusic.app.data.network.ServerProbe = mockk(relaxed = true)
    private val downloadManager: DownloadManager = mockk(relaxed = true)
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { coverArtFallback.maxCacheBytes } returns 300L * 1024 * 1024
        every { context.getSharedPreferences("ftpmusic_sync", any()) } returns prefs
        every { prefs.edit() } returns prefsEditor
        every { prefsEditor.putLong(any(), any()) } returns prefsEditor
        every { prefsEditor.putInt(any(), any()) } returns prefsEditor
        every { prefsEditor.apply() } just Runs
        every { prefs.getLong("last_metadata_sync_ms", any()) } returns 0
        every { prefs.getLong("metadata_sync_duration_ms", any()) } returns 0
        every { prefs.getLong("last_lyrics_fetch_ms", any()) } returns 0
        every { prefs.getLong("last_full_sync_ms", any()) } returns 0
        every { prefs.getLong("last_delta_sync_ms", any()) } returns 0
        coEvery { metadataDao.albumCount() } returns 0
        every { metadataSyncWorker.status } returns
            kotlinx.coroutines.flow.MutableStateFlow(com.lucasdss.ftpmusic.app.data.db.SyncStatus())
        coEvery { metadataDao.artistCount() } returns 0
        coEvery { lyricsCacheDao.count() } returns 0
        // Default SharedPreferences.Editor for context
        every { prefsEditor.putLong(any(), any()) } returns prefsEditor
        every { prefsEditor.apply() } just Runs
        every { networkPolicyHolder.cellularMediaPolicy } returns
            kotlinx.coroutines.flow.MutableStateFlow(CellularMediaPolicy.AUTO_CACHE)
        every { networkPolicyHolder.librarySyncWifiOnly } returns kotlinx.coroutines.flow.MutableStateFlow(false)
        every { networkPolicyHolder.shouldWarnManualResyncOnCellular() } returns false
        // Relaxed MockK defaults Boolean methods to false — fail-closed Settings needs true.
        every { networkPolicyHolder.setCellularMediaPolicy(any()) } returns true
        every { networkPolicyHolder.setLibrarySyncWifiOnly(any()) } returns true
        every { offlineModeManager.enable() } returns true
        every { offlineModeManager.disable() } returns true
        viewModel =
            createViewModel()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val themedCoverArtCache =
        mockk<com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtCache>(relaxed = true)

    private fun createViewModel(
        coverStylePackPreference: CoverStylePackPreference = mockk(relaxed = true),
    ) = SettingsViewModel(
        context,
        cacheService,
        audioCacheEvictor,
        castPreferences,
        storage,
        offlineModeManager,
        networkPolicyHolder,
        coverArtFallback,
        playbackManager,
        metadataDao,
        lyricsCacheDao,
        playlistDao,
        genreMixDao,
        trackDao,
        metadataSyncWorker,
        serverConfigStore,
        serverProbe,
        mockk(relaxed = true), // searchIndexRebuilder
        mockk<AppUpdateChecker>(relaxed = true),
        mockk<com.lucasdss.ftpmusic.app.data.update.AppUpdateAvailabilityHolder>(relaxed = true).also {
            every { it.available } returns kotlinx.coroutines.flow.MutableStateFlow(null)
        },
        coverStylePackPreference,
        mockk(relaxed = true), // coverCatalog
        mockk(relaxed = true), // themedCoverArtPreference
        themedCoverArtCache,
        mockk<com.lucasdss.ftpmusic.app.party.PartyHealthProbe>(relaxed = true).also { probe ->
            every { probe.last } returns kotlinx.coroutines.flow.MutableStateFlow(null)
            coEvery { probe.probe() } returns null
        },
        mockk(relaxed = true), // partySessionController
        downloadManager,
    )

    @Test
    fun `setOfflineMode true calls enable`() {
        viewModel.setOfflineMode(true)
        verify { offlineModeManager.enable() }
        assertTrue(viewModel.state.value.offlineMode)
    }

    @Test
    fun `setOfflineMode false calls disable`() {
        viewModel.setOfflineMode(false)
        verify { offlineModeManager.disable() }
        assertFalse(viewModel.state.value.offlineMode)
    }

    @Test
    fun `setCastFromPhone updates state and preferences`() {
        viewModel.setCastFromPhone(true)
        verify { castPreferences.castFromPhone = true }
        assertTrue(viewModel.state.value.castFromPhone)
    }

    @Test
    fun `setUseHttpForCast updates state and preferences`() {
        viewModel.setUseHttpForCast(true)
        verify { castPreferences.useHttpForCast = true }
        assertTrue(viewModel.state.value.useHttpForCast)
    }

    @Test
    fun `saveServerSettings normalizes and persists valid input`() {
        viewModel.setServerUrl(" https://music.example.com/navidrome/ ")
        viewModel.setUsername(" user ")
        viewModel.setPassword("secret")

        assertTrue(viewModel.saveServerSettings())

        verify { serverConfigStore.set("https://music.example.com/navidrome", "user", "secret") }
        assertEquals("Settings saved", viewModel.state.value.testResult)
    }

    @Test
    fun `saveServerSettings rejects unsafe public HTTP`() {
        viewModel.setServerUrl("http://example.com")
        viewModel.setUsername("user")
        viewModel.setPassword("secret")

        assertFalse(viewModel.saveServerSettings())

        assertEquals(
            "HTTP is allowed only for private local-network servers",
            viewModel.state.value.testResult,
        )
        verify(exactly = 0) { serverConfigStore.set(any(), any(), any()) }
    }

    @Test
    fun `testConnection rejects invalid input before network setup`() = runTest {
        viewModel.setServerUrl("")
        viewModel.setUsername("user")
        viewModel.setPassword("secret")

        viewModel.testConnection()
        advanceUntilIdle()

        assertEquals("Server URL is required", viewModel.state.value.testResult)
        assertFalse(viewModel.state.value.isTesting)
    }

    // ── v43: Home & Favorites visibility toggles ─────────────────────────

    @Test
    fun `home visibility toggles default to true when storage empty`() {
        assertTrue(viewModel.state.value.showPlaylistsOnHome)
        assertTrue(viewModel.state.value.showFavArtistsSection)
        assertTrue(viewModel.state.value.showFavAlbumsSection)
        assertTrue(viewModel.state.value.showFavRadioSection)
    }

    @Test
    fun `setShowPlaylistsOnHome persists to storage`() {
        viewModel.setShowPlaylistsOnHome(false)
        assertFalse(viewModel.state.value.showPlaylistsOnHome)
        verify { storage.put(SecureStorage.KEY_HOME_SHOW_PLAYLISTS, "false") }
    }

    @Test
    fun `setShowPlaylistsOnHome fails closed when put returns false`() {
        every { storage.put(SecureStorage.KEY_HOME_SHOW_PLAYLISTS, any()) } returns false
        every { context.getString(any()) } returns "Could not save setting securely. Try again."

        viewModel.setShowPlaylistsOnHome(false)

        assertTrue(viewModel.state.value.showPlaylistsOnHome)
        assertEquals(
            "Could not save setting securely. Try again.",
            viewModel.persistToast.value,
        )
    }

    @Test
    fun `setShowFavArtistsSection persists to storage`() {
        viewModel.setShowFavArtistsSection(false)
        assertFalse(viewModel.state.value.showFavArtistsSection)
        verify { storage.put(SecureStorage.KEY_HOME_SHOW_FAV_ARTISTS, "false") }
    }

    @Test
    fun `setShowFavAlbumsSection persists to storage`() {
        viewModel.setShowFavAlbumsSection(false)
        assertFalse(viewModel.state.value.showFavAlbumsSection)
        verify { storage.put(SecureStorage.KEY_HOME_SHOW_FAV_ALBUMS, "false") }
    }

    @Test
    fun `setShowFavRadioSection persists to storage`() {
        viewModel.setShowFavRadioSection(false)
        assertFalse(viewModel.state.value.showFavRadioSection)
        verify { storage.put(SecureStorage.KEY_HOME_SHOW_FAV_RADIO, "false") }
    }

    @Test
    fun `stored home visibility prefs are restored on init`() {
        every { storage.get(SecureStorage.KEY_HOME_SHOW_PLAYLISTS) } returns "false"
        every { storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ARTISTS) } returns "false"
        every { storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ALBUMS) } returns "false"
        every { storage.get(SecureStorage.KEY_HOME_SHOW_FAV_RADIO) } returns "false"
        val vm =
            createViewModel()
        assertFalse(vm.state.value.showPlaylistsOnHome)
        assertFalse(vm.state.value.showFavArtistsSection)
        assertFalse(vm.state.value.showFavAlbumsSection)
        assertFalse(vm.state.value.showFavRadioSection)
    }

    @Test
    fun `setCellularMediaPolicy updates state and holder`() {
        viewModel.setCellularMediaPolicy(CellularMediaPolicy.MINIMAL)
        verify { networkPolicyHolder.setCellularMediaPolicy(CellularMediaPolicy.MINIMAL) }
        assertEquals(CellularMediaPolicy.MINIMAL, viewModel.state.value.cellularMediaPolicy)
    }

    @Test
    fun `setLibrarySyncWifiOnly updates state and holder`() {
        viewModel.setLibrarySyncWifiOnly(true)
        verify { networkPolicyHolder.setLibrarySyncWifiOnly(true) }
        assertTrue(viewModel.state.value.librarySyncWifiOnly)
    }

    @Test
    fun `setAudioCacheQuota updates state, persists bytes and refreshes evictor`() {
        viewModel.setAudioCacheQuota(1500)
        assertEquals(1500, viewModel.state.value.audioCacheQuotaMb)
        verify { storage.put(SecureStorage.KEY_AUDIO_CACHE_MAX_BYTES, (1500L * 1024 * 1024).toString()) }
        verify { audioCacheEvictor.refresh() }
    }

    @Test
    fun `setAudioCacheQuota clamps to 500MB-10GB range`() {
        viewModel.setAudioCacheQuota(100)
        assertEquals(500, viewModel.state.value.audioCacheQuotaMb)
        viewModel.setAudioCacheQuota(50_000)
        assertEquals(10_240, viewModel.state.value.audioCacheQuotaMb)
    }

    @Test
    fun `clearAutoCache calls cacheService`() = runTest(testDispatcher) {
        viewModel.clearAutoCache()
        advanceUntilIdle()
        coVerify { cacheService.clearAutoCache() }
    }

    @Test
    fun `clearDownloads calls cacheService`() = runTest(testDispatcher) {
        viewModel.clearDownloads()
        advanceUntilIdle()
        coVerify { cacheService.clearDownloads() }
    }

    // ── Cover Art Cache Quota ────────────────────────────────────────────────

    @Test
    fun `setCoverArtQuota updates state and fallback service`() {
        every { coverArtFallback.maxCacheBytes = any() } just Runs

        viewModel.setCoverArtQuota(500)

        assertEquals(500, viewModel.state.value.coverArtQuotaMb)
        verify { coverArtFallback.maxCacheBytes = 500L * 1024 * 1024 }
        verify { coverArtFallback.evictIfNeeded() }
        verify { storage.put(SecureStorage.KEY_COVER_ART_QUOTA_MB, "500") }
    }

    @Test
    fun `setSyncIntervalHours reclamps home recent TTL`() = runTest(testDispatcher) {
        viewModel.setHomeRecentTtlMinutes(120)
        assertEquals(120, viewModel.state.value.homeRecentTtlMinutes)

        viewModel.setSyncIntervalHours(1)
        advanceUntilIdle()

        assertEquals(1, viewModel.state.value.syncIntervalHours)
        assertEquals(60, viewModel.state.value.homeRecentTtlMinutes)
        verify {
            storage.putAll(
                match {
                    it[SecureStorage.KEY_SYNC_INTERVAL_HOURS] == "1" &&
                        it[SecureStorage.KEY_HOME_RECENT_TTL_MINUTES] == "60"
                },
            )
        }
    }

    @Test
    fun `setHomeRecentTtlMinutes clamps to sync interval`() {
        viewModel.setSyncIntervalHours(2)
        viewModel.setHomeRecentTtlMinutes(999)
        assertEquals(120, viewModel.state.value.homeRecentTtlMinutes)
    }

    @Test
    fun `refresh loads quota from SecureStorage`() = runTest(testDispatcher) {
        every { storage.get(SecureStorage.KEY_AUDIO_CACHE_MAX_BYTES) } returns (2000L * 1024 * 1024).toString()
        every { storage.get(SecureStorage.KEY_COVER_ART_QUOTA_MB) } returns "500"
        coEvery { metadataDao.albumCount() } returns 120
        every { metadataSyncWorker.status } returns
            kotlinx.coroutines.flow.MutableStateFlow(com.lucasdss.ftpmusic.app.data.db.SyncStatus())
        coEvery { metadataDao.artistCount() } returns 80
        coEvery { metadataDao.cachedTrackCount() } returns 960
        coEvery { metadataDao.sumAlbumSongCounts() } returns 900
        coEvery { trackDao.trackCountAll() } returns 1200
        coEvery { playlistDao.count() } returns 5
        coEvery { trackDao.getDownloadedCount() } returns 42
        coEvery { lyricsCacheDao.count() } returns 15
        every { prefs.getString(MetadataSyncWorker.PREF_LAST_SYNC_MODE, "") } returns "FULL"
        every { prefs.getString(MetadataSyncWorker.PREF_LAST_SYNC_SKIP_REASON, "") } returns ""

        viewModel.refresh()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(120, state.albumCount)
        assertEquals(80, state.artistCount)
        assertEquals(960, state.cachedTrackCount)
        assertEquals(1200, state.searchCorpusTrackCount)
        assertEquals(900, state.albumSongCountSum)
        assertEquals("FULL", state.lastSyncMode)
        assertEquals(5, state.playlistCount)
        assertEquals(42, state.downloadedTrackCount)
        assertEquals(15, state.lyricsCount)
    }

    @Test
    fun `clearCoverArtCache delegates to service and refreshes`() = runTest(testDispatcher) {
        every { coverArtFallback.clearCache() } just Runs
        every { themedCoverArtCache.clearCache() } just Runs

        viewModel.clearCoverArtCache()
        advanceUntilIdle()

        verify { coverArtFallback.clearCache() }
        verify { themedCoverArtCache.clearCache() }
        verify { coverArtFallback.getCacheSizeBytes() }
    }

    @Test
    fun `initial state uses fallback service default quota`() {
        every { coverArtFallback.maxCacheBytes } returns 314572800L // 300MB
        val vm =
            createViewModel()

        assertEquals(300, vm.state.value.coverArtQuotaMb)
    }

    // ── Queue Journal Cap ────────────────────────────────────────────────────

    @Test
    fun `initial state uses default journalCap of 100`() {
        assertEquals(100, viewModel.state.value.journalCap)
    }

    @Test
    fun `setJournalCap updates state`() {
        viewModel.setJournalCap(200)
        assertEquals(200, viewModel.state.value.journalCap)
        verify { playbackManager.setJournalCap(200) }
    }

    @Test
    fun `setJournalCap clamps below minimum to 10`() {
        viewModel.setJournalCap(5)
        assertEquals(10, viewModel.state.value.journalCap)
        verify { playbackManager.setJournalCap(10) }
    }

    @Test
    fun `setJournalCap clamps above maximum to 500`() {
        viewModel.setJournalCap(1000)
        assertEquals(500, viewModel.state.value.journalCap)
        verify { playbackManager.setJournalCap(500) }
    }

    @Test
    fun `setJournalCap persists to SecureStorage`() {
        viewModel.setJournalCap(50)
        verify { storage.put(SecureStorage.KEY_QUEUE_JOURNAL_CAP, "50") }
    }

    @Test
    fun `initial journal cap reads from SecureStorage`() {
        every { storage.get(SecureStorage.KEY_QUEUE_JOURNAL_CAP) } returns "200"
        val vm =
            createViewModel()
        assertEquals(200, vm.state.value.journalCap)
        verify { playbackManager.setJournalCap(200) }
    }

    // ── Library Metrics ───────────────────────────────────────────────────────

    @Test
    fun `library metrics show album and artist counts after refresh`() = runTest(testDispatcher) {
        coEvery { metadataDao.albumCount() } returns 1240
        every { metadataSyncWorker.status } returns
            kotlinx.coroutines.flow.MutableStateFlow(com.lucasdss.ftpmusic.app.data.db.SyncStatus())
        coEvery { metadataDao.artistCount() } returns 890

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(1240, viewModel.state.value.albumCount)
        assertEquals(890, viewModel.state.value.artistCount)
    }

    @Test
    fun `library metrics show last sync time from SharedPrefs`() = runTest(testDispatcher) {
        val now = System.currentTimeMillis()
        every { prefs.getLong("last_metadata_sync_ms", any()) } returns now
        every { prefs.getLong("metadata_sync_duration_ms", any()) } returns 45000

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(now, viewModel.state.value.lastMetadataSyncMs)
        assertEquals(45000, viewModel.state.value.metadataSyncDurationMs)
    }

    @Test
    fun `library metrics show cover art cache size`() = runTest(testDispatcher) {
        every { coverArtFallback.getCacheSizeBytes() } returns 45L * 1024 * 1024 // 45 MB

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(45L * 1024 * 1024, viewModel.state.value.coverArtCacheBytes)
    }

    @Test
    fun `library metrics show cached and downloaded music bytes`() = runTest(testDispatcher) {
        every { cacheService.getAutoCacheBytes() } returns 2L * 1024 * 1024 * 1024 + 300L * 1024 * 1024 // ~2.3 GB
        every { cacheService.getDownloadBytes() } returns 500L * 1024 * 1024 // 500 MB

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(2L * 1024 * 1024 * 1024 + 300L * 1024 * 1024, viewModel.state.value.autoCacheBytes)
        assertEquals(500L * 1024 * 1024, viewModel.state.value.downloadBytes)
    }

    @Test
    fun `library metrics show lyrics count`() = runTest(testDispatcher) {
        coEvery { lyricsCacheDao.count() } returns 142

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(142, viewModel.state.value.lyricsCount)
    }

    @Test
    fun `library metrics show genre count after refresh`() = runTest(testDispatcher) {
        coEvery { genreMixDao.genreCount() } returns 25

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(25, viewModel.state.value.genreCount)
    }

    @Test
    fun `library metrics last lyrics fetch time from SharedPrefs`() = runTest(testDispatcher) {
        val now = System.currentTimeMillis()
        every { prefs.getLong("last_lyrics_fetch_ms", any()) } returns now

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(now, viewModel.state.value.lastLyricsFetchMs)
    }

    // ── Utility Functions ─────────────────────────────────────────────────────

    @Test
    fun `formatBytes returns correct values`() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("500 B", formatBytes(500))
        assertEquals("1 KB", formatBytes(1024))
        assertEquals("45 MB", formatBytes(45L * 1024 * 1024))
        assertEquals("1 GB", formatBytes(1024L * 1024 * 1024))
        assertEquals("2 GB", formatBytes(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun `timeAgo returns correct relative strings`() {
        val now = System.currentTimeMillis()
        assertEquals("0s ago", timeAgo(now))
        assertEquals("45s ago", timeAgo(now - 45_000))
        assertEquals("2m ago", timeAgo(now - 2 * 60_000))
        assertEquals("59m ago", timeAgo(now - 59 * 60_000))
        assertEquals("1h ago", timeAgo(now - 60 * 60_000))
        assertEquals("5h ago", timeAgo(now - 5 * 60 * 60_000))
        assertEquals("2d ago", timeAgo(now - 2 * 24 * 60 * 60_000))
        assertEquals("just now", timeAgo(now + 5000)) // future time
    }

    @Test
    fun `formatDuration returns correct strings`() {
        assertEquals("0s", formatDurationMs(0L))
        assertEquals("45s", formatDurationMs(45_000L))
        assertEquals("1m 30s", formatDurationMs(90_000L))
        assertEquals("2m", formatDurationMs(120_000L))
        assertEquals("5m", formatDurationMs(300_000L))
    }

    // ── v46: Playback notifications feature toggle ─────────────────────

    @Test
    fun `playback notifications default to enabled`() {
        assertTrue(viewModel.state.value.playbackNotificationsEnabled)
    }

    @Test
    fun `setPlaybackNotificationsEnabled persists to storage`() {
        viewModel.setPlaybackNotificationsEnabled(false)
        assertFalse(viewModel.state.value.playbackNotificationsEnabled)
        verify { storage.put(SecureStorage.KEY_PLAYBACK_NOTIFICATIONS, "false") }
    }

    @Test
    fun `stored playback notifications pref is restored on init`() {
        every { storage.get(SecureStorage.KEY_PLAYBACK_NOTIFICATIONS) } returns "false"
        val vm =
            createViewModel()
        assertFalse(vm.state.value.playbackNotificationsEnabled)
    }

    // ── v49: Hide navigation labels ─────────────────────────────────────

    @Test
    fun `hide nav labels default to disabled`() {
        assertFalse(viewModel.state.value.hideNavLabels)
    }

    @Test
    fun `setHideNavLabels persists to storage`() {
        viewModel.setHideNavLabels(true)
        assertTrue(viewModel.state.value.hideNavLabels)
        verify { storage.put(SecureStorage.KEY_NAV_HIDE_LABELS, "true") }
    }

    @Test
    fun `setHideNavLabels false persists to storage`() {
        viewModel.setHideNavLabels(true)
        viewModel.setHideNavLabels(false)
        assertFalse(viewModel.state.value.hideNavLabels)
        verify { storage.put(SecureStorage.KEY_NAV_HIDE_LABELS, "false") }
    }

    @Test
    fun `stored hide nav labels pref is restored on init`() {
        every { storage.get(SecureStorage.KEY_NAV_HIDE_LABELS) } returns "true"
        val vm = createViewModel()
        assertTrue(vm.state.value.hideNavLabels)
    }

    @Test
    fun `invalid hide nav labels pref defaults to false on init`() {
        every { storage.get(SecureStorage.KEY_NAV_HIDE_LABELS) } returns "not-a-bool"
        val vm = createViewModel()
        assertFalse(vm.state.value.hideNavLabels)
    }

    @Test
    fun `stored hide nav labels false is restored on init`() {
        every { storage.get(SecureStorage.KEY_NAV_HIDE_LABELS) } returns "false"
        val vm = createViewModel()
        assertFalse(vm.state.value.hideNavLabels)
    }

    @Test
    fun `player haptics default to enabled`() {
        assertTrue(viewModel.state.value.playerHapticsEnabled)
    }

    @Test
    fun `setPlayerHapticsEnabled false persists to storage`() {
        viewModel.setPlayerHapticsEnabled(false)
        assertFalse(viewModel.state.value.playerHapticsEnabled)
        verify { storage.put(SecureStorage.KEY_PLAYER_HAPTICS_ENABLED, "false") }
    }

    @Test
    fun `setPlayerHapticsEnabled true persists to storage`() {
        viewModel.setPlayerHapticsEnabled(false)
        viewModel.setPlayerHapticsEnabled(true)
        assertTrue(viewModel.state.value.playerHapticsEnabled)
        verify { storage.put(SecureStorage.KEY_PLAYER_HAPTICS_ENABLED, "true") }
    }

    @Test
    fun `stored player haptics pref is restored on init`() {
        every { storage.get(SecureStorage.KEY_PLAYER_HAPTICS_ENABLED) } returns "false"
        val vm = createViewModel()
        assertFalse(vm.state.value.playerHapticsEnabled)
    }

    @Test
    fun `invalid player haptics pref defaults to true on init`() {
        every { storage.get(SecureStorage.KEY_PLAYER_HAPTICS_ENABLED) } returns "yes"
        val vm = createViewModel()
        assertTrue(vm.state.value.playerHapticsEnabled)
    }

    // ── ADR-0104: List chrome prefs ─────────────────────────────────────

    @Test
    fun `list chrome prefs default both on`() {
        val prefs = viewModel.state.value.listChromePrefs
        assertTrue(prefs.showListReactions)
        assertTrue(prefs.showListDuration)
        assertTrue(prefs.showAlbumTrackNumbers)
        assertTrue(prefs.showListSequence)
        assertTrue(prefs.autoCenterNowPlaying)
    }

    @Test
    fun `setShowListReactions persists to storage`() {
        viewModel.setShowListReactions(false)
        assertFalse(viewModel.state.value.listChromePrefs.showListReactions)
        verify { storage.put(SecureStorage.KEY_LIST_SHOW_REACTIONS, "false") }
    }

    @Test
    fun `setShowListDuration persists to storage`() {
        viewModel.setShowListDuration(false)
        assertFalse(viewModel.state.value.listChromePrefs.showListDuration)
        verify { storage.put(SecureStorage.KEY_LIST_SHOW_DURATION, "false") }
    }

    @Test
    fun `setShowAlbumTrackNumbers persists to storage`() {
        viewModel.setShowAlbumTrackNumbers(false)
        assertFalse(viewModel.state.value.listChromePrefs.showAlbumTrackNumbers)
        verify { storage.put(SecureStorage.KEY_LIST_SHOW_ALBUM_TRACK_NUMBERS, "false") }
    }

    @Test
    fun `setShowListSequence persists to storage`() {
        viewModel.setShowListSequence(false)
        assertFalse(viewModel.state.value.listChromePrefs.showListSequence)
        verify { storage.put(SecureStorage.KEY_LIST_SHOW_SEQUENCE, "false") }
    }

    @Test
    fun `setAutoCenterNowPlaying persists to storage`() {
        viewModel.setAutoCenterNowPlaying(false)
        assertFalse(viewModel.state.value.listChromePrefs.autoCenterNowPlaying)
        verify { storage.put(SecureStorage.KEY_LIST_AUTO_CENTER_NOW_PLAYING, "false") }
    }

    @Test
    fun `stored list chrome prefs restored on init`() {
        every { storage.get(SecureStorage.KEY_LIST_SHOW_REACTIONS) } returns "false"
        every { storage.get(SecureStorage.KEY_LIST_SHOW_DURATION) } returns "false"
        every { storage.get(SecureStorage.KEY_LIST_SHOW_ALBUM_TRACK_NUMBERS) } returns "false"
        every { storage.get(SecureStorage.KEY_LIST_SHOW_SEQUENCE) } returns "false"
        every { storage.get(SecureStorage.KEY_LIST_AUTO_CENTER_NOW_PLAYING) } returns "false"
        val vm = createViewModel()
        assertFalse(vm.state.value.listChromePrefs.showListReactions)
        assertFalse(vm.state.value.listChromePrefs.showListDuration)
        assertFalse(vm.state.value.listChromePrefs.showAlbumTrackNumbers)
        assertFalse(vm.state.value.listChromePrefs.showListSequence)
        assertFalse(vm.state.value.listChromePrefs.autoCenterNowPlaying)
    }

    // ── ADR-0183: Player chrome prefs ───────────────────────────────────

    @Test
    fun `player chrome prefs default on with waveform`() {
        val prefs = viewModel.state.value.playerChromePrefs
        assertEquals(com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle.Waveform, prefs.seekStyle)
        assertTrue(prefs.showSleepTimer)
        assertTrue(prefs.showLyricsChip)
        assertTrue(prefs.showReactionsAndRating)
    }

    @Test
    fun `setPlayerSeekStyle persists key`() {
        viewModel.setPlayerSeekStyle(com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle.AppleCapsule)
        assertEquals(
            com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle.AppleCapsule,
            viewModel.state.value.playerChromePrefs.seekStyle,
        )
        verify { storage.put(SecureStorage.KEY_PLAYER_SEEK_STYLE, "apple_capsule") }
    }

    @Test
    fun `setShowSleepTimer persists to storage`() {
        viewModel.setShowSleepTimer(false)
        assertFalse(viewModel.state.value.playerChromePrefs.showSleepTimer)
        verify { storage.put(SecureStorage.KEY_PLAYER_SHOW_SLEEP_TIMER, "false") }
    }

    @Test
    fun `setShowLyricsChip and reactions persist`() {
        viewModel.setShowLyricsChip(false)
        viewModel.setShowReactionsAndRating(false)
        assertFalse(viewModel.state.value.playerChromePrefs.showLyricsChip)
        assertFalse(viewModel.state.value.playerChromePrefs.showReactionsAndRating)
        verify { storage.put(SecureStorage.KEY_PLAYER_SHOW_LYRICS_CHIP, "false") }
        verify { storage.put(SecureStorage.KEY_PLAYER_SHOW_REACTIONS_RATING, "false") }
    }

    @Test
    fun `stored player chrome prefs restored on init`() {
        every { storage.get(SecureStorage.KEY_PLAYER_SEEK_STYLE) } returns "capsule_thin"
        every { storage.get(SecureStorage.KEY_PLAYER_SHOW_SLEEP_TIMER) } returns "false"
        every { storage.get(SecureStorage.KEY_PLAYER_SHOW_LYRICS_CHIP) } returns "false"
        every { storage.get(SecureStorage.KEY_PLAYER_SHOW_REACTIONS_RATING) } returns "false"
        val vm = createViewModel()
        assertEquals(
            com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle.CapsuleThin,
            vm.state.value.playerChromePrefs.seekStyle,
        )
        assertFalse(vm.state.value.playerChromePrefs.showSleepTimer)
        assertFalse(vm.state.value.playerChromePrefs.showLyricsChip)
        assertFalse(vm.state.value.playerChromePrefs.showReactionsAndRating)
    }

    // ── ADR-0099: Typography preferences ────────────────────────────────

    @Test
    fun `typography prefs default to brand defaults`() {
        val prefs = viewModel.state.value.typographyPrefs
        assertEquals(com.lucasdss.ftpmusic.app.ui.UiDensityPreset.Medium, prefs.density)
        assertEquals(1.0f, prefs.headingScale, 0.001f)
        assertEquals(1.0f, prefs.bodyScale, 0.001f)
        assertEquals(1.0f, prefs.labelScale, 0.001f)
        assertEquals(com.lucasdss.ftpmusic.app.ui.UiFontPreset.Outfit, prefs.uiFont)
        assertEquals(com.lucasdss.ftpmusic.app.ui.CaptionFontPreset.Inter, prefs.captionFont)
        assertEquals(com.lucasdss.ftpmusic.app.ui.PrimaryWeightBias.Medium, prefs.weightBias)
    }

    @Test
    fun `setDensity persists preset`() {
        viewModel.setDensity(com.lucasdss.ftpmusic.app.ui.UiDensityPreset.Tiny)
        assertEquals(
            com.lucasdss.ftpmusic.app.ui.UiDensityPreset.Tiny,
            viewModel.state.value.typographyPrefs.density,
        )
        verify {
            storage.putAll(match { it[SecureStorage.KEY_TYPO_DENSITY] == "Tiny" })
        }
    }

    @Test
    fun `setHeadingScale persists clamped value`() {
        viewModel.setHeadingScale(1.27f)
        assertEquals(1.25f, viewModel.state.value.typographyPrefs.headingScale, 0.001f)
        verify {
            storage.putAll(match { it[SecureStorage.KEY_TYPO_HEADING_SCALE] == "1.25" })
        }
    }

    @Test
    fun `setUiFont and setWeightBias persist`() {
        viewModel.setUiFont(com.lucasdss.ftpmusic.app.ui.UiFontPreset.System)
        viewModel.setWeightBias(com.lucasdss.ftpmusic.app.ui.PrimaryWeightBias.Bold)
        assertEquals(
            com.lucasdss.ftpmusic.app.ui.UiFontPreset.System,
            viewModel.state.value.typographyPrefs.uiFont,
        )
        assertEquals(
            com.lucasdss.ftpmusic.app.ui.PrimaryWeightBias.Bold,
            viewModel.state.value.typographyPrefs.weightBias,
        )
        verify {
            storage.putAll(match { it[SecureStorage.KEY_TYPO_UI_FONT] == "System" })
        }
        verify {
            storage.putAll(match { it[SecureStorage.KEY_TYPO_WEIGHT_BIAS] == "Bold" })
        }
    }

    @Test
    fun `resetTypographyPrefs restores defaults and persists`() {
        viewModel.setHeadingScale(1.3f)
        viewModel.setDensity(com.lucasdss.ftpmusic.app.ui.UiDensityPreset.Bigger)
        viewModel.setUiFont(com.lucasdss.ftpmusic.app.ui.UiFontPreset.Inter)
        viewModel.resetTypographyPrefs()
        val prefs = viewModel.state.value.typographyPrefs
        assertEquals(com.lucasdss.ftpmusic.app.ui.TypographyPrefs.DEFAULT, prefs)
        verify {
            storage.putAll(
                match {
                    it[SecureStorage.KEY_TYPO_DENSITY] == "Medium" &&
                        it[SecureStorage.KEY_TYPO_HEADING_SCALE] == "1.0" &&
                        it[SecureStorage.KEY_TYPO_UI_FONT] == "Outfit"
                },
            )
        }
    }

    @Test
    fun `stored typography prefs restored on init`() {
        every { storage.get(SecureStorage.KEY_TYPO_DENSITY) } returns "Big"
        every { storage.get(SecureStorage.KEY_TYPO_HEADING_SCALE) } returns "1.15"
        every { storage.get(SecureStorage.KEY_TYPO_BODY_SCALE) } returns "0.9"
        every { storage.get(SecureStorage.KEY_TYPO_LABEL_SCALE) } returns "1.2"
        every { storage.get(SecureStorage.KEY_TYPO_UI_FONT) } returns "Inter"
        every { storage.get(SecureStorage.KEY_TYPO_CAPTION_FONT) } returns "System"
        every { storage.get(SecureStorage.KEY_TYPO_WEIGHT_BIAS) } returns "Regular"
        val vm = createViewModel()
        val prefs = vm.state.value.typographyPrefs
        assertEquals(com.lucasdss.ftpmusic.app.ui.UiDensityPreset.Big, prefs.density)
        assertEquals(1.15f, prefs.headingScale, 0.001f)
        assertEquals(0.9f, prefs.bodyScale, 0.001f)
        assertEquals(1.2f, prefs.labelScale, 0.001f)
        assertEquals(com.lucasdss.ftpmusic.app.ui.UiFontPreset.Inter, prefs.uiFont)
        assertEquals(com.lucasdss.ftpmusic.app.ui.CaptionFontPreset.System, prefs.captionFont)
        assertEquals(com.lucasdss.ftpmusic.app.ui.PrimaryWeightBias.Regular, prefs.weightBias)
    }

    @Test
    fun `corrupt typography prefs fall back to defaults on init`() {
        every { storage.get(SecureStorage.KEY_TYPO_DENSITY) } returns "Huge"
        every { storage.get(SecureStorage.KEY_TYPO_HEADING_SCALE) } returns "nope"
        every { storage.get(SecureStorage.KEY_TYPO_UI_FONT) } returns "ComicSans"
        every { storage.get(SecureStorage.KEY_TYPO_WEIGHT_BIAS) } returns "Heavy"
        val vm = createViewModel()
        val prefs = vm.state.value.typographyPrefs
        assertEquals(com.lucasdss.ftpmusic.app.ui.UiDensityPreset.Medium, prefs.density)
        assertEquals(1.0f, prefs.headingScale, 0.001f)
        assertEquals(com.lucasdss.ftpmusic.app.ui.UiFontPreset.Outfit, prefs.uiFont)
        assertEquals(com.lucasdss.ftpmusic.app.ui.PrimaryWeightBias.Medium, prefs.weightBias)
    }

    // ── Last.fm / remaining setters ─────────────────────────────────────

    @Test
    fun `setLastFmApiKey persists trimmed key`() {
        viewModel.setLastFmApiKey("  abc123  ")
        assertEquals("abc123", viewModel.state.value.lastFmApiKey)
        assertTrue(viewModel.state.value.lastFmKeySaved)
        verify { storage.put(SecureStorage.KEY_LASTFM_API_KEY, "abc123") }
    }

    @Test
    fun `setLastFmApiKey blank clears key`() {
        viewModel.setLastFmApiKey("keep")
        viewModel.setLastFmApiKey("   ")
        assertEquals("", viewModel.state.value.lastFmApiKey)
        assertFalse(viewModel.state.value.lastFmKeySaved)
        verify { storage.remove(SecureStorage.KEY_LASTFM_API_KEY) }
    }

    @Test
    fun `clearLastFmApiKey removes storage`() {
        viewModel.clearLastFmApiKey()
        verify { storage.remove(SecureStorage.KEY_LASTFM_API_KEY) }
        assertFalse(viewModel.state.value.lastFmKeySaved)
    }

    @Test
    fun `setPreferItunesArt persists`() {
        viewModel.setPreferItunesArt(true)
        assertTrue(viewModel.state.value.preferItunesArt)
        verify { storage.put(SecureStorage.KEY_PREFER_ITUNES_ART, "true") }
    }

    @Test
    fun `setAutoDownloadPlaylists persists`() {
        viewModel.setAutoDownloadPlaylists(false)
        assertFalse(viewModel.state.value.autoDownloadPlaylists)
        verify { storage.put(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS, "false") }
    }

    @Test
    fun `dislike skip defaults on and persists off`() {
        assertTrue(viewModel.state.value.dislikeSkipCurrent)
        viewModel.setDislikeSkipCurrent(false)
        assertFalse(viewModel.state.value.dislikeSkipCurrent)
        verify { storage.put(SecureStorage.KEY_DISLIKE_SKIP_CURRENT, "false") }
    }

    @Test
    fun `stored dislike skip false stays off and garbage stays on`() {
        every { storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT) } returns "false"
        assertFalse(createViewModel().state.value.dislikeSkipCurrent)
        every { storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT) } returns "garbage"
        assertTrue(createViewModel().state.value.dislikeSkipCurrent)
    }

    @Test
    fun `setContinuousPlayEnabled updates playback manager`() {
        viewModel.setContinuousPlayEnabled(false)
        assertFalse(viewModel.state.value.continuousPlayEnabled)
        verify { playbackManager.setContinuousPlayEnabled(false) }
        verify { storage.put(SecureStorage.KEY_CONTINUOUS_PLAY_ENABLED, "false") }
    }

    @Test
    fun `setOverwriteBehavior persists key`() {
        viewModel.setOverwriteBehavior(com.lucasdss.ftpmusic.app.playback.OverwriteBehavior.CLEAN)
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.OverwriteBehavior.CLEAN,
            viewModel.state.value.overwriteBehavior,
        )
        verify { storage.put(SecureStorage.KEY_QUEUE_OVERWRITE_BEHAVIOR, "clean") }
    }

    @Test
    fun `setAddToQueuePlacement persists key`() {
        viewModel.setAddToQueuePlacement(
            com.lucasdss.ftpmusic.app.playback.AddToQueuePlacement.SESSION_END,
        )
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.AddToQueuePlacement.SESSION_END,
            viewModel.state.value.addToQueuePlacement,
        )
        verify { storage.put(SecureStorage.KEY_ADD_TO_QUEUE_PLACEMENT, "session_end") }
    }

    @Test
    fun `setArtistPlayOrder persists key`() {
        viewModel.setArtistPlayOrder(
            com.lucasdss.ftpmusic.app.playback.ArtistPlayOrder.ALBUM_YEAR_DESC,
        )
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.ArtistPlayOrder.ALBUM_YEAR_DESC,
            viewModel.state.value.artistPlayOrder,
        )
        verify { storage.put(SecureStorage.KEY_ARTIST_PLAY_ORDER, "album_year_desc") }
    }

    @Test
    fun `stored push overwrite maps to ASK`() {
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.OverwriteBehavior.ASK,
            com.lucasdss.ftpmusic.app.playback.OverwriteBehavior.fromKey("push"),
        )
    }

    @Test
    fun `setCustomHeaders encodes and updates interceptor`() {
        viewModel.setCustomHeaders(listOf("X-A" to "1", "X-B" to "2"))
        assertEquals(listOf("X-A" to "1", "X-B" to "2"), viewModel.state.value.customHeaders)
        val expected = com.lucasdss.ftpmusic.app.data.preferences.PreferenceBootstrap.encodeCustomHeaders(
            listOf("X-A" to "1", "X-B" to "2"),
        )
        verify { storage.put(SecureStorage.KEY_CUSTOM_HEADERS, expected) }
        assertEquals(
            listOf("X-A" to "1", "X-B" to "2"),
            com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor.headers,
        )
    }

    @Test
    fun `disconnectServer clears credentials and headers`() {
        viewModel.setCustomHeaders(listOf("X-A" to "1"))
        viewModel.setServerUrl("https://music.example.com")
        viewModel.setUsername("user")
        viewModel.setPassword("pass")
        viewModel.disconnectServer()
        assertEquals("", viewModel.state.value.serverUrl)
        assertEquals("", viewModel.state.value.username)
        assertEquals("", viewModel.state.value.password)
        assertTrue(viewModel.state.value.customHeaders.isEmpty())
        verify { storage.put(SecureStorage.KEY_CUSTOM_HEADERS, "") }
        assertTrue(com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor.headers.isEmpty())
    }

    @Test
    fun `setSyncIntervalHours clamps and persists`() {
        viewModel.setSyncIntervalHours(48)
        assertEquals(24, viewModel.state.value.syncIntervalHours)
        verify {
            storage.putAll(match { it[SecureStorage.KEY_SYNC_INTERVAL_HOURS] == "24" })
        }
    }

    @Test
    fun `stored lastfm key restored on init`() {
        every { storage.get(SecureStorage.KEY_LASTFM_API_KEY) } returns "saved-key"
        val vm = createViewModel()
        assertEquals("saved-key", vm.state.value.lastFmApiKey)
        assertTrue(vm.state.value.lastFmKeySaved)
    }

    @Test
    fun `setJournalCap clamps and persists`() {
        viewModel.setJournalCap(5)
        assertEquals(10, viewModel.state.value.journalCap)
        verify { playbackManager.setJournalCap(10) }
        viewModel.setJournalCap(600)
        assertEquals(500, viewModel.state.value.journalCap)
    }

    @Test
    fun `setCoverArtQuota updates service and storage`() {
        viewModel.setCoverArtQuota(200)
        assertEquals(200, viewModel.state.value.coverArtQuotaMb)
        verify { coverArtFallback.maxCacheBytes = 200L * 1024 * 1024 }
        verify { coverArtFallback.evictIfNeeded() }
        verify { storage.put(SecureStorage.KEY_COVER_ART_QUOTA_MB, "200") }
    }

    @Test
    fun `clearCoverArtCache clears and refreshes`() = runTest(testDispatcher) {
        viewModel.clearCoverArtCache()
        advanceUntilIdle()
        verify { coverArtFallback.clearCache() }
        verify { themedCoverArtCache.clearCache() }
    }

    @Test
    fun `setLastFmApiKeyDraft updates state without persist`() {
        viewModel.setLastFmApiKeyDraft("draft-key")
        assertEquals("draft-key", viewModel.state.value.lastFmApiKey)
        verify(exactly = 0) { storage.put(SecureStorage.KEY_LASTFM_API_KEY, any()) }
    }

    @Test
    fun `diagnosticsSnapshot and clearDiagnostics`() {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d("t", "vm-line")
        every { offlineModeManager.isQueueEnabled() } returns false
        val snap = runBlocking { viewModel.diagnosticsSnapshot() }
        assertTrue(snap.contains("vm-line"))
        assertTrue(snap.contains("ftpmusic-ui"))
        assertTrue(snap.contains("share diagnostics"))
        assertTrue(snap.contains("syncIntervalHours="))
        assertTrue(snap.contains("homeRecentFetchedMs="))
        assertTrue(snap.contains("homeRecentTtlMin="))
        assertTrue(snap.contains("tracksLedger="))
        assertTrue(snap.contains("syncMode mode="))
        assertTrue(snap.contains("ringSince="))
        assertTrue(snap.contains("clearCount="))
        assertTrue(snap.contains("workManager "))
        assertTrue(snap.contains(viewModel.appVersionLabel().substringBefore(" (")))
        viewModel.clearDiagnostics()
        assertEquals(1, com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.lineCount())
        val afterClear = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            context,
            offline = false,
            reachable = true,
        )
        assertTrue(afterClear.contains("cleared diagnostics"))
        assertFalse(afterClear.contains("vm-line"))
    }

    @Test
    fun `shareDiagnostics emits snapshot off main`() = runBlocking {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d("t", "share-async-line")
        every { offlineModeManager.isQueueEnabled() } returns false

        viewModel.shareDiagnostics()
        val payload = withTimeout(10_000) { viewModel.shareDiagnosticsEvents.first() }

        assertTrue(payload.contains("share-async-line"))
        assertTrue(payload.contains("share diagnostics"))
        assertTrue(payload.contains("ftpmusic diagnostics"))
    }

    @Test
    fun `setBtResumeEnabled persists modern key`() {
        viewModel.setBtResumeEnabled(true)
        verify { storage.put(SecureStorage.KEY_BT_RESUME_ENABLED, "true") }
        assertTrue(viewModel.state.value.btResumeEnabled)
        viewModel.setBtResumeEnabled(false)
        verify { storage.put(SecureStorage.KEY_BT_RESUME_ENABLED, "false") }
        assertFalse(viewModel.state.value.btResumeEnabled)
    }

    @Test
    fun `setBtResumeMode persists`() {
        viewModel.setBtResumeMode(com.lucasdss.ftpmusic.app.playback.BtResumeMode.ANY)
        verify { storage.put(SecureStorage.KEY_BT_RESUME_MODE, "any") }
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.BtResumeMode.ANY,
            viewModel.state.value.btResumeMode,
        )
    }

    @Test
    fun `setBtIgnoreRemoteStop persists`() {
        viewModel.setBtIgnoreRemoteStop(true)
        verify { storage.put(SecureStorage.KEY_BT_IGNORE_REMOTE_STOP, "true") }
        assertTrue(viewModel.state.value.btIgnoreRemoteStop)
        viewModel.setBtIgnoreRemoteStop(false)
        verify { storage.put(SecureStorage.KEY_BT_IGNORE_REMOTE_STOP, "false") }
        assertFalse(viewModel.state.value.btIgnoreRemoteStop)
    }

    @Test
    fun `setBtDeviceSelected updates allowlist JSON`() {
        viewModel.setBtDeviceSelected("aa:bb:cc:dd:ee:ff", true)
        verify {
            storage.put(
                SecureStorage.KEY_BT_DEVICE_MACS,
                """["AA:BB:CC:DD:EE:FF"]""",
            )
        }
        assertTrue("AA:BB:CC:DD:EE:FF" in viewModel.state.value.btSelectedMacs)
        viewModel.setBtDeviceSelected("AA:BB:CC:DD:EE:FF", false)
        verify { storage.put(SecureStorage.KEY_BT_DEVICE_MACS, "[]") }
        assertTrue(viewModel.state.value.btSelectedMacs.isEmpty())
    }

    // ── ADR-0152: album track order preference ────────────────────────────

    @Test
    fun `album track sort defaults to disc track when unset`() {
        every { storage.get(SecureStorage.KEY_ALBUM_TRACK_SORT) } returns null
        val fresh = createViewModel()
        assertEquals(
            com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.DISC_TRACK,
            fresh.state.value.albumTrackSort,
        )
    }

    @Test
    fun `album track sort loads persisted value from storage`() {
        every { storage.get(SecureStorage.KEY_ALBUM_TRACK_SORT) } returns "play_count_desc"
        val fresh = createViewModel()
        assertEquals(
            com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.PLAY_COUNT_DESC,
            fresh.state.value.albumTrackSort,
        )
    }

    @Test
    fun `setAlbumTrackSort persists and updates state`() {
        viewModel.setAlbumTrackSort(com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.PLAY_COUNT_ASC)
        verify { storage.put(SecureStorage.KEY_ALBUM_TRACK_SORT, "play_count_asc") }
        assertEquals(
            com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.PLAY_COUNT_ASC,
            viewModel.state.value.albumTrackSort,
        )
    }

    @Test
    fun `init seeds coverStylePackId from preference anime`() {
        val pref = mockk<CoverStylePackPreference>(relaxed = true)
        every { pref.current() } returns "anime"
        val catalog = mockk<com.lucasdss.ftpmusic.app.data.cover.DefaultCollectionCoverCatalog>(relaxed = true)
        every { catalog.packs() } returns listOf(
            com.lucasdss.ftpmusic.app.data.cover.DefaultCollectionCoverCatalog.Pack("classic", "Classic", true),
            com.lucasdss.ftpmusic.app.data.cover.DefaultCollectionCoverCatalog.Pack("anime", "Anime", false),
        )
        val vm = SettingsViewModel(
            context,
            cacheService,
            audioCacheEvictor,
            castPreferences,
            storage,
            offlineModeManager,
            networkPolicyHolder,
            coverArtFallback,
            playbackManager,
            metadataDao,
            lyricsCacheDao,
            playlistDao,
            genreMixDao,
            trackDao,
            metadataSyncWorker,
            serverConfigStore,
            serverProbe,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk<com.lucasdss.ftpmusic.app.data.update.AppUpdateAvailabilityHolder>(relaxed = true).also {
                every { it.available } returns kotlinx.coroutines.flow.MutableStateFlow(null)
            },
            pref,
            catalog,
            mockk(relaxed = true), // themedCoverArtPreference
            mockk(relaxed = true), // themedCoverArtCache
            mockk<com.lucasdss.ftpmusic.app.party.PartyHealthProbe>(relaxed = true).also { probe ->
                every { probe.last } returns kotlinx.coroutines.flow.MutableStateFlow(null)
                coEvery { probe.probe() } returns null
            },
            mockk(relaxed = true),
            downloadManager,
        )
        assertEquals("anime", vm.state.value.coverStylePackId)
        assertEquals(
            listOf("classic" to "Classic", "anime" to "Anime"),
            vm.state.value.coverStylePacks,
        )
    }

    @Test
    fun `setCoverStylePack updates state on success`() {
        val pref = mockk<CoverStylePackPreference>(relaxed = true)
        every { pref.current() } returns "classic" andThen "futuristic"
        every { pref.set("futuristic") } returns true
        val vm = createViewModel(coverStylePackPreference = pref)
        assertEquals("classic", vm.state.value.coverStylePackId)

        vm.setCoverStylePack("futuristic")

        verify { pref.set("futuristic") }
        assertEquals("futuristic", vm.state.value.coverStylePackId)
        assertNull(vm.persistToast.value)
    }

    @Test
    fun `setCoverStylePack blank is no-op`() {
        val pref = mockk<CoverStylePackPreference>(relaxed = true)
        every { pref.current() } returns "classic"
        val vm = createViewModel(coverStylePackPreference = pref)

        vm.setCoverStylePack("   ")

        verify(exactly = 0) { pref.set(any()) }
        assertEquals("classic", vm.state.value.coverStylePackId)
    }

    // ── Download quality (ADR-0197) ─────────────────────────────────────────

    @Test
    fun `download quality state is seeded from storage and unknown falls back to Original`() {
        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "saver"
        val vm = createViewModel()
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER,
            vm.state.value.downloadQuality,
        )

        every { storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY) } returns "legacy-bogus"
        val vm2 = createViewModel()
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
            vm2.state.value.downloadQuality,
        )
    }

    @Test
    fun `setDownloadQuality persists updates state and emits prompt when downloads exist`() = runTest {
        coEvery { trackDao.getDownloadedCount() } returns 3
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER)
        advanceUntilIdle()

        verify(exactly = 1) { storage.put(SecureStorage.KEY_DOWNLOAD_QUALITY, "saver") }
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER,
            viewModel.state.value.downloadQuality,
        )
        assertEquals(
            DownloadQualityPrompt(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER, 3),
            viewModel.downloadQualityPrompt.value,
        )
        assertNull(viewModel.persistToast.value)
    }

    @Test
    fun `setDownloadQuality does not prompt when no downloads exist`() = runTest {
        coEvery { trackDao.getDownloadedCount() } returns 0
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.HIGH)
        advanceUntilIdle()

        verify(exactly = 1) { storage.put(SecureStorage.KEY_DOWNLOAD_QUALITY, "high") }
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.HIGH,
            viewModel.state.value.downloadQuality,
        )
        assertNull(viewModel.downloadQualityPrompt.value)
    }

    @Test
    fun `setDownloadQuality same quality is a no-op`() = runTest {
        coEvery { trackDao.getDownloadedCount() } returns 3
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL)
        advanceUntilIdle()

        verify(exactly = 0) { storage.put(SecureStorage.KEY_DOWNLOAD_QUALITY, any()) }
        assertNull(viewModel.downloadQualityPrompt.value)
    }

    @Test
    fun `setDownloadQuality rapid selections keep only latest prompt`() = runTest {
        coEvery { trackDao.getDownloadedCount() } coAnswers {
            kotlinx.coroutines.delay(100)
            3
        }
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.HIGH)
        runCurrent()
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER)
        advanceUntilIdle()

        assertEquals(
            DownloadQualityPrompt(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER, 3),
            viewModel.downloadQualityPrompt.value,
        )
    }

    @Test
    fun `dismissRedownload cancels a pending prompt count`() = runTest {
        coEvery { trackDao.getDownloadedCount() } coAnswers {
            kotlinx.coroutines.delay(100)
            2
        }
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.HIGH)
        runCurrent()
        viewModel.dismissRedownload()
        advanceUntilIdle()

        assertNull(viewModel.downloadQualityPrompt.value)
    }

    @Test
    fun `setDownloadQuality persist failure is fail-closed state unchanged no prompt`() = runTest {
        every { context.getString(com.lucasdss.ftpmusic.app.R.string.settings_persist_failed) } returns "failed"
        val blocked = createViewModel()
        // Drain the init-time refresh() before re-stubbing so the recorded
        // getDownloadedCount() call belongs to init, not to setDownloadQuality.
        advanceUntilIdle()
        clearMocks(trackDao)
        every { storage.put(SecureStorage.KEY_DOWNLOAD_QUALITY, com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER.key) } returns false
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
            blocked.state.value.downloadQuality,
        )

        blocked.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER)
        advanceUntilIdle()

        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.ORIGINAL,
            blocked.state.value.downloadQuality,
        )
        assertNull(blocked.downloadQualityPrompt.value)
        assertEquals("failed", blocked.persistToast.value)
        // The failed put short-circuits before the prompt-count query.
        coVerify(exactly = 0) { trackDao.getDownloadedCount() }
    }

    @Test
    fun `setDownloadQuality prompt count failure surfaces toast and no prompt`() = runTest {
        coEvery { trackDao.getDownloadedCount() } throws RuntimeException("db down")
        every { context.getString(com.lucasdss.ftpmusic.app.R.string.settings_persist_failed) } returns "failed"
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.STANDARD)
        advanceUntilIdle()

        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.STANDARD,
            viewModel.state.value.downloadQuality,
        )
        assertNull(viewModel.downloadQualityPrompt.value)
        assertEquals("failed", viewModel.persistToast.value)
    }

    @Test
    fun `confirmRedownload calls redownloadAll once with ids and prompt quality then clears`() = runTest {
        coEvery { trackDao.getDownloadedCount() } returns 2
        coEvery { trackDao.getDownloadedTrackIds() } returns listOf("t1", "t2")
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER)
        advanceUntilIdle()
        assertEquals(2, viewModel.downloadQualityPrompt.value?.count)

        viewModel.confirmRedownload()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            downloadManager.redownloadAll(
                listOf("t1", "t2"),
                com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.SAVER,
            )
        }
        assertNull(viewModel.downloadQualityPrompt.value)
        // Second call is a no-op once the prompt is cleared.
        viewModel.confirmRedownload()
        advanceUntilIdle()
        coVerify(exactly = 1) { downloadManager.redownloadAll(any(), any()) }
    }

    @Test
    fun `dismissRedownload clears prompt without calling redownloadAll`() = runTest {
        coEvery { trackDao.getDownloadedCount() } returns 1
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.HIGH)
        advanceUntilIdle()
        assertNotNull(viewModel.downloadQualityPrompt.value)

        viewModel.dismissRedownload()
        advanceUntilIdle()

        assertNull(viewModel.downloadQualityPrompt.value)
        coVerify(exactly = 0) { downloadManager.redownloadAll(any(), any()) }
        coVerify(exactly = 0) { trackDao.getDownloadedTrackIds() }
        coVerify(exactly = 0) { downloadManager.redownload(any(), any(), any()) }
        // Setting itself stays persisted after "Keep existing".
        assertEquals(
            com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.HIGH,
            viewModel.state.value.downloadQuality,
        )
    }

    @Test
    fun `confirmRedownload surfaces redownload failure and still clears prompt`() = runTest {
        coEvery { trackDao.getDownloadedCount() } returns 1
        coEvery { trackDao.getDownloadedTrackIds() } returns listOf("t1")
        coEvery { downloadManager.redownloadAll(any(), any()) } throws RuntimeException("io")
        every { context.getString(com.lucasdss.ftpmusic.app.R.string.settings_persist_failed) } returns "failed"
        viewModel.setDownloadQuality(com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.STANDARD)
        advanceUntilIdle()

        viewModel.confirmRedownload()
        advanceUntilIdle()

        assertNull(viewModel.downloadQualityPrompt.value)
        assertEquals("failed", viewModel.persistToast.value)
        coVerify(exactly = 1) { downloadManager.redownloadAll(listOf("t1"), com.lucasdss.ftpmusic.app.data.cache.DownloadQuality.STANDARD) }
    }

    @Test
    fun `confirmRedownload without prompt is a no-op`() = runTest {
        viewModel.confirmRedownload()
        advanceUntilIdle()
        coVerify(exactly = 0) { downloadManager.redownloadAll(any(), any()) }
        coVerify(exactly = 0) { trackDao.getDownloadedTrackIds() }
    }

    @Test
    fun `setLoudnessReference persists ebu23 and updates holder`() {
        val exo = mockk<androidx.media3.common.Player>(relaxed = true)
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.exoPlayer = exo
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.player = exo
        every { exo.currentMediaItem } returns null
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessMode =
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.TRACK
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.rgMultiplier = 0.5f
        viewModel.setLoudnessReference(com.lucasdss.ftpmusic.app.playback.LoudnessReference.EBU23)
        verify { storage.put(SecureStorage.KEY_LOUDNESS_TARGET, "ebu23") }
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.LoudnessReference.EBU23,
            viewModel.state.value.loudnessReference,
        )
        assertEquals(-23f, com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessTargetLufs, 0.001f)
        // reapplyLoudness runs even with no current item and resets multiplier to unity.
        assertEquals(1f, com.lucasdss.ftpmusic.app.playback.PlayerHolder.rgMultiplier, 0.001f)
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessTargetLufs =
            com.lucasdss.ftpmusic.app.playback.LoudnessReference.RG18.lufs
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.exoPlayer = null
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.player = null
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessMode =
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.OFF
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.rgMultiplier = 1f
    }

    @Test
    fun `setLoudnessReference fails closed when persist fails`() {
        every { storage.put(SecureStorage.KEY_LOUDNESS_TARGET, any()) } returns false
        every { context.getString(any()) } returns "Could not save setting securely. Try again."
        val before = viewModel.state.value.loudnessReference
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessTargetLufs = -18f
        viewModel.setLoudnessReference(com.lucasdss.ftpmusic.app.playback.LoudnessReference.EBU23)
        assertEquals(before, viewModel.state.value.loudnessReference)
        assertEquals(-18f, com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessTargetLufs, 0.001f)
        assertEquals(
            "Could not save setting securely. Try again.",
            viewModel.persistToast.value,
        )
    }

    @Test
    fun `setLoudnessMode cached-only and offline LUFS persist and fail closed`() {
        viewModel.setLoudnessMode(com.lucasdss.ftpmusic.app.playback.LoudnessMode.TRACK)
        verify { storage.put(SecureStorage.KEY_LOUDNESS_LEVELING, "track") }
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.TRACK,
            com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessMode,
        )
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.TRACK,
            viewModel.state.value.loudnessMode,
        )

        viewModel.setLoudnessCachedOnly(true)
        verify { storage.put(SecureStorage.KEY_LOUDNESS_CACHED_ONLY, "true") }
        assertTrue(com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessCachedOnly)
        assertTrue(viewModel.state.value.loudnessCachedOnly)

        coEvery { trackDao.clearFailedLocalReplayGainSentinels() } returns 0
        viewModel.setLoudnessOfflineLufs(true)
        verify { storage.put(SecureStorage.KEY_LOUDNESS_OFFLINE_LUFS, "true") }
        assertTrue(com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessOfflineLufsEnabled)
        assertTrue(viewModel.state.value.loudnessOfflineLufs)
        runBlocking {
            val deadline = System.currentTimeMillis() + 2_000
            var cleared = false
            while (System.currentTimeMillis() < deadline) {
                try {
                    coVerify(exactly = 1) { trackDao.clearFailedLocalReplayGainSentinels() }
                    cleared = true
                    break
                } catch (_: Throwable) {
                    kotlinx.coroutines.delay(40)
                }
            }
            assertTrue(cleared)
        }

        every { storage.put(SecureStorage.KEY_LOUDNESS_LEVELING, any()) } returns false
        every { context.getString(any()) } returns "Could not save setting securely. Try again."
        viewModel.setLoudnessMode(com.lucasdss.ftpmusic.app.playback.LoudnessMode.ALBUM)
        assertEquals(
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.TRACK,
            com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessMode,
        )
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessMode =
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.OFF
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessCachedOnly = false
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessOfflineLufsEnabled = false
    }

    @Test
    fun `setCastRgTranscode persists and fails closed`() {
        viewModel.setCastRgTranscode(true)
        verify { storage.put(SecureStorage.KEY_CAST_RG_TRANSCODE, "true") }
        assertTrue(viewModel.state.value.castRgTranscode)

        every { storage.put(SecureStorage.KEY_CAST_RG_TRANSCODE, any()) } returns false
        every { context.getString(any()) } returns "Could not save setting securely. Try again."
        viewModel.setCastRgTranscode(false)
        assertTrue(viewModel.state.value.castRgTranscode)
    }

    @Test
    fun `setCoverStylePack fails closed when put returns false`() {
        val pref = mockk<CoverStylePackPreference>(relaxed = true)
        every { pref.current() } returns "classic"
        every { pref.set("noir") } returns false
        every { context.getString(any()) } returns "Could not save setting securely. Try again."
        val vm = createViewModel(coverStylePackPreference = pref)

        vm.setCoverStylePack("noir")

        assertEquals("classic", vm.state.value.coverStylePackId)
        assertEquals(
            "Could not save setting securely. Try again.",
            vm.persistToast.value,
        )
    }
}
