package com.lucasdss.ftpmusic.app.ui.settings

import android.app.Activity
import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cache.CacheService
import com.lucasdss.ftpmusic.app.data.cache.CellularMediaPolicy
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.cache.DownloadQuality
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyHolder
import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.GenreMixDao
import com.lucasdss.ftpmusic.app.data.db.HomeRecentCache
import com.lucasdss.ftpmusic.app.data.db.LyricsCacheDao
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.db.SyncScheduleWorker
import com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor
import com.lucasdss.ftpmusic.app.data.cover.CoverStylePackPreference
import com.lucasdss.ftpmusic.app.data.cover.DefaultCollectionCoverCatalog
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtCache
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtPreference
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.data.update.AppUpdateAvailabilityHolder
import com.lucasdss.ftpmusic.app.data.update.AppUpdateChecker
import com.lucasdss.ftpmusic.app.data.update.FlexibleInstallEvent
import com.lucasdss.ftpmusic.app.data.update.UpdateCheckResult
import com.lucasdss.ftpmusic.app.party.PartyHealthProbe
import com.lucasdss.ftpmusic.app.playback.AutoConnectAlertNotifier
import com.lucasdss.ftpmusic.app.playback.CastPreferences
import com.lucasdss.ftpmusic.app.playback.OverwriteBehavior
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.ui.CaptionFontPreset
import com.lucasdss.ftpmusic.app.ui.ListChromePrefs
import com.lucasdss.ftpmusic.app.ui.PlayerChromePrefs
import com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle
import com.lucasdss.ftpmusic.app.ui.PrimaryWeightBias
import com.lucasdss.ftpmusic.app.ui.TypographyPrefs
import com.lucasdss.ftpmusic.app.ui.UiDensityPreset
import com.lucasdss.ftpmusic.app.ui.UiFontPreset
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** ADR-0197 Q2: pending confirmation when downloads exist and quality changed. */
data class DownloadQualityPrompt(val quality: DownloadQuality, val count: Int)

data class SettingsUiState(
    val autoCacheBytes: Long = 0,
    val downloadBytes: Long = 0,
    val downloadQuality: DownloadQuality = DownloadQuality.DEFAULT,
    val audioCacheQuotaMb: Int = 2000,
    val coverArtQuotaMb: Int = 300,
    val coverArtCacheBytes: Long = 0,
    /** ADR 0151 / ADR-0194: active coupled theme + cover style pack. */
    val coverStylePackId: String = "classic",
    val coverStylePacks: List<Pair<String, String>> = emptyList(),
    /** Apply theme filter recipes to in-app album/artist art. */
    val themedCoverArt: Boolean = false,
    val castFromPhone: Boolean = false,
    val useHttpForCast: Boolean = true,
    val cellularMediaPolicy: CellularMediaPolicy = CellularMediaPolicy.AUTO_CACHE,
    val librarySyncWifiOnly: Boolean = false,
    val autoDownloadPlaylists: Boolean = true,
    val offlineMode: Boolean = false,
    val castDeviceName: String? = null,
    val customHeaders: List<Pair<String, String>> = emptyList(),
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val testResult: String? = null,
    val isTesting: Boolean = false,
    val journalCap: Int = 100,
    val continuousPlayEnabled: Boolean = true,
    val loudnessLevelingEnabled: Boolean = false,
    val loudnessMode: com.lucasdss.ftpmusic.app.playback.LoudnessMode =
        com.lucasdss.ftpmusic.app.playback.LoudnessMode.OFF,
    val loudnessCachedOnly: Boolean = false,
    val loudnessOfflineLufs: Boolean = false,
    val loudnessReference: com.lucasdss.ftpmusic.app.playback.LoudnessReference =
        com.lucasdss.ftpmusic.app.playback.LoudnessReference.RG18,
    val castRgTranscode: Boolean = false,
    /** Dislike of the current song skips. Missing pref means on. */
    val dislikeSkipCurrent: Boolean = true,
    /** ADR-0135: Add to Queue placement (Apple/Spotify vs YTM). */
    val addToQueuePlacement: com.lucasdss.ftpmusic.app.playback.AddToQueuePlacement =
        com.lucasdss.ftpmusic.app.playback.AddToQueuePlacement.MANUAL_END,
    /** ADR-0145: Artist Play All order (default Shuffle albums). */
    val artistPlayOrder: com.lucasdss.ftpmusic.app.playback.ArtistPlayOrder =
        com.lucasdss.ftpmusic.app.playback.ArtistPlayOrder.SHUFFLE_ALBUMS,
    /** ADR-0152: Album detail track order (default disc → track ascending). */
    val albumTrackSort: com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort =
        com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.DISC_TRACK,
    // Library Metrics
    val albumCount: Int = 0,
    val artistCount: Int = 0,
    val cachedTrackCount: Int = 0,
    /** Search corpus size (`tracks` table). */
    val searchCorpusTrackCount: Int = 0,
    /** Sum of per-album song_count fields. */
    val albumSongCountSum: Int = 0,
    val playlistCount: Int = 0,
    val downloadedTrackCount: Int = 0,
    val lyricsCount: Int = 0,
    val genreCount: Int = 0,
    val lastMetadataSyncMs: Long = 0,
    val metadataSyncDurationMs: Long = 0,
    val lastLyricsFetchMs: Long = 0,
    val lastFullSyncMs: Long = 0,
    val lastDeltaSyncMs: Long = 0,
    /** Last completed mode: FULL / DELTA / empty. */
    val lastSyncMode: String = "",
    /** Last syncNow skip reason (empty when last attempt ran). */
    val lastSyncSkipReason: String = "",
    val isResyncing: Boolean = false,
    val syncIntervalHours: Int = 12,
    /** Home Recently Added refresh TTL (minutes); max = syncIntervalHours * 60. */
    val homeRecentTtlMinutes: Int = 5,
    val preferItunesArt: Boolean = false,
    val searchLyricsEnabled: Boolean = false,
    val overwriteBehavior: OverwriteBehavior = OverwriteBehavior.ASK,
    // v43: Home & Favorites section visibility (default all ON)
    val showPlaylistsOnHome: Boolean = true,
    val showFavArtistsSection: Boolean = true,
    val showFavAlbumsSection: Boolean = true,
    val showFavRadioSection: Boolean = true,
    // v46: Playback notifications feature toggle (default ON). OFF still posts
    // the FGS-satisfying minimal notification, without media controls/art.
    val playbackNotificationsEnabled: Boolean = true,
    /** ADR-0158: first Android Auto connect availability alert (default ON). */
    val aaConnectAlertEnabled: Boolean = true,
    // v49: Hide bottom-nav labels (icon-only). Default OFF = labels shown.
    val hideNavLabels: Boolean = false,
    /** Appearance: Now Playing scrub / transport haptics (default ON). */
    val playerHapticsEnabled: Boolean = true,
    // ADR-0099: Typography preferences (role scales + curated fonts + weight)
    val typographyPrefs: TypographyPrefs = TypographyPrefs.DEFAULT,
    // ADR-0104: Track list chrome (reactions + duration); defaults ON
    val listChromePrefs: ListChromePrefs = ListChromePrefs.DEFAULT,
    // ADR-0183: Now Playing chrome + seek style; defaults ON / Waveform
    val playerChromePrefs: PlayerChromePrefs = PlayerChromePrefs.DEFAULT,
    // Last.fm API key (masked in UI when non-blank after save)
    val lastFmApiKey: String = "",
    val lastFmKeySaved: Boolean = false,
    // ADR-0072 / ADR-0154: Bluetooth A2DP auto play
    val btResumeEnabled: Boolean = false,
    val btResumeMode: com.lucasdss.ftpmusic.app.playback.BtResumeMode =
        com.lucasdss.ftpmusic.app.playback.BtResumeMode.SELECTED,
    val btSelectedMacs: Set<String> = emptySet(),
    val btBondedDevices: List<com.lucasdss.ftpmusic.app.playback.BondedBtDevice> = emptyList(),
    val btHasConnectPermission: Boolean = false,
    /** ADR-0154: remap remote Stop → Pause. */
    val btIgnoreRemoteStop: Boolean = false,
    /** ADR-0119: PowerManager ignoring battery optimizations. */
    val btBatteryUnrestricted: Boolean = true,
    /** ADR-0119: system notifications enabled (POST_NOTIFICATIONS / app setting). */
    val btNotificationsEnabled: Boolean = true,
    val isDefaultMusicApp: Boolean = false,
    val defaultMusicRoleAvailable: Boolean = false,
    /** Play Store update check (Settings → About; ADR-0113). */
    val updateCheck: UpdateCheckUi = UpdateCheckUi.Idle,
    /** Session sidecar probe (`GET /rest/ext/party/health`); false on ND-only. */
    val sessionSidecarAvailable: Boolean = false,
    val sessionVersion: String = "",
    val sessionBuild: String = "",
    val sessionProtocolVersion: Int = 0,
    val sessionPush: String = "",
    val sessionNdReachable: Boolean = false,
    val sessionCapabilities: List<String> = emptyList(),
    val partyAvailable: Boolean = false,
    val libraryUploadAvailable: Boolean = false,
)

/** UI state for manual Play update check. */
sealed class UpdateCheckUi {
    data object Idle : UpdateCheckUi()
    data object Checking : UpdateCheckUi()
    data object UpToDate : UpdateCheckUi()
    data class Available(val availableVersionCode: Int, val flexibleAllowed: Boolean) : UpdateCheckUi()
    data class InProgress(val availableVersionCode: Int) : UpdateCheckUi()
    data object ReadyToInstall : UpdateCheckUi()
    data class Error(val message: String) : UpdateCheckUi()
}

/** One-shot events for SettingsScreen to start Play UI or open the listing. */
sealed class AppUpdateEvent {
    data object StartFlexibleUpdate : AppUpdateEvent()
    data class OpenPlayStore(val packageName: String) : AppUpdateEvent()
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cacheService: CacheService,
    private val audioCacheEvictor: com.lucasdss.ftpmusic.app.data.cache.AdjustableCacheEvictor,
    private val castPreferences: CastPreferences,
    private val storage: SecureStorage,
    private val offlineModeManager: OfflineModeManager,
    private val networkPolicyHolder: NetworkPolicyHolder,
    private val coverArtFallback: CoverArtFallbackService,
    private val playbackManager: PlaybackManager,
    private val metadataDao: CachedMetadataDao,
    private val lyricsCacheDao: LyricsCacheDao,
    private val playlistDao: com.lucasdss.ftpmusic.app.data.db.PlaylistDao,
    private val genreMixDao: GenreMixDao,
    private val trackDao: com.lucasdss.ftpmusic.app.data.db.TrackDao,
    private val metadataSyncWorker: MetadataSyncWorker,
    private val serverConfigStore: com.lucasdss.ftpmusic.app.di.ServerConfigStore,
    private val serverProbe: com.lucasdss.ftpmusic.app.data.network.ServerProbe,
    private val searchIndexRebuilder: com.lucasdss.ftpmusic.app.data.search.SearchIndexRebuilder,
    private val appUpdateChecker: AppUpdateChecker,
    private val appUpdateAvailabilityHolder: AppUpdateAvailabilityHolder,
    private val coverStylePackPreference: CoverStylePackPreference,
    private val coverCatalog: DefaultCollectionCoverCatalog,
    private val themedCoverArtPreference: ThemedCoverArtPreference,
    private val themedCoverArtCache: ThemedCoverArtCache,
    private val partyHealthProbe: PartyHealthProbe,
    private val partySessionController: com.lucasdss.ftpmusic.app.party.PartySessionController,
    private val downloadManager: DownloadManager,
) : ViewModel() {

    private val _downloadQualityPrompt = MutableStateFlow<DownloadQualityPrompt?>(null)
    val downloadQualityPrompt: StateFlow<DownloadQualityPrompt?> = _downloadQualityPrompt.asStateFlow()
    private var downloadQualityPromptJob: Job? = null


    private val _persistToast = MutableStateFlow<String?>(null)
    val persistToast: StateFlow<String?> = _persistToast.asStateFlow()

    fun clearPersistToast() {
        _persistToast.value = null
    }

    /** Durable write; surfaces a toast and returns false on failure (fail-closed). */
    private fun persist(key: String, value: String): Boolean {
        if (storage.put(key, value)) return true
        _persistToast.value = context.getString(R.string.settings_persist_failed)
        return false
    }

    private fun persistAll(values: Map<String, String>): Boolean {
        if (storage.putAll(values)) return true
        _persistToast.value = context.getString(R.string.settings_persist_failed)
        return false
    }

    private val _state = MutableStateFlow(
        SettingsUiState(
            coverArtQuotaMb = (coverArtFallback.maxCacheBytes / (1024 * 1024)).toInt(),
        ),
    )
    val state: StateFlow<SettingsUiState> = _state

    init {
        // Load persisted quotas
        val savedAudioCacheBytes = storage.get(SecureStorage.KEY_AUDIO_CACHE_MAX_BYTES)?.toLongOrNull()
            ?.takeIf { it > 0 }
            ?: com.lucasdss.ftpmusic.app.data.cache.AdjustableCacheEvictor.DEFAULT_MAX_BYTES
        val savedCoverArtQuota = storage.get(SecureStorage.KEY_COVER_ART_QUOTA_MB)?.toIntOrNull() ?: 300
        val savedCoverStylePack = coverStylePackPreference.current()
        val coverPackRows = coverCatalog.packs().map { it.id to it.label }
        coverArtFallback.maxCacheBytes = savedCoverArtQuota.toLong() * 1024 * 1024
        refresh()
        val headers = loadCustomHeaders()
        val savedJournalCap = storage.get(SecureStorage.KEY_QUEUE_JOURNAL_CAP)?.toIntOrNull()
        val resolvedJournalCap = savedJournalCap ?: 100
        playbackManager.setJournalCap(resolvedJournalCap)
        val savedContinuousPlay = storage.get(SecureStorage.KEY_CONTINUOUS_PLAY_ENABLED)?.toBooleanStrictOrNull()
        val resolvedContinuousPlay = savedContinuousPlay ?: true
        playbackManager.setContinuousPlayEnabled(resolvedContinuousPlay)
        val resolvedLoudnessMode =
            com.lucasdss.ftpmusic.app.playback.LoudnessMode.fromStorage(
                storage.get(SecureStorage.KEY_LOUDNESS_LEVELING),
            )
        val resolvedLoudnessCachedOnly =
            storage.get(SecureStorage.KEY_LOUDNESS_CACHED_ONLY)?.toBooleanStrictOrNull() ?: false
        val resolvedLoudnessOfflineLufs =
            storage.get(SecureStorage.KEY_LOUDNESS_OFFLINE_LUFS)?.toBooleanStrictOrNull() ?: false
        val resolvedLoudnessReference =
            com.lucasdss.ftpmusic.app.playback.LoudnessReference.fromStorage(
                storage.get(SecureStorage.KEY_LOUDNESS_TARGET),
            )
        val resolvedCastRg =
            storage.get(SecureStorage.KEY_CAST_RG_TRANSCODE)?.toBooleanStrictOrNull() ?: false
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessMode = resolvedLoudnessMode
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessCachedOnly = resolvedLoudnessCachedOnly
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessOfflineLufsEnabled =
            resolvedLoudnessOfflineLufs
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessTargetLufs =
            resolvedLoudnessReference.lufs
        val resolvedLoudness = resolvedLoudnessMode != com.lucasdss.ftpmusic.app.playback.LoudnessMode.OFF
        val savedSyncInterval = storage.get(SecureStorage.KEY_SYNC_INTERVAL_HOURS)?.toIntOrNull()
        val syncHours = savedSyncInterval ?: 12
        val savedHomeRecentTtl = com.lucasdss.ftpmusic.app.data.db.HomeRecentCache.clampTtlMinutes(
            storage.get(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES)?.toIntOrNull()
                ?: com.lucasdss.ftpmusic.app.data.db.HomeRecentCache.DEFAULT_TTL_MINUTES,
            syncHours,
        )
        val savedPreferItunesArt = storage.get(SecureStorage.KEY_PREFER_ITUNES_ART)?.toBooleanStrictOrNull() ?: false
        val rawSearchLyrics = storage.get(SecureStorage.KEY_SEARCH_LYRICS)
        val savedSearchLyrics = rawSearchLyrics?.toBooleanStrictOrNull() ?: false
        val savedShowPlaylists = storage.get(SecureStorage.KEY_HOME_SHOW_PLAYLISTS)?.toBooleanStrictOrNull() ?: true
        val savedShowFavArtists = storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ARTISTS)?.toBooleanStrictOrNull() ?: true
        val savedShowFavAlbums = storage.get(SecureStorage.KEY_HOME_SHOW_FAV_ALBUMS)?.toBooleanStrictOrNull() ?: true
        val savedShowFavRadio = storage.get(SecureStorage.KEY_HOME_SHOW_FAV_RADIO)?.toBooleanStrictOrNull() ?: true
        val savedPlaybackNotifications =
            storage.get(SecureStorage.KEY_PLAYBACK_NOTIFICATIONS)?.toBooleanStrictOrNull() ?: true
        val savedAaConnectAlert =
            storage.get(SecureStorage.KEY_AA_CONNECT_ALERT_ENABLED)?.toBooleanStrictOrNull() ?: true
        val savedHideNavLabels =
            storage.get(SecureStorage.KEY_NAV_HIDE_LABELS)?.toBooleanStrictOrNull() ?: false
        val savedPlayerHaptics =
            storage.get(SecureStorage.KEY_PLAYER_HAPTICS_ENABLED)?.toBooleanStrictOrNull() ?: true
        val savedTypographyPrefs = loadTypographyPrefs()
        val savedListChromePrefs = loadListChromePrefs()
        val savedPlayerChromePrefs = loadPlayerChromePrefs()
        // ADR-0105: cellular media + sync Wi-Fi-only (holder already initialized at app start).
        val savedCellularPolicy = networkPolicyHolder.cellularMediaPolicy.value
        val savedSyncWifiOnly = networkPolicyHolder.librarySyncWifiOnly.value
        _state.value = _state.value.copy(
            audioCacheQuotaMb = (savedAudioCacheBytes / (1024 * 1024)).toInt(),
            downloadQuality = DownloadQuality.fromKey(
                storage.get(SecureStorage.KEY_DOWNLOAD_QUALITY),
            ),
            coverArtQuotaMb = savedCoverArtQuota,
            coverStylePackId = savedCoverStylePack,
            coverStylePacks = coverPackRows,
            themedCoverArt = themedCoverArtPreference.current(),
            castFromPhone = castPreferences.castFromPhone,
            useHttpForCast = castPreferences.useHttpForCast,
            customHeaders = headers,
            autoDownloadPlaylists =
                storage.get(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS)?.toBooleanStrictOrNull() ?: true,
            cellularMediaPolicy = savedCellularPolicy,
            librarySyncWifiOnly = savedSyncWifiOnly,
            offlineMode = storage.get(SecureStorage.KEY_OFFLINE_MODE)?.toBooleanStrictOrNull() ?: false,
            serverUrl = storage.get(SecureStorage.KEY_URL) ?: "",
            username = storage.get(SecureStorage.KEY_USERNAME) ?: "",
            password = storage.get(SecureStorage.KEY_PASSWORD) ?: "",
            journalCap = resolvedJournalCap,
            continuousPlayEnabled = resolvedContinuousPlay,
            loudnessLevelingEnabled = resolvedLoudness,
            loudnessMode = resolvedLoudnessMode,
            loudnessCachedOnly = resolvedLoudnessCachedOnly,
            loudnessOfflineLufs = resolvedLoudnessOfflineLufs,
            loudnessReference = resolvedLoudnessReference,
            castRgTranscode = resolvedCastRg,
            dislikeSkipCurrent = storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT)
                ?.toBooleanStrictOrNull() ?: true,
            addToQueuePlacement = com.lucasdss.ftpmusic.app.playback.AddToQueuePlacement.fromKey(
                storage.get(SecureStorage.KEY_ADD_TO_QUEUE_PLACEMENT),
            ),
            artistPlayOrder = com.lucasdss.ftpmusic.app.playback.ArtistPlayOrder.fromKey(
                storage.get(SecureStorage.KEY_ARTIST_PLAY_ORDER),
            ),
            albumTrackSort = com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort.fromKey(
                storage.get(SecureStorage.KEY_ALBUM_TRACK_SORT),
            ),
            syncIntervalHours = syncHours,
            homeRecentTtlMinutes = savedHomeRecentTtl,
            preferItunesArt = savedPreferItunesArt,
            searchLyricsEnabled = savedSearchLyrics,
            overwriteBehavior = com.lucasdss.ftpmusic.app.playback.OverwriteBehavior.fromKey(
                storage.get(SecureStorage.KEY_QUEUE_OVERWRITE_BEHAVIOR),
            ),
            showPlaylistsOnHome = savedShowPlaylists,
            showFavArtistsSection = savedShowFavArtists,
            showFavAlbumsSection = savedShowFavAlbums,
            showFavRadioSection = savedShowFavRadio,
            playbackNotificationsEnabled = savedPlaybackNotifications,
            aaConnectAlertEnabled = savedAaConnectAlert,
            hideNavLabels = savedHideNavLabels,
            playerHapticsEnabled = savedPlayerHaptics,
            typographyPrefs = savedTypographyPrefs,
            listChromePrefs = savedListChromePrefs,
            playerChromePrefs = savedPlayerChromePrefs,
            castDeviceName = com.lucasdss.ftpmusic.app.playback.PlayerHolder.castDeviceName,
            lastFmApiKey = storage.get(SecureStorage.KEY_LASTFM_API_KEY).orEmpty(),
            lastFmKeySaved = !storage.get(SecureStorage.KEY_LASTFM_API_KEY).isNullOrBlank(),
            btResumeEnabled = com.lucasdss.ftpmusic.app.playback.BtResumeStorage.isEnabled(storage),
            btResumeMode = com.lucasdss.ftpmusic.app.playback.BtResumeStorage.mode(storage),
            btSelectedMacs = com.lucasdss.ftpmusic.app.playback.BtResumeStorage.allowlist(storage),
            btIgnoreRemoteStop =
                com.lucasdss.ftpmusic.app.playback.BtResumeStorage.ignoreRemoteStop(storage),
        )
        // ADR-0140: seed About update row from tray holder so "Update" CTA lands
        // on an actionable Available state (no extra Play round-trip).
        appUpdateAvailabilityHolder.available.value?.let { update ->
            _state.value = _state.value.copy(
                updateCheck = UpdateCheckUi.Available(
                    availableVersionCode = update.versionCode,
                    flexibleAllowed = update.flexibleAllowed,
                ),
            )
        }
        // Bonded-device / role refresh needs a real Context (permissions + BT
        // adapter). Settings UI calls refreshBtResumeState() from LaunchedEffect;
        // skip here so unit tests with a mock Context stay green.
        viewModelScope.launch {
            maybeEnableSearchLyricsDefault()
        }
        viewModelScope.launch {
            var wasRunning = false
            metadataSyncWorker.status.collect { s ->
                val finishedDrain = wasRunning && !s.isRunning && s.drainComplete
                wasRunning = s.isRunning
                _state.value = _state.value.copy(isResyncing = s.isRunning)
                if (finishedDrain) {
                    refreshIfStale(force = true)
                }
            }
        }
    }

    private var lastRefreshMs: Long = 0L

    /** Coalesce multi-collector RESUMED refreshes (Activity-scoped VM). */
    fun refreshIfStale(ttlMs: Long = 2_000L, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastRefreshMs < ttlMs) return
        lastRefreshMs = now
        refresh()
    }

    /** Phase-6: unset preference + cached lyrics → default-on + rebuild. */
    private suspend fun maybeEnableSearchLyricsDefault() {
        val enabled = com.lucasdss.ftpmusic.app.data.search.SearchLyricsDefaults.maybeEnable(
            storage,
            lyricsCacheDao,
        ) {
            searchIndexRebuilder.scheduleRebuild(debounceMs = 500L)
        }
        if (enabled) {
            _state.value = _state.value.copy(searchLyricsEnabled = true)
        }
    }

    private fun loadCustomHeaders(): List<Pair<String, String>> {
        val raw = storage.get(SecureStorage.KEY_CUSTOM_HEADERS) ?: return emptyList()
        val headers = com.lucasdss.ftpmusic.app.data.preferences.PreferenceBootstrap.parseCustomHeaders(raw)
        CustomHeadersInterceptor.updateHeaders(headers)
        return headers
    }

    fun setCastFromPhone(enabled: Boolean) {
        castPreferences.castFromPhone = enabled
        _state.value = _state.value.copy(castFromPhone = enabled)
    }

    fun setUseHttpForCast(enabled: Boolean) {
        castPreferences.useHttpForCast = enabled
        _state.value = _state.value.copy(useHttpForCast = enabled)
    }

    fun setOfflineMode(enabled: Boolean) {
        val ok = if (enabled) offlineModeManager.enable() else offlineModeManager.disable()
        if (!ok) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(offlineMode = enabled)
    }

    fun setCellularMediaPolicy(policy: CellularMediaPolicy) {
        if (!networkPolicyHolder.setCellularMediaPolicy(policy)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(cellularMediaPolicy = policy)
    }

    fun setLibrarySyncWifiOnly(enabled: Boolean) {
        if (!networkPolicyHolder.setLibrarySyncWifiOnly(enabled)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(librarySyncWifiOnly = enabled)
    }

    /** True when manual Resync should warn about cellular data (ADR-0105). */
    fun shouldWarnResyncOnCellular(): Boolean = networkPolicyHolder.shouldWarnManualResyncOnCellular()

    /** Hard local on cellular — Resync cannot run until Wi‑Fi. */
    fun shouldBlockResyncOnCellular(): Boolean =
        com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.isCellularHardLocal()

    fun setPreferItunesArt(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_PREFER_ITUNES_ART, enabled.toString())) return
        _state.value = _state.value.copy(preferItunesArt = enabled)
    }

    fun setSearchLyricsEnabled(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_SEARCH_LYRICS, enabled.toString())) return
        _state.value = _state.value.copy(searchLyricsEnabled = enabled)
        searchIndexRebuilder.scheduleRebuild(debounceMs = 500L)
    }

    fun setAutoDownloadPlaylists(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS, enabled.toString())) return
        _state.value = _state.value.copy(autoDownloadPlaylists = enabled)
    }

    /**
     * ADR-0197: persist the download quality ceiling. Persist failure is
     * fail-closed (state and prompt unchanged). When downloads already exist,
     * emit a prompt asking whether to re-download them at the new level.
     */
    fun setDownloadQuality(quality: DownloadQuality) {
        if (quality == _state.value.downloadQuality) return
        if (!persist(SecureStorage.KEY_DOWNLOAD_QUALITY, quality.key)) return
        _state.value = _state.value.copy(downloadQuality = quality)
        downloadQualityPromptJob?.cancel()
        downloadQualityPromptJob = viewModelScope.launch {
            val count = try {
                trackDao.getDownloadedCount()
            } catch (_: Exception) {
                _persistToast.value = context.getString(R.string.settings_persist_failed)
                return@launch
            }
            _downloadQualityPrompt.value = if (count > 0) {
                DownloadQualityPrompt(quality, count)
            } else {
                null
            }
        }
    }

    /** Re-download every existing download at the prompted level (old file kept until swap). */
    fun confirmRedownload() {
        val prompt = _downloadQualityPrompt.value ?: return
        _downloadQualityPrompt.value = null
        downloadQualityPromptJob?.cancel()
        downloadQualityPromptJob = null
        viewModelScope.launch {
            try {
                downloadManager.redownloadAll(trackDao.getDownloadedTrackIds(), prompt.quality)
            } catch (_: Exception) {
                _persistToast.value = context.getString(R.string.settings_persist_failed)
            }
        }
    }

    fun dismissRedownload() {
        downloadQualityPromptJob?.cancel()
        downloadQualityPromptJob = null
        _downloadQualityPrompt.value = null
    }

    fun setLastFmApiKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            clearLastFmApiKey()
            return
        }
        if (!persist(SecureStorage.KEY_LASTFM_API_KEY, trimmed)) return
        _state.value = _state.value.copy(lastFmApiKey = trimmed, lastFmKeySaved = true)
    }

    fun clearLastFmApiKey() {
        storage.remove(SecureStorage.KEY_LASTFM_API_KEY)
        _state.value = _state.value.copy(lastFmApiKey = "", lastFmKeySaved = false)
    }

    fun setLastFmApiKeyDraft(key: String) {
        _state.value = _state.value.copy(lastFmApiKey = key)
    }

    // v43: Home section visibility toggles — persist to SecureStorage, apply live.
    fun setShowPlaylistsOnHome(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_HOME_SHOW_PLAYLISTS, enabled.toString())) return
        _state.value = _state.value.copy(showPlaylistsOnHome = enabled)
    }

    fun setShowFavArtistsSection(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_HOME_SHOW_FAV_ARTISTS, enabled.toString())) return
        _state.value = _state.value.copy(showFavArtistsSection = enabled)
    }

    fun setShowFavAlbumsSection(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_HOME_SHOW_FAV_ALBUMS, enabled.toString())) return
        _state.value = _state.value.copy(showFavAlbumsSection = enabled)
    }

    fun setShowFavRadioSection(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_HOME_SHOW_FAV_RADIO, enabled.toString())) return
        _state.value = _state.value.copy(showFavRadioSection = enabled)
    }

    // v46: Playback notifications feature toggle. OFF keeps the FGS-satisfying
    // minimal notification (silent, no controls/art) — Android's foreground
    // service contract forbids a completely absent notification while playing.
    fun setAaConnectAlertEnabled(enabled: Boolean) {
        if (!AutoConnectAlertNotifier.setAlertsEnabled(storage, enabled)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(aaConnectAlertEnabled = enabled)
    }

    fun setPlaybackNotificationsEnabled(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_PLAYBACK_NOTIFICATIONS, enabled.toString())) return
        _state.value = _state.value.copy(playbackNotificationsEnabled = enabled)
    }

    // v49: Hide bottom-nav labels (icon-only). Live via activity-scoped SettingsVM.
    fun setHideNavLabels(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_NAV_HIDE_LABELS, enabled.toString())) return
        _state.value = _state.value.copy(hideNavLabels = enabled)
    }

    fun setPlayerHapticsEnabled(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_PLAYER_HAPTICS_ENABLED, enabled.toString())) return
        _state.value = _state.value.copy(playerHapticsEnabled = enabled)
    }

    private fun loadTypographyPrefs(): TypographyPrefs = TypographyPrefs(
        density = UiDensityPreset.fromStorage(storage.get(SecureStorage.KEY_TYPO_DENSITY)),
        headingScale = TypographyPrefs.parseScale(storage.get(SecureStorage.KEY_TYPO_HEADING_SCALE)),
        bodyScale = TypographyPrefs.parseScale(storage.get(SecureStorage.KEY_TYPO_BODY_SCALE)),
        labelScale = TypographyPrefs.parseScale(storage.get(SecureStorage.KEY_TYPO_LABEL_SCALE)),
        uiFont = UiFontPreset.fromStorage(storage.get(SecureStorage.KEY_TYPO_UI_FONT)),
        captionFont = CaptionFontPreset.fromStorage(storage.get(SecureStorage.KEY_TYPO_CAPTION_FONT)),
        weightBias = PrimaryWeightBias.fromStorage(storage.get(SecureStorage.KEY_TYPO_WEIGHT_BIAS)),
    ).clamped()

    private fun persistTypographyPrefs(prefs: TypographyPrefs) {
        val clamped = prefs.clamped()
        val ok = persistAll(
            mapOf(
                SecureStorage.KEY_TYPO_DENSITY to clamped.density.name,
                SecureStorage.KEY_TYPO_HEADING_SCALE to clamped.headingScale.toString(),
                SecureStorage.KEY_TYPO_BODY_SCALE to clamped.bodyScale.toString(),
                SecureStorage.KEY_TYPO_LABEL_SCALE to clamped.labelScale.toString(),
                SecureStorage.KEY_TYPO_UI_FONT to clamped.uiFont.name,
                SecureStorage.KEY_TYPO_CAPTION_FONT to clamped.captionFont.name,
                SecureStorage.KEY_TYPO_WEIGHT_BIAS to clamped.weightBias.name,
            ),
        )
        if (!ok) return
        _state.value = _state.value.copy(typographyPrefs = clamped)
    }

    fun setTypographyPrefs(prefs: TypographyPrefs) {
        persistTypographyPrefs(prefs)
    }

    fun setDensity(preset: UiDensityPreset) {
        persistTypographyPrefs(_state.value.typographyPrefs.copy(density = preset))
    }

    fun setHeadingScale(scale: Float) {
        persistTypographyPrefs(_state.value.typographyPrefs.copy(headingScale = scale))
    }

    fun setBodyScale(scale: Float) {
        persistTypographyPrefs(_state.value.typographyPrefs.copy(bodyScale = scale))
    }

    fun setLabelScale(scale: Float) {
        persistTypographyPrefs(_state.value.typographyPrefs.copy(labelScale = scale))
    }

    fun setUiFont(preset: UiFontPreset) {
        persistTypographyPrefs(_state.value.typographyPrefs.copy(uiFont = preset))
    }

    fun setCaptionFont(preset: CaptionFontPreset) {
        persistTypographyPrefs(_state.value.typographyPrefs.copy(captionFont = preset))
    }

    fun setWeightBias(bias: PrimaryWeightBias) {
        persistTypographyPrefs(_state.value.typographyPrefs.copy(weightBias = bias))
    }

    fun resetTypographyPrefs() {
        persistTypographyPrefs(TypographyPrefs.DEFAULT)
    }

    private fun loadListChromePrefs(): ListChromePrefs = ListChromePrefs(
        showListReactions =
            storage.get(SecureStorage.KEY_LIST_SHOW_REACTIONS)?.toBooleanStrictOrNull() ?: true,
        showListDuration =
            storage.get(SecureStorage.KEY_LIST_SHOW_DURATION)?.toBooleanStrictOrNull() ?: true,
        showAlbumTrackNumbers =
            storage.get(SecureStorage.KEY_LIST_SHOW_ALBUM_TRACK_NUMBERS)?.toBooleanStrictOrNull()
                ?: true,
        showListSequence =
            storage.get(SecureStorage.KEY_LIST_SHOW_SEQUENCE)?.toBooleanStrictOrNull() ?: true,
        autoCenterNowPlaying =
            storage.get(SecureStorage.KEY_LIST_AUTO_CENTER_NOW_PLAYING)?.toBooleanStrictOrNull()
                ?: true,
    )

    fun setShowListReactions(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_LIST_SHOW_REACTIONS, enabled.toString())) return
        _state.value = _state.value.copy(
            listChromePrefs = _state.value.listChromePrefs.copy(showListReactions = enabled),
        )
    }

    fun setShowListDuration(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_LIST_SHOW_DURATION, enabled.toString())) return
        _state.value = _state.value.copy(
            listChromePrefs = _state.value.listChromePrefs.copy(showListDuration = enabled),
        )
    }

    fun setShowAlbumTrackNumbers(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_LIST_SHOW_ALBUM_TRACK_NUMBERS, enabled.toString())) return
        _state.value = _state.value.copy(
            listChromePrefs = _state.value.listChromePrefs.copy(showAlbumTrackNumbers = enabled),
        )
    }

    /** Legacy pref write; no longer drives leading chrome (ADR-0189). */
    fun setShowListSequence(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_LIST_SHOW_SEQUENCE, enabled.toString())) return
        _state.value = _state.value.copy(
            listChromePrefs = _state.value.listChromePrefs.copy(showListSequence = enabled),
        )
    }

    fun setAutoCenterNowPlaying(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_LIST_AUTO_CENTER_NOW_PLAYING, enabled.toString())) return
        _state.value = _state.value.copy(
            listChromePrefs = _state.value.listChromePrefs.copy(autoCenterNowPlaying = enabled),
        )
    }

    private fun loadPlayerChromePrefs(): PlayerChromePrefs = PlayerChromePrefs(
        seekStyle = PlayerSeekStyle.fromKey(storage.get(SecureStorage.KEY_PLAYER_SEEK_STYLE)),
        showSleepTimer =
            storage.get(SecureStorage.KEY_PLAYER_SHOW_SLEEP_TIMER)?.toBooleanStrictOrNull() ?: true,
        showLyricsChip =
            storage.get(SecureStorage.KEY_PLAYER_SHOW_LYRICS_CHIP)?.toBooleanStrictOrNull() ?: true,
        showReactionsAndRating =
            storage.get(SecureStorage.KEY_PLAYER_SHOW_REACTIONS_RATING)?.toBooleanStrictOrNull()
                ?: true,
    )

    fun setPlayerSeekStyle(style: PlayerSeekStyle) {
        if (!persist(SecureStorage.KEY_PLAYER_SEEK_STYLE, style.key)) return
        _state.value = _state.value.copy(
            playerChromePrefs = _state.value.playerChromePrefs.copy(seekStyle = style),
        )
    }

    fun setShowSleepTimer(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_PLAYER_SHOW_SLEEP_TIMER, enabled.toString())) return
        _state.value = _state.value.copy(
            playerChromePrefs = _state.value.playerChromePrefs.copy(showSleepTimer = enabled),
        )
    }

    fun setShowLyricsChip(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_PLAYER_SHOW_LYRICS_CHIP, enabled.toString())) return
        _state.value = _state.value.copy(
            playerChromePrefs = _state.value.playerChromePrefs.copy(showLyricsChip = enabled),
        )
    }

    fun setShowReactionsAndRating(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_PLAYER_SHOW_REACTIONS_RATING, enabled.toString())) return
        _state.value = _state.value.copy(
            playerChromePrefs = _state.value.playerChromePrefs.copy(showReactionsAndRating = enabled),
        )
    }

    fun setSyncIntervalHours(hours: Int) {
        val clamped = hours.coerceIn(1, 24)
        val reclampedTtl = com.lucasdss.ftpmusic.app.data.db.HomeRecentCache.clampTtlMinutes(
            _state.value.homeRecentTtlMinutes,
            clamped,
        )
        if (!persistAll(
                mapOf(
                    SecureStorage.KEY_SYNC_INTERVAL_HOURS to clamped.toString(),
                    SecureStorage.KEY_HOME_RECENT_TTL_MINUTES to reclampedTtl.toString(),
                ),
            )
        ) {
            return
        }
        _state.value = _state.value.copy(
            syncIntervalHours = clamped,
            homeRecentTtlMinutes = reclampedTtl,
        )
        // Reschedule WorkManager with new interval + sync Wi-Fi-only constraint.
        networkPolicyHolder.rescheduleMetadataSync()
    }

    fun setHomeRecentTtlMinutes(minutes: Int) {
        val clamped = com.lucasdss.ftpmusic.app.data.db.HomeRecentCache.clampTtlMinutes(
            minutes,
            _state.value.syncIntervalHours,
        )
        if (!persist(SecureStorage.KEY_HOME_RECENT_TTL_MINUTES, clamped.toString())) return
        _state.value = _state.value.copy(homeRecentTtlMinutes = clamped)
    }

    fun setCustomHeaders(headers: List<Pair<String, String>>) {
        // Keep draft empty rows in UI; interceptor + storage get sanitized pairs only.
        val encoded = com.lucasdss.ftpmusic.app.data.preferences.PreferenceBootstrap.encodeCustomHeaders(headers)
        if (!persist(SecureStorage.KEY_CUSTOM_HEADERS, encoded)) return
        CustomHeadersInterceptor.updateHeaders(headers)
        _state.value = _state.value.copy(customHeaders = headers)
    }

    /** Clear credentials + custom headers and end party (Disconnect). */
    fun disconnectServer() {
        serverConfigStore.set("", "", "")
        CustomHeadersInterceptor.clearHeaders()
        // Best-effort durable clear; credentials already wiped via ServerConfigStore.
        persist(SecureStorage.KEY_CUSTOM_HEADERS, "")
        _state.value = _state.value.copy(
            serverUrl = "",
            username = "",
            password = "",
            customHeaders = emptyList(),
            testResult = null,
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { partySessionController.endPartyForCredentialChange() }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching { partyHealthProbe.probe() }
            val prefs = context.getSharedPreferences(MetadataSyncWorker.PREFS_NAME, Context.MODE_PRIVATE)
            val totalAlbums = metadataDao.albumCount()
            val health = partyHealthProbe.last.value
            _state.value = _state.value.copy(
                autoCacheBytes = cacheService.getAutoCacheBytes(),
                downloadBytes = cacheService.getDownloadBytes(),
                coverArtCacheBytes = coverArtFallback.getCacheSizeBytes(),
                lastMetadataSyncMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_METADATA_SYNC_MS, 0),
                metadataSyncDurationMs = prefs.getLong(MetadataSyncWorker.PREF_METADATA_SYNC_DURATION_MS, 0),
                lastLyricsFetchMs = prefs.getLong("last_lyrics_fetch_ms", 0),
                lastFullSyncMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_FULL_SYNC_MS, 0),
                lastDeltaSyncMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_DELTA_SYNC_MS, 0),
                lastSyncMode = prefs.getString(MetadataSyncWorker.PREF_LAST_SYNC_MODE, "") ?: "",
                lastSyncSkipReason = prefs.getString(MetadataSyncWorker.PREF_LAST_SYNC_SKIP_REASON, "") ?: "",
                albumCount = totalAlbums,
                artistCount = metadataDao.artistCount(),
                cachedTrackCount = metadataDao.cachedTrackCount(),
                searchCorpusTrackCount = trackDao.trackCountAll(),
                albumSongCountSum = metadataDao.sumAlbumSongCounts(),
                playlistCount = playlistDao.count(),
                downloadedTrackCount = trackDao.getDownloadedCount(),
                lyricsCount = lyricsCacheDao.count(),
                genreCount = genreMixDao.genreCount(),
                castDeviceName = com.lucasdss.ftpmusic.app.playback.PlayerHolder.castDeviceName,
                sessionSidecarAvailable = health?.ok == true,
                sessionVersion = health?.version.orEmpty(),
                sessionBuild = health?.build.orEmpty(),
                sessionProtocolVersion = health?.protocolVersion ?: 0,
                sessionPush = health?.push.orEmpty(),
                sessionNdReachable = health?.ndReachable == true,
                sessionCapabilities = health?.capabilities.orEmpty(),
                partyAvailable = health?.isUsable() == true,
                libraryUploadAvailable = health?.isLibraryUploadAvailable() == true,
            )
        }
    }

    /** Unified audio cache size (auto-cache + streaming; downloads are pinned and don't count).
     *  Range 500 MB – 10 GB. Applies immediately via the evictor. */
    fun setAudioCacheQuota(mb: Int) {
        val clamped = mb.coerceIn(500, 10_240)
        if (!persist(
                SecureStorage.KEY_AUDIO_CACHE_MAX_BYTES,
                (clamped.toLong() * 1024 * 1024).toString(),
            )
        ) {
            return
        }
        _state.value = _state.value.copy(audioCacheQuotaMb = clamped)
        // Notify evictor to re-read the limit and evict immediately if needed
        audioCacheEvictor.refresh()
    }

    fun setJournalCap(cap: Int) {
        val clamped = cap.coerceIn(10, 500)
        if (!persist(SecureStorage.KEY_QUEUE_JOURNAL_CAP, clamped.toString())) return
        playbackManager.setJournalCap(clamped)
        _state.value = _state.value.copy(journalCap = clamped)
    }

    fun refreshBtResumeState() {
        val hasPerm = try {
            com.lucasdss.ftpmusic.app.playback.BluetoothBondedDevices.hasConnectPermission(context)
        } catch (_: Exception) {
            false
        }
        val bonded = if (hasPerm) {
            try {
                com.lucasdss.ftpmusic.app.playback.BluetoothBondedDevices.list(context)
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        val roleHeld = try {
            com.lucasdss.ftpmusic.app.playback.DefaultMusicRoleHelper.isRoleHeld(context)
        } catch (_: Exception) {
            false
        }
        val roleAvailable = try {
            com.lucasdss.ftpmusic.app.playback.DefaultMusicRoleHelper.isRoleAvailable(context)
        } catch (_: Exception) {
            true
        }
        val batteryOk = try {
            com.lucasdss.ftpmusic.app.playback.BatteryOptimizationHelper.isUnrestricted(context)
        } catch (_: Exception) {
            true
        }
        val notifsOk = try {
            androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Exception) {
            true
        }
        _state.value = _state.value.copy(
            btHasConnectPermission = hasPerm,
            btBondedDevices = bonded,
            btBatteryUnrestricted = batteryOk,
            btNotificationsEnabled = notifsOk,
            isDefaultMusicApp = roleHeld,
            defaultMusicRoleAvailable = roleAvailable,
            btResumeEnabled = com.lucasdss.ftpmusic.app.playback.BtResumeStorage.isEnabled(storage),
            btResumeMode = com.lucasdss.ftpmusic.app.playback.BtResumeStorage.mode(storage),
            btSelectedMacs = com.lucasdss.ftpmusic.app.playback.BtResumeStorage.allowlist(storage),
            btIgnoreRemoteStop =
                com.lucasdss.ftpmusic.app.playback.BtResumeStorage.ignoreRemoteStop(storage),
        )
    }

    fun setBtResumeEnabled(enabled: Boolean) {
        if (!com.lucasdss.ftpmusic.app.playback.BtResumeStorage.setEnabled(storage, enabled)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(btResumeEnabled = enabled)
        if (enabled) {
            // Enabling autoplay makes the one-shot tip unnecessary.
            com.lucasdss.ftpmusic.app.playback.BtAutoplayTip.markShown(storage)
        }
    }

    /** Post-setup / A2DP discoverability tip when autoplay is still OFF. */
    fun maybeOfferBtAutoplayTip(reason: String) {
        com.lucasdss.ftpmusic.app.playback.BtAutoplayTip.maybeOffer(storage, reason)
    }

    fun dismissBtAutoplayTip() {
        com.lucasdss.ftpmusic.app.playback.BtAutoplayTip.markShown(storage)
    }

    val btAutoplayTipPending =
        com.lucasdss.ftpmusic.app.playback.BtAutoplayTip.pending

    fun setBtResumeMode(mode: com.lucasdss.ftpmusic.app.playback.BtResumeMode) {
        if (!com.lucasdss.ftpmusic.app.playback.BtResumeStorage.setMode(storage, mode)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(btResumeMode = mode)
    }

    fun setBtIgnoreRemoteStop(enabled: Boolean) {
        if (!com.lucasdss.ftpmusic.app.playback.BtResumeStorage.setIgnoreRemoteStop(storage, enabled)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(btIgnoreRemoteStop = enabled)
    }

    fun setBtDeviceSelected(mac: String, selected: Boolean) {
        val normalized = com.lucasdss.ftpmusic.app.playback.BtResumePolicy.normalizeMac(mac)
            ?: return
        val next = _state.value.btSelectedMacs.toMutableSet()
        if (selected) next.add(normalized) else next.remove(normalized)
        if (!com.lucasdss.ftpmusic.app.playback.BtResumeStorage.setAllowlist(storage, next)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(btSelectedMacs = next)
    }

    fun setContinuousPlayEnabled(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_CONTINUOUS_PLAY_ENABLED, enabled.toString())) return
        playbackManager.setContinuousPlayEnabled(enabled)
        _state.value = _state.value.copy(continuousPlayEnabled = enabled)
    }

    /** OpenSubsonic ReplayGain loudness leveling (local Exo). Default off. */
    fun setLoudnessLevelingEnabled(enabled: Boolean) {
        val mode =
            if (enabled) {
                if (_state.value.loudnessMode == com.lucasdss.ftpmusic.app.playback.LoudnessMode.OFF) {
                    com.lucasdss.ftpmusic.app.playback.LoudnessMode.AUTOMATIC
                } else {
                    _state.value.loudnessMode
                }
            } else {
                com.lucasdss.ftpmusic.app.playback.LoudnessMode.OFF
            }
        setLoudnessMode(mode)
    }

    fun setLoudnessMode(mode: com.lucasdss.ftpmusic.app.playback.LoudnessMode) {
        if (!persist(SecureStorage.KEY_LOUDNESS_LEVELING, mode.storageKey)) return
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessMode = mode
        reapplyLoudness()
        _state.value = _state.value.copy(
            loudnessMode = mode,
            loudnessLevelingEnabled = mode != com.lucasdss.ftpmusic.app.playback.LoudnessMode.OFF,
        )
    }

    fun setLoudnessCachedOnly(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_LOUDNESS_CACHED_ONLY, enabled.toString())) return
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessCachedOnly = enabled
        reapplyLoudness()
        _state.value = _state.value.copy(loudnessCachedOnly = enabled)
    }

    fun setLoudnessOfflineLufs(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_LOUDNESS_OFFLINE_LUFS, enabled.toString())) return
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessOfflineLufsEnabled = enabled
        reapplyLoudness()
        _state.value = _state.value.copy(loudnessOfflineLufs = enabled)
        if (enabled) {
            // Re-scan escape: clear 0 dB failure sentinels so corrupt-then-fixed
            // files re-enter the WorkManager workset.
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    trackDao.clearFailedLocalReplayGainSentinels()
                }
                com.lucasdss.ftpmusic.app.playback.loudness.OfflineLufsScheduler.enqueue(context)
            }
        } else {
            com.lucasdss.ftpmusic.app.playback.loudness.OfflineLufsScheduler.cancel(context)
        }
    }

    fun setLoudnessReference(reference: com.lucasdss.ftpmusic.app.playback.LoudnessReference) {
        if (!persist(SecureStorage.KEY_LOUDNESS_TARGET, reference.storageKey)) return
        com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessTargetLufs = reference.lufs
        reapplyLoudness()
        _state.value = _state.value.copy(loudnessReference = reference)
    }

    fun setCastRgTranscode(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_CAST_RG_TRANSCODE, enabled.toString())) return
        _state.value = _state.value.copy(castRgTranscode = enabled)
    }

    private fun reapplyLoudness() {
        com.lucasdss.ftpmusic.app.playback.ReplayGainUtil.applyPlaybackVolume(
            exo = com.lucasdss.ftpmusic.app.playback.PlayerHolder.exoPlayer,
            userVolume = com.lucasdss.ftpmusic.app.playback.PlayerHolder.userVolume,
            item = com.lucasdss.ftpmusic.app.playback.PlayerHolder.player?.currentMediaItem,
            levelingOn = com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessLevelingEnabled,
            casting = com.lucasdss.ftpmusic.app.playback.PlayerHolder.isCasting,
            allowLocalFill = com.lucasdss.ftpmusic.app.playback.PlayerHolder.loudnessOfflineLufsEnabled,
        )
    }

    /** Skip the song that is playing when it is disliked. Default on. */
    fun setDislikeSkipCurrent(enabled: Boolean) {
        if (!persist(SecureStorage.KEY_DISLIKE_SKIP_CURRENT, enabled.toString())) return
        _state.value = _state.value.copy(dislikeSkipCurrent = enabled)
    }

    /** User-selected overwrite behavior when starting a context with a non-empty priority queue. */
    fun setOverwriteBehavior(behavior: com.lucasdss.ftpmusic.app.playback.OverwriteBehavior) {
        if (!persist(SecureStorage.KEY_QUEUE_OVERWRITE_BEHAVIOR, behavior.key)) return
        _state.value = _state.value.copy(overwriteBehavior = behavior)
    }

    /** ADR-0135: where Add to Queue inserts (Play Next unaffected). */
    fun setAddToQueuePlacement(placement: com.lucasdss.ftpmusic.app.playback.AddToQueuePlacement) {
        if (!persist(SecureStorage.KEY_ADD_TO_QUEUE_PLACEMENT, placement.key)) return
        _state.value = _state.value.copy(addToQueuePlacement = placement)
    }

    /** ADR-0145: Artist Play All queue order. */
    fun setArtistPlayOrder(order: com.lucasdss.ftpmusic.app.playback.ArtistPlayOrder) {
        if (!persist(SecureStorage.KEY_ARTIST_PLAY_ORDER, order.key)) return
        _state.value = _state.value.copy(artistPlayOrder = order)
    }

    /** ADR-0152: album track order applies on the next album open (no live jump). */
    fun setAlbumTrackSort(sort: com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort) {
        if (!persist(SecureStorage.KEY_ALBUM_TRACK_SORT, sort.key)) return
        _state.value = _state.value.copy(albumTrackSort = sort)
    }

    fun setCoverArtQuota(mb: Int) {
        if (!persist(SecureStorage.KEY_COVER_ART_QUOTA_MB, mb.toString())) return
        coverArtFallback.maxCacheBytes = mb.toLong() * 1024 * 1024
        _state.value = _state.value.copy(coverArtQuotaMb = mb)
        coverArtFallback.evictIfNeeded()
    }

    fun setCoverStylePack(packId: String) {
        if (packId.isBlank()) return
        if (!coverStylePackPreference.set(packId)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(coverStylePackId = coverStylePackPreference.current())
    }

    fun setThemedCoverArt(enabled: Boolean) {
        if (!themedCoverArtPreference.set(enabled)) {
            _persistToast.value = context.getString(R.string.settings_persist_failed)
            return
        }
        _state.value = _state.value.copy(themedCoverArt = themedCoverArtPreference.current())
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearCoverArtCache() {
        coverArtFallback.clearCache()
        themedCoverArtCache.clearCache()
        // Also wipe Coil memory + disk so sticky placeholders cannot linger
        // after covers/ is cleared (ADR-0090).
        try {
            val loader = coil.Coil.imageLoader(context)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        } catch (_: Exception) {
            // Coil may be unset in unit tests — covers/ wipe still succeeded.
        }
        // Best-effort delete of the Coil dir in case ImageLoader was never installed.
        try {
            context.cacheDir.resolve("coil_cover_cache").deleteRecursively()
        } catch (_: Exception) {
        }
        refresh()
    }

    fun clearAutoCache() {
        viewModelScope.launch {
            cacheService.clearAutoCache()
            refresh()
        }
    }

    fun clearDownloads() {
        viewModelScope.launch {
            cacheService.clearDownloads()
            refresh()
        }
    }

    fun setServerUrl(url: String) {
        _state.value = _state.value.copy(serverUrl = url)
    }

    fun setUsername(username: String) {
        _state.value = _state.value.copy(username = username)
    }

    fun setPassword(password: String) {
        _state.value = _state.value.copy(password = password)
    }

    fun saveServerSettings(): Boolean {
        val s = _state.value
        val input = com.lucasdss.ftpmusic.app.ui.server.validateServerConnectionInput(
            s.serverUrl,
            s.username,
            s.password,
        ).getOrElse {
            _state.value = _state.value.copy(testResult = it.message)
            return false
        }
        // Persist atomically + publish so the UI recomposes with the new config.
        serverConfigStore.set(input.url, input.username, input.password)
        viewModelScope.launch(Dispatchers.IO) {
            // Old party memberToken must not outlive a server/account bind change.
            runCatching { partySessionController.endPartyForCredentialChange() }
            runCatching { partyHealthProbe.probe() }
        }
        _state.value = _state.value.copy(
            serverUrl = input.url,
            username = input.username,
            testResult = "Settings saved",
        )
        return true
    }

    fun testConnection() {
        viewModelScope.launch {
            _state.value = _state.value.copy(isTesting = true, testResult = null)
            val input = com.lucasdss.ftpmusic.app.ui.server.validateServerConnectionInput(
                _state.value.serverUrl,
                _state.value.username,
                _state.value.password,
            ).getOrElse {
                _state.value = _state.value.copy(testResult = it.message, isTesting = false)
                return@launch
            }
            try {
                // Probe with throwaway client + current custom headers (draft or stored).
                serverProbe.ping(
                    input.url,
                    input.username,
                    input.password,
                    _state.value.customHeaders,
                )
                _state.value = _state.value.copy(testResult = "✓ Connection successful", isTesting = false)
            } catch (e: Exception) {
                val detail = com.lucasdss.ftpmusic.app.ui.server.mapConnectException(e).take(80)
                _state.value = _state.value.copy(
                    testResult = "✗ $detail",
                    isTesting = false,
                )
            }
        }
    }

    private val _shareDiagnosticsEvents = Channel<String>(Channel.BUFFERED)

    /** One-shot share payloads — UI starts ACTION_SEND chooser. */
    val shareDiagnosticsEvents = _shareDiagnosticsEvents.receiveAsFlow()

    private val _appUpdateEvents = Channel<AppUpdateEvent>(Channel.BUFFERED)
    val appUpdateEvents = _appUpdateEvents.receiveAsFlow()

    private var flexibleInstallJob: Job? = null

    /** Manual Play Store update check (no auto-check on Settings open). */
    fun checkForUpdates() {
        if (_state.value.updateCheck is UpdateCheckUi.Checking) return
        viewModelScope.launch {
            _state.value = _state.value.copy(updateCheck = UpdateCheckUi.Checking)
            when (val result = appUpdateChecker.check()) {
                is UpdateCheckResult.UpToDate -> {
                    stopFlexibleInstallObserve()
                    appUpdateAvailabilityHolder.publish(result)
                    _state.value = _state.value.copy(updateCheck = UpdateCheckUi.UpToDate)
                }

                is UpdateCheckResult.UpdateAvailable -> {
                    stopFlexibleInstallObserve()
                    appUpdateAvailabilityHolder.publish(result)
                    _state.value = _state.value.copy(
                        updateCheck = UpdateCheckUi.Available(
                            availableVersionCode = result.availableVersionCode,
                            flexibleAllowed = result.flexibleAllowed,
                        ),
                    )
                }

                is UpdateCheckResult.InProgress -> {
                    appUpdateAvailabilityHolder.publish(result)
                    _state.value = _state.value.copy(
                        updateCheck = UpdateCheckUi.InProgress(result.availableVersionCode),
                    )
                    observeFlexibleInstall()
                }

                is UpdateCheckResult.Unavailable -> {
                    stopFlexibleInstallObserve()
                    // Soft Play blip — do not clear tray via publish(Unavailable).
                    _state.value = _state.value.copy(updateCheck = UpdateCheckUi.Error(result.message))
                }
            }
        }
    }

    /**
     * Start flexible Play update when allowed; otherwise open the Play listing.
     * Screen collects [appUpdateEvents] to run Activity-bound work.
     */
    fun startUpdate() {
        val current = _state.value.updateCheck
        if (current !is UpdateCheckUi.Available) return
        viewModelScope.launch {
            if (current.flexibleAllowed) {
                _appUpdateEvents.send(AppUpdateEvent.StartFlexibleUpdate)
            } else {
                _appUpdateEvents.send(
                    AppUpdateEvent.OpenPlayStore(appUpdateChecker.applicationId()),
                )
            }
        }
    }

    /** Called from SettingsScreen after [AppUpdateEvent.StartFlexibleUpdate]. */
    fun launchFlexibleUpdate(activity: Activity, launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean {
        val started = appUpdateChecker.startFlexibleUpdate(activity, launcher)
        if (!started) {
            viewModelScope.launch {
                _appUpdateEvents.send(
                    AppUpdateEvent.OpenPlayStore(appUpdateChecker.applicationId()),
                )
            }
        } else {
            val versionHint = (_state.value.updateCheck as? UpdateCheckUi.Available)
                ?.availableVersionCode
                ?: 0
            _state.value = _state.value.copy(updateCheck = UpdateCheckUi.InProgress(versionHint))
            observeFlexibleInstall()
        }
        return started
    }

    /** Apply downloaded flexible update (Play restarts the process). */
    fun completeFlexibleUpdate() {
        if (_state.value.updateCheck !is UpdateCheckUi.ReadyToInstall) return
        val ok = appUpdateChecker.completeUpdate()
        if (!ok) {
            _state.value = _state.value.copy(
                updateCheck = UpdateCheckUi.Error("Unable to finish installing the update"),
            )
            stopFlexibleInstallObserve()
        }
    }

    /** Open Play listing (Error / Unavailable soft path). */
    fun openPlayStoreListing() {
        viewModelScope.launch {
            _appUpdateEvents.send(
                AppUpdateEvent.OpenPlayStore(appUpdateChecker.applicationId()),
            )
        }
    }

    private fun observeFlexibleInstall() {
        if (flexibleInstallJob?.isActive == true) return
        flexibleInstallJob = viewModelScope.launch {
            appUpdateChecker.observeFlexibleInstall().collect { event ->
                when (event) {
                    FlexibleInstallEvent.Downloading -> {
                        val code = (_state.value.updateCheck as? UpdateCheckUi.InProgress)
                            ?.availableVersionCode
                            ?: (_state.value.updateCheck as? UpdateCheckUi.Available)
                                ?.availableVersionCode
                            ?: 0
                        _state.value = _state.value.copy(updateCheck = UpdateCheckUi.InProgress(code))
                    }

                    FlexibleInstallEvent.Downloaded -> {
                        _state.value = _state.value.copy(updateCheck = UpdateCheckUi.ReadyToInstall)
                    }

                    is FlexibleInstallEvent.Failed -> {
                        _state.value = _state.value.copy(updateCheck = UpdateCheckUi.Error(event.message))
                        stopFlexibleInstallObserve()
                    }
                }
            }
        }
    }

    private fun stopFlexibleInstallObserve() {
        flexibleInstallJob?.cancel()
        flexibleInstallJob = null
    }

    /** Build diagnostics export text (no network upload). Must run off main. */
    suspend fun diagnosticsSnapshot(): String {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-ui",
            "share diagnostics lines=${com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.lineCount()}",
        )
        val prefs = context.getSharedPreferences(MetadataSyncWorker.PREFS_NAME, Context.MODE_PRIVATE)
        val s = _state.value
        val homeIds = HomeRecentCache.readIds(prefs)
        // Live DAO counts — never trust possibly-stale SettingsUiState for libraryCounts.
        // CancellationException must not be swallowed — Room's suspend bridge
        // throws it when viewModelScope is cancelled mid-snapshot.
        val liveAlbums = try {
            metadataDao.albumCount()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            -1
        }
        val liveArtists = try {
            metadataDao.artistCount()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            -1
        }
        val liveTracks = try {
            metadataDao.cachedTrackCount()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            -1
        }
        val liveCorpus = try {
            trackDao.trackCountAll()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            -1
        }
        val liveSongSum = try {
            metadataDao.sumAlbumSongCounts()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            -1
        }
        val albumTracksAlbumsZero = try {
            metadataDao.countUncachedAlbums()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            -1
        }
        return com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            context = context,
            offline = s.offlineMode || offlineModeManager.isQueueEnabled(),
            reachable = com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder.isReachable.value,
            lastFullSyncMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_FULL_SYNC_MS, 0),
            lastDeltaSyncMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_DELTA_SYNC_MS, 0),
            albums = liveAlbums,
            artists = liveArtists,
            tracks = liveTracks,
            syncIntervalHours = s.syncIntervalHours,
            homeRecentFetchedMs = prefs.getLong(MetadataSyncWorker.PREF_HOME_RECENT_FETCHED_MS, 0),
            homeRecentTtlMin = s.homeRecentTtlMinutes,
            homeRecentIdsCount = homeIds.size,
            lastWmAttemptMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_WM_ATTEMPT_MS, 0),
            lastWmSkipReason = prefs.getString(MetadataSyncWorker.PREF_LAST_WM_SKIP_REASON, "") ?: "",
            mode = prefs.getString(MetadataSyncWorker.PREF_LAST_SYNC_MODE, "") ?: "",
            skipReason = prefs.getString(MetadataSyncWorker.PREF_LAST_SYNC_SKIP_REASON, "") ?: "",
            corpus = liveCorpus,
            songSum = liveSongSum,
            albumTracksAlbumsZero = albumTracksAlbumsZero,
            homeRecentResult = HomeRecentCache.readResult(prefs),
            wmSummary = workManagerSummary(),
            lastSyncAttemptMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_SYNC_ATTEMPT_MS, -1L),
            lastSyncOutcome = prefs.getString(MetadataSyncWorker.PREF_LAST_SYNC_OUTCOME, "") ?: "",
            softStopStreak = prefs.getInt(MetadataSyncWorker.PREF_SOFT_STOP_STREAK, -1),
            lastDrainCompleteMs = prefs.getLong(MetadataSyncWorker.PREF_LAST_DRAIN_COMPLETE_MS, -1L),
            sessionSidecarAvailable = s.sessionSidecarAvailable,
            sessionVersion = s.sessionVersion,
            sessionBuild = s.sessionBuild,
            sessionProtocolVersion = s.sessionProtocolVersion,
            sessionPush = s.sessionPush,
            sessionNdReachable = s.sessionNdReachable,
            sessionCapabilities = s.sessionCapabilities,
        )
    }

    /** F6: live WorkManager state so a factory/scheduling failure is visible without logcat. */
    private fun workManagerSummary(): String = try {
        val infos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(SyncScheduleWorker.UNIQUE_WORK_NAME)
            .get(2, TimeUnit.SECONDS)
        if (infos.isNullOrEmpty()) {
            "state=none"
        } else {
            infos.joinToString(" ") { info ->
                "state=${info.state} attempts=${info.runAttemptCount} " +
                    "next=${info.nextScheduleTimeMillis}"
            }
        }
    } catch (e: Exception) {
        "state=unavailable"
    }

    /**
     * Snapshot on IO → emit for Share chooser (keeps UI thread free).
     * I/O, not Default: the snapshot blocks up to 2s querying WorkManager and
     * reads Room on the same call path.
     */
    fun shareDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            val text = diagnosticsSnapshot()
            _shareDiagnosticsEvents.send(text)
        }
    }

    fun clearDiagnostics() {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d("ftpmusic-ui", "cleared diagnostics")
    }

    fun appVersionLabel(): String =
        "${com.lucasdss.ftpmusic.app.BuildConfig.VERSION_NAME} (${com.lucasdss.ftpmusic.app.BuildConfig.VERSION_CODE})"

    companion object {
        const val DEFAULT_COVER_STYLE_PACK = "anime"
    }
}
