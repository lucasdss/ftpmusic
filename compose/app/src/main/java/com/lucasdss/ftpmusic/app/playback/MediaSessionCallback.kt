package com.lucasdss.ftpmusic.app.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Rating
import androidx.media3.common.ThumbRating
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.RadioFavoriteDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.ReplayGainParse
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.di.SubsonicCredentials
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.withContext

/**
 * Implements the Android SDK-recommended pattern for MediaLibrarySession:
 * overrides onAddMediaItems to expand single-track external play requests
 * (from Bluetooth, Android Auto, notification, Wear OS) to the full
 * parent album context.
 *
 * Also implements [onPlaybackResumption] (ADR-0087) so MediaButtonReceiver /
 * System UI can rebuild the last queue after process death.
 *
 * Android Auto browse tree: [onGetLibraryRoot] / [onGetChildren] / [onGetItem]
 * via [AutoBrowseCatalog] (ADR-0091 / ADR-0131). Local-first Room + radio source.
 *
 * In-Auto search: [onSearch] / [onGetSearchResult] (ADR-0131). Voice
 * [searchAndNavidromeExpand] stays album-expand — do not converge.
 *
 * Like/dislike custom commands (ADR-0118): [onConnect] / [onCustomCommand] /
 * [onSetRating] via [CurrentTrackReactionController]. Radio gated (ADR-0131).
 *
 * Play Next / Add to Queue (ADR-0137): per-item commands via
 * [MediaSessionQueueCommands] → [PlaybackManager].
 *
 * Dual-band Queue browse (ADR-0138): `auto_queue*` nodes; queue-track seek via
 * [onSetMediaItems] returning Dual merged timeline.
 *
 * The requested track is placed first in the returned list so playback
 * starts at the correct position. The remaining album tracks follow in
 * their original order.
 *
 * DB queries run asynchronously via coroutines — the callback's
 * ListenableFuture resolves once expansion completes, keeping the
 * binder thread unblocked.
 */
class MediaSessionCallback(
    private val trackDao: TrackDao,
    private val metadataDao: CachedMetadataDao,
    private val authHelper: SubsonicAuthHelper,
    private val api: SubsonicApi,
    private val localSearch: com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository? = null,
    private val persistenceManager: QueuePersistenceManager? = null,
    private val playlistDao: PlaylistDao? = null,
    private val reactionController: CurrentTrackReactionController? = null,
    private val genreDao: com.lucasdss.ftpmusic.app.data.db.GenreDao? = null,
    private val customMixDao: com.lucasdss.ftpmusic.app.data.db.CustomMixDao? = null,
    private val genreMixDao: com.lucasdss.ftpmusic.app.data.db.GenreMixDao? = null,
    private val dailyMixRepository: com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository? = null,
    private val radioSource: AutoRadioStationsSource? = null,
    private val radioFavoriteDao: RadioFavoriteDao? = null,
    private val offlineModeManager: com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager? = null,
    private val playbackManager: PlaybackManager? = null,
    private val appContext: Context? = null,
    private val secureStorage: SecureStorage? = null,
    /** ADR-0154: when true, remap remote Stop → Pause (Symfonium-class). */
    private val ignoreRemoteStop: () -> Boolean = { false },
    private val partyHostCommander: com.lucasdss.ftpmusic.app.party.PartyHostCommander? = null,
    private val partySessionController: com.lucasdss.ftpmusic.app.party.PartySessionController? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : MediaLibraryService.MediaLibrarySession.Callback {

    /** Cached in-Auto search hits keyed by query (ADR-0131 / ADR-0132 LRU+TTL). */
    private val searchCache =
        object : LinkedHashMap<String, SearchCacheEntry>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SearchCacheEntry>?): Boolean =
                size > SEARCH_CACHE_MAX
        }
    private val searchCacheLock = Any()

    private data class SearchCacheEntry(
        val tracks: List<com.lucasdss.ftpmusic.app.data.db.TrackEntity>,
        val albums: List<com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity>,
        val artists: List<com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity>,
        val playlists: List<com.lucasdss.ftpmusic.app.data.db.PlaylistEntity>,
        val genres: List<com.lucasdss.ftpmusic.app.data.db.GenreEntity>,
        val totalCount: Int,
        val cachedAtMs: Long = System.currentTimeMillis(),
    ) {
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs - cachedAtMs < SEARCH_CACHE_TTL_MS
    }

    companion object {
        private const val SEARCH_CACHE_MAX = 50
        private const val SEARCH_CACHE_TTL_MS = 60_000L
    }

    private val browseCatalog: AutoBrowseCatalog? by lazy {
        val playlists = playlistDao ?: return@lazy null
        AutoBrowseCatalog(
            trackDao = trackDao,
            metadataDao = metadataDao,
            playlistDao = playlists,
            artworkUriFor = { artworkUriForTrack(it) },
            streamUriFor = { trackId ->
                val username = SubsonicCredentials.username
                val password = SubsonicCredentials.password
                val baseUrl = DynamicBaseUrl.url.trimEnd('/')
                if (username.isEmpty() || password.isEmpty() || !DynamicBaseUrl.isConfigured()) {
                    null
                } else {
                    Uri.parse(authHelper.buildStreamUrl(baseUrl, trackId, username, password))
                }
            },
            genreDao = genreDao,
            customMixDao = customMixDao,
            genreMixDao = genreMixDao,
            dailyMixRepository = dailyMixRepository,
            radioSource = radioSource,
            radioFavoriteDao = radioFavoriteDao,
            isLocalOnly = { isLocalOnly() },
        )
    }

    /** Capture Dual Up-Next on main and prime catalog cache (ADR-0138). */
    private suspend fun primeQueueSnapshotIfNeeded(parentOrItemId: String) {
        val catalog = browseCatalog ?: return
        val needsQueue = parentOrItemId == AutoBrowseIds.ROOT ||
            AutoBrowseIds.isQueueBand(parentOrItemId) ||
            AutoBrowseIds.isQueueTrack(parentOrItemId)
        if (!needsQueue) return
        val pm = playbackManager ?: return
        val snap = withContext(mainDispatcher) { pm.autoQueueBrowseSnapshot() }
        catalog.primeQueueSnapshot(snap)
    }

    /**
     * ADR-0154: remap remote Stop → Pause so cars that send STOP on disconnect
     * keep the seated queue for Bluetooth auto play on reconnect.
     */
    @Suppress("DEPRECATION")
    @Deprecated("Deprecated in Media3; still required to intercept COMMAND_STOP")
    override fun onPlayerCommandRequest(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        playerCommand: Int,
    ): Int {
        val party = partyHostCommander
        if (party != null && party.isPartyActive() && playerCommand == Player.COMMAND_STOP) {
            pausePartyForRemoteStop(session, party)
            return SessionResult.RESULT_INFO_SKIPPED
        }
        if (playerCommand == Player.COMMAND_STOP && A2dpSpeakerHold.held && !PlayerHolder.isCasting) {
            pauseForCarUnplug(session, "command_stop")
            return SessionResult.RESULT_INFO_SKIPPED
        }
        if ((party == null || !party.isPartyActive()) &&
            playerCommand == Player.COMMAND_PLAY_PAUSE &&
            A2dpSpeakerHold.held &&
            !PlayerHolder.isCasting &&
            !sessionPlayerIsPlaying(session)
        ) {
            pauseForCarUnplug(session, "command_play")
            return SessionResult.RESULT_INFO_SKIPPED
        }
        if (IgnoreRemoteStop.shouldRemapPlayerStop(ignoreRemoteStop(), playerCommand)) {
            session.player.pause()
            android.util.Log.i("ftpmusic-bt", "ignore remote STOP → pause (player command)")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-bt",
                "result=ignore_remote_stop via=command",
            )
            BtResumeEvents.record("ignore_remote_stop", "via=command")
            return SessionResult.RESULT_INFO_SKIPPED
        }
        // C6: System UI / Cast / MediaSession transport must CAS while party live.
        // In-item scrub is not handled here. This callback does not receive the
        // target ms, and RESULT_INFO_SKIPPED would drop it. The session player
        // is a PartySessionTransportPlayer: it calls commander.seek and does
        // not seek the Exo/Cast delegate. Returning SUCCESS lets Media3 deliver
        // the position to that player.
        val commander = partyHostCommander
        if (commander != null && commander.isPartyActive()) {
            val op = when (playerCommand) {
                Player.COMMAND_PLAY_PAUSE -> {
                    val pause = shouldPausePartyPlayPause(
                        casting = PlayerHolder.isCasting,
                        sessionPlaying = commander.sessionIsPlaying(),
                        playerIsPlaying = session.player.isPlaying,
                    )
                    if (pause || A2dpSpeakerHold.held) {
                        if (!pause && A2dpSpeakerHold.held) {
                            pauseForCarUnplug(session, "command_play")
                        }
                        commander.pause(session.player.currentPosition.coerceAtLeast(0L))
                    } else {
                        A2dpSpeakerHold.clear()
                        commander.play()
                    }
                    "play_pause"
                }
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                -> {
                    commander.skip()
                    "skip"
                }
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                -> {
                    commander.previous()
                    "previous"
                }
                else -> null
            }
            if (op != null) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-party",
                    "control op=$op via=session",
                )
                return SessionResult.RESULT_INFO_SKIPPED
            }
        }
        if (playerCommand == Player.COMMAND_PLAY_PAUSE &&
            !sessionPlayerIsPlaying(session) &&
            !A2dpSpeakerHold.held
        ) {
            A2dpSpeakerHold.clear()
        }
        return SessionResult.RESULT_SUCCESS
    }

    /** Car unplug must not start the phone speaker or idle the queue via STOP. */
    private fun pauseForCarUnplug(session: MediaSession, via: String) {
        try {
            session.player.pause()
        } catch (_: Exception) {
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-bt",
            "result=speaker_resume_blocked via=$via",
        )
        BtResumeEvents.record("speaker_resume_blocked", "via=$via")
    }

    private fun sessionPlayerIsPlaying(session: MediaSession): Boolean = try {
        session.player.isPlaying
    } catch (_: Exception) {
        false
    }

    override fun onMediaButtonEvent(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        intent: Intent,
    ): Boolean {
        val event = mediaButtonKeyEvent(intent)
        if (event != null &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_MEDIA_STOP
        ) {
            val party = partyHostCommander
            if (party != null && party.isPartyActive()) {
                pausePartyForRemoteStop(session, party)
                return true
            }
        }
        if (event != null &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_MEDIA_STOP &&
            A2dpSpeakerHold.held &&
            !PlayerHolder.isCasting
        ) {
            pauseForCarUnplug(session, "media_stop")
            return true
        }
        if (event != null &&
            event.action == KeyEvent.ACTION_DOWN &&
            IgnoreRemoteStop.shouldRemapMediaStop(ignoreRemoteStop(), event.keyCode)
        ) {
            session.player.pause()
            android.util.Log.i("ftpmusic-bt", "ignore remote STOP → pause (media button)")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-bt",
                "result=ignore_remote_stop via=media_button",
            )
            BtResumeEvents.record("ignore_remote_stop", "via=media_button")
            return true
        }
        // ADR-0060: attribute headset/System UI Previous/Next SEEKs in Share dumps.
        // Party: all transport media keys go through CAS (incl. play/pause).
        if (event != null && event.action == KeyEvent.ACTION_DOWN) {
            val commander = partyHostCommander
            if (commander != null && commander.isPartyActive()) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        noteMediaButtonTransport("MEDIA_NEXT", session)
                        commander.skip()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        noteMediaButtonTransport("MEDIA_PREV", session)
                        commander.previous()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        if (A2dpSpeakerHold.held) {
                            pauseForCarUnplug(session, "media_play")
                            commander.pause(session.player.currentPosition.coerceAtLeast(0L))
                        } else {
                            A2dpSpeakerHold.clear()
                            commander.play()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        commander.pause(session.player.currentPosition.coerceAtLeast(0L))
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        val pause = shouldPausePartyPlayPause(
                            casting = PlayerHolder.isCasting,
                            sessionPlaying = commander.sessionIsPlaying(),
                            playerIsPlaying = session.player.isPlaying,
                        )
                        if (pause || A2dpSpeakerHold.held) {
                            if (!pause && A2dpSpeakerHold.held) {
                                pauseForCarUnplug(session, "media_play")
                            }
                            commander.pause(session.player.currentPosition.coerceAtLeast(0L))
                        } else {
                            A2dpSpeakerHold.clear()
                            commander.play()
                        }
                        return true
                    }
                }
            }
            val action = when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "MEDIA_PREV"
                KeyEvent.KEYCODE_MEDIA_NEXT -> "MEDIA_NEXT"
                else -> null
            }
            if (action != null) {
                noteMediaButtonTransport(action, session)
            }
            val willPlay = when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY -> true
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> !sessionPlayerIsPlaying(session)
                else -> false
            }
            if (willPlay && A2dpSpeakerHold.held && !PlayerHolder.isCasting) {
                pauseForCarUnplug(session, "media_play")
                return true
            }
            if (willPlay) A2dpSpeakerHold.clear()
        }
        return super.onMediaButtonEvent(session, controllerInfo, intent)
    }

    /**
     * Car disconnect often sends STOP. While a party is live that must pause
     * the seated player and the session, not [Player.stop], which leaves Exo
     * idle so the next play() is silent. Runs even when Ignore remote stop is off.
     */
    private fun pausePartyForRemoteStop(
        session: MediaSession,
        commander: com.lucasdss.ftpmusic.app.party.PartyHostCommander,
    ) {
        val pos = session.player.currentPosition.coerceAtLeast(0L)
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-party",
            "control op=pause via=remote_stop pos=$pos",
        )
        commander.pause(pos)
        session.player.pause()
    }

    private fun noteMediaButtonTransport(action: String, session: MediaSession) {
        val fromIdx = session.player.currentMediaItemIndex
        PlayerHolder.lastTransportAction = action
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "transport action=$action fromIdx=$fromIdx via=media_button",
        )
    }

    @Suppress("DEPRECATION")
    private fun mediaButtonKeyEvent(intent: Intent): KeyEvent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val catalog = browseCatalog
            ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))
        // ADR-0146: list content-style so Auto HUs render browse tree (not phone Activity fallback).
        return Futures.immediateFuture(
            LibraryResult.ofItem(catalog.rootItem(), autoLibraryRootParams(params)),
        )
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val catalog = browseCatalog
            ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))
        return scope.future {
            try {
                if (parentId == AutoBrowseIds.PARTY) {
                    val partyKids = AutoPartyBrowse.children(partyHostState())
                    return@future LibraryResult.ofItemList(
                        ImmutableList.copyOf(partyKids),
                        autoLibraryRootParams(params),
                    )
                }
                primeQueueSnapshotIfNeeded(parentId)
                val kids = catalog.children(parentId, page, pageSize).toMutableList()
                if (parentId == AutoBrowseIds.ROOT && page == 0) {
                    // Party folder first — drive-time start + join code (not catalog).
                    kids.add(0, AutoPartyBrowse.partyFolder(partyHostState()))
                }
                // ADR-0146: same list content-style at each browse level.
                LibraryResult.ofItemList(ImmutableList.copyOf(kids), autoLibraryRootParams(params))
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] onGetChildren failed: ${e.message}")
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val catalog = browseCatalog
            ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))
        return scope.future {
            try {
                if (AutoBrowseIds.isPartyNode(mediaId)) {
                    val partyItem = AutoPartyBrowse.item(mediaId, partyHostState())
                    return@future if (partyItem != null) {
                        LibraryResult.ofItem(partyItem, null)
                    } else {
                        LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                    }
                }
                primeQueueSnapshotIfNeeded(mediaId)
                val item = catalog.item(mediaId)
                if (item != null) {
                    LibraryResult.ofItem(item, null)
                } else {
                    LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] onGetItem failed: ${e.message}")
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }
    }

    private fun partyHostState(): com.lucasdss.ftpmusic.app.party.PartyHostState =
        partySessionController?.state?.value
            ?: com.lucasdss.ftpmusic.app.party.PartyHostState()

    /** Auto browse tap on Listen along / Shared speaker — create session, keep queue. */
    private suspend fun startPartyFromAuto(mediaId: String) {
        val mode = AutoPartyBrowse.modeForStartMediaId(mediaId) ?: return
        val controller = partySessionController ?: return
        val current = controller.state.value
        if (current.active || current.starting) return
        val result = controller.startParty(listeningMode = mode)
        if (!result.error.isNullOrBlank()) {
            val ctx = appContext
            if (ctx != null) {
                withContext(mainDispatcher) {
                    android.widget.Toast.makeText(
                        ctx,
                        result.error,
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
            android.util.Log.w("ftpmusic", "[MediaSessionCallback] Auto party start failed: ${result.error}")
        }
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> {
        if (mediaItems.isEmpty()) return Futures.immediateFuture(mediaItems)
        if (mediaItems.size != 1) return Futures.immediateFuture(mediaItems)
        val first = mediaItems.first()
        val mediaId = first.mediaId ?: return Futures.immediateFuture(mediaItems)
        // Party start actions are lifecycle commands — never expand into a timeline.
        if (AutoBrowseIds.isPartyStartAction(mediaId) || AutoBrowseIds.isPartyNode(mediaId)) {
            return Futures.immediateFuture(emptyList())
        }
        // Radio items already carry stream URI — do not album-expand.
        if (AutoBrowseIds.isRadioMediaId(mediaId) ||
            first.mediaMetadata.extras?.getString("type") == "radio"
        ) {
            return Futures.immediateFuture(mediaItems)
        }
        // Queue-track seek is handled in [onSetMediaItems] (ADR-0138).
        if (AutoBrowseIds.isQueueTrack(mediaId)) {
            return Futures.immediateFuture(mediaItems)
        }
        return scope.future {
            try {
                if (AutoBrowseIds.isBrowseNode(mediaId)) {
                    val expanded = browseCatalog?.expandForPlayback(mediaId).orEmpty()
                    // Empty expand (dangling playlist entries, empty mix): do not
                    // fall through to album expand with a folder MediaItem (no URI).
                    return@future if (expanded.isNotEmpty()) expanded else emptyList()
                }
                val expanded = expandToAlbum(mediaId)
                if (expanded != null && expanded.size > 1) expanded else mediaItems
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] expand failed for $mediaId", e)
                mediaItems
            }
        }
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val mediaId = mediaItems.singleOrNull()?.mediaId
        if (mediaId != null && AutoBrowseIds.isPartyStartAction(mediaId)) {
            return scope.future {
                startPartyFromAuto(mediaId)
                // Fail the future so Media3 does not wipe the playing timeline.
                error("Party start handled via PartySessionController")
            }
        }
        if (mediaId != null && AutoBrowseIds.isQueueTrack(mediaId)) {
            return scope.future {
                val entryId = AutoBrowseIds.parseQueueTrack(mediaId)
                    ?: throw IllegalArgumentException("Invalid queue track id: $mediaId")
                val pm = playbackManager
                    ?: error("PlaybackManager unavailable for queue seek")
                withContext(mainDispatcher) {
                    val index = pm.indexOfQueueEntry(entryId)
                    if (index < 0) {
                        // Stale tap — fail the future so Media3 does not
                        // setMediaItems([]) and wipe the playing timeline.
                        error("Queue entry $entryId no longer in Dual")
                    }
                    // Cast: Dual JumpTo only. Returning items would make Media3
                    // call CastPlayer.setMediaItems and bypass itemId sync.
                    if (PlayerHolder.isCasting) {
                        pm.playQueueItem(index)
                        error("Cast queue seek handled via JumpTo")
                    }
                    val merged = pm.mergedMediaItems()
                    // Local: return Dual timeline at target index — Media3
                    // setMediaItems with matching ids keeps Dual adopt as no-op.
                    MediaSession.MediaItemsWithStartPosition(merged, index, C.TIME_UNSET)
                }
            }
        }
        return Futures.transformAsync(
            onAddMediaItems(mediaSession, controller, mediaItems),
            { items ->
                val idx = when {
                    items.isEmpty() -> 0
                    startIndex == C.INDEX_UNSET -> 0
                    else -> startIndex.coerceIn(0, items.lastIndex)
                }
                Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(items, idx, startPositionMs),
                )
            },
            MoreExecutors.directExecutor(),
        )
    }

    override fun onSearch(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> {
        if (query.isBlank()) {
            session.notifySearchResultChanged(browser, query, 0, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }
        return scope.future {
            try {
                val entry = runSearch(query)
                putSearchCache(query, entry)
                session.notifySearchResultChanged(browser, query, entry.totalCount, params)
                LibraryResult.ofVoid()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] onSearch failed: ${e.message}")
                session.notifySearchResultChanged(browser, query, 0, params)
                LibraryResult.ofVoid()
            }
        }
    }

    override fun onGetSearchResult(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val catalog = browseCatalog
            ?: return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))
        return scope.future {
            try {
                val entry = getSearchCache(query) ?: runSearch(query).also { putSearchCache(query, it) }
                val items = catalog.searchResultItems(
                    tracks = entry.tracks,
                    albums = entry.albums,
                    artists = entry.artists,
                    playlists = entry.playlists,
                    genres = entry.genres,
                    page = page,
                    pageSize = pageSize,
                )
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] onGetSearchResult failed: ${e.message}")
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }
    }

    private fun getSearchCache(query: String): SearchCacheEntry? = synchronized(searchCacheLock) {
        val entry = searchCache[query] ?: return null
        if (!entry.isFresh()) {
            searchCache.remove(query)
            return null
        }
        return entry
    }

    private fun putSearchCache(query: String, entry: SearchCacheEntry) = synchronized(searchCacheLock) {
        searchCache[query] = entry
    }

    private fun clearSearchCache() = synchronized(searchCacheLock) { searchCache.clear() }

    private suspend fun runSearch(query: String): SearchCacheEntry {
        val local = try {
            localSearch?.search(query, limit = 50, playableOnly = false)
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic", "[MediaSessionCallback] local search failed: ${e.message}")
            null
        }
        var tracks = local?.tracks.orEmpty()
        val albums = local?.albums.orEmpty()
        val artists = local?.artists.orEmpty()
        val playlists = local?.playlists.orEmpty()
        val genres = local?.genres.orEmpty()

        // Optional search3 when local corpus empty, online, and not LocalOnly (ADR-0136).
        if (tracks.isEmpty() && albums.isEmpty() && artists.isEmpty() && !isLocalOnly()) {
            tracks = networkSearchTracks(query)
        }

        val total = tracks.size + albums.size + artists.size + playlists.size + genres.size
        return SearchCacheEntry(tracks, albums, artists, playlists, genres, total)
    }

    private suspend fun networkSearchTracks(query: String): List<com.lucasdss.ftpmusic.app.data.db.TrackEntity> {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        if (username.isEmpty() || password.isEmpty() || !DynamicBaseUrl.isConfigured()) {
            return emptyList()
        }
        return try {
            val auth = authHelper.buildAuthParams(username, password)
            val response = api.search3(query, songCount = 20, artistCount = 0, albumCount = 0, auth = auth)
            val sr = response["subsonic-response"] as? Map<*, *> ?: return emptyList()
            val searchResult = sr["searchResult3"] as? Map<*, *> ?: return emptyList()
            val songs: List<*> = when (val raw = searchResult["song"]) {
                is List<*> -> raw
                is Map<*, *> -> listOf(raw)
                else -> return emptyList()
            }
            val maps = songs.mapNotNull { it as? Map<*, *> }
            val ids = maps.mapNotNull { songIdOf(it["id"]) }
            val fromRoom = if (ids.isEmpty()) emptyList() else trackDao.getTracksByIds(ids)
            if (fromRoom.isNotEmpty()) {
                // Preserve search3 ranking where possible.
                val byId = fromRoom.associateBy { it.id }
                return ids.mapNotNull { byId[it] }.ifEmpty { fromRoom }
            }
            // Local corpus empty: synthesize thin TrackEntity rows from search3
            // so Auto search can still show / play streamable hits (ADR-0131).
            maps.mapNotNull { m ->
                val id = songIdOf(m["id"]) ?: return@mapNotNull null
                val rg = ReplayGainParse.fromSongMap(m)
                com.lucasdss.ftpmusic.app.data.db.TrackEntity(
                    id = id,
                    title = m["title"] as? String ?: id,
                    artist = m["artist"] as? String,
                    album = m["album"] as? String,
                    albumId = songIdOf(m["albumId"]),
                    artistId = songIdOf(m["artistId"]),
                    coverArtUrl = songIdOf(m["coverArt"]),
                    durationSeconds = when (val d = m["duration"]) {
                        is Number -> d.toInt()
                        is String -> d.toIntOrNull()
                        else -> null
                    },
                    rgTrackGain = rg.trackGain,
                    rgAlbumGain = rg.albumGain,
                    rgTrackPeak = rg.trackPeak,
                    rgAlbumPeak = rg.albumPeak,
                )
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic", "[MediaSessionCallback] search3 fallback failed: ${e.message}")
            emptyList()
        }
    }

    private fun songIdOf(raw: Any?): String? = when (raw) {
        is String -> raw.takeIf { it.isNotBlank() }
        is Number -> raw.toString()
        else -> null
    }

    /**
     * ADR-0146: Auto content-style hints — list for browsable + playable nodes.
     * Echo client recent/offline/suggested + extras; overlay CONTENT_STYLE keys.
     */
    private fun autoLibraryRootParams(client: MediaLibraryService.LibraryParams?): MediaLibraryService.LibraryParams {
        val extras = Bundle(client?.extras ?: Bundle.EMPTY).apply {
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
        }
        return MediaLibraryService.LibraryParams.Builder()
            .setRecent(client?.isRecent == true)
            .setOffline(client?.isOffline == true)
            .setSuggested(client?.isSuggested == true)
            .setExtras(extras)
            .build()
    }

    /** ADR-0136: align Auto/voice search with phone LocalOnly (radio source already gates). */
    private fun isLocalOnly(): Boolean = com.lucasdss.ftpmusic.app.data.cache.LocalOnlyPolicy.isLocalOnly(
        offlineModeManager?.isOfflineEnabled() == true,
    )

    private fun isRadioCurrent(mediaItem: MediaItem?): Boolean {
        if (mediaItem == null) return false
        val id = mediaItem.mediaId
        if (!id.isNullOrBlank() && AutoBrowseIds.isRadioMediaId(id)) return true
        return mediaItem.mediaMetadata.extras?.getString("type") == "radio"
    }

    /**
     * ADR-0087/0088: rebuild last queue from Room for BT / System UI resumption.
     * Never returns an empty playlist when a saved queue exists (Media3 FGS hazard).
     * When no queue: fail like the Media3 default (UnsupportedOperationException).
     * If the player is already seated (BT eager restore), return that playlist.
     */
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        val alreadySeated = withContext(mainDispatcher) {
            PlaybackResumptionMapper.fromPlayer(mediaSession.player)
        }
        if (alreadySeated != null) {
            android.util.Log.i(
                "ftpmusic",
                "[MediaSessionCallback] onPlaybackResumption using seated player " +
                    "items=${alreadySeated.mediaItems.size}",
            )
            return@future alreadySeated
        }
        val persistence = persistenceManager
            ?: throw UnsupportedOperationException("Queue persistence unavailable")
        val saved = persistence.restore()
            ?: throw UnsupportedOperationException("No saved queue for resumption")
        val playlist = PlaybackResumptionMapper.toMediaItemsWithStartPosition(
            saved,
            artworkUriFor = { track -> artworkUriForTrack(track.coverArt) },
        ) ?: throw UnsupportedOperationException("Empty saved queue")
        if (isForPlayback) {
            try {
                withContext(mainDispatcher) {
                    PlaybackResumptionMapper.applyTransportExtras(
                        mediaSession.player,
                        saved.repeatMode,
                        saved.shuffleEnabled,
                    )
                }
            } catch (e: Exception) {
                android.util.Log.w(
                    "ftpmusic",
                    "[MediaSessionCallback] applyTransportExtras failed: ${e.message}",
                )
            }
        }
        android.util.Log.i(
            "ftpmusic",
            "[MediaSessionCallback] onPlaybackResumption items=${playlist.mediaItems.size} " +
                "index=${playlist.startIndex} isForPlayback=$isForPlayback",
        )
        playlist
    }

    private fun artworkUriForTrack(coverArtId: String?): Uri? {
        if (coverArtId.isNullOrBlank() || coverArtId == "getCoverArt") return null
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        val baseUrl = DynamicBaseUrl.url.trimEnd('/')
        if (username.isEmpty() || password.isEmpty() || !DynamicBaseUrl.isConfigured()) return null
        return try {
            val authParams = authHelper.buildAuthParams(username, password)
            val authQs = authParams.entries.joinToString("&") {
                "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
            }
            Uri.parse("$baseUrl/rest/getCoverArt?id=$coverArtId&$authQs")
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun expandToAlbum(mediaId: String, prebuiltAuth: Map<String, String>? = null): List<MediaItem>? {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        val baseUrl = DynamicBaseUrl.url.trimEnd('/')
        if (username.isEmpty() || password.isEmpty() || !DynamicBaseUrl.isConfigured()) return null

        val track = trackDao.getTrack(mediaId) ?: return null
        val albumId = track.albumId ?: return null

        val albumTracks = metadataDao.getAlbumTracks(albumId)
        if (albumTracks.size <= 1) return null

        // If requested track not in album, fall back to single item
        if (albumTracks.none { it.id == mediaId }) return null
        // cached_album_tracks has no rg_*; overlay from tracks when present.
        val loudness = loudnessById(albumTracks.map { it.id })

        // Look up album name for setAlbumTitle
        val albumName = metadataDao.getAlbumName(albumId)

        // Build auth params once for all cover art URLs — reuse if provided by caller
        val authParams = prebuiltAuth ?: authHelper.buildAuthParams(username, password)
        val authQs = authParams.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }

        // Build MediaItems with the requested track FIRST, then remaining in order
        val allItems = albumTracks.map { t ->
            val url = authHelper.buildStreamUrl(baseUrl, t.id, username, password)
            val metadata = MediaMetadata.Builder()
                .setTitle(t.title)
                .setArtist(t.artist)
                .setAlbumTitle(albumName ?: "")
                .apply {
                    if (t.coverArt != null) {
                        setArtworkUri(android.net.Uri.parse("$baseUrl/rest/getCoverArt?id=${t.coverArt}&$authQs"))
                    }
                    setExtras(
                        Bundle().apply {
                            putLong("duration", (t.duration ?: 0) * 1000L)
                            putString("type", "music")
                            putString("artistId", t.artistId)
                            putString("albumId", t.albumId)
                            loudness[t.id]?.let { entity ->
                                with(ReplayGainUtil) { putReplayGainExtras(entity.toPlaybackTrack()) }
                            }
                        },
                    )
                }
                .build()

            MediaItem.Builder()
                .setMediaId(t.id)
                .setUri(url)
                .setMediaMetadata(metadata)
                .build()
        }

        // Reorder: requested track first, then rest in album order (single-pass)
        val (requested, rest) = allItems.partition { it.mediaId == mediaId }
        return requested + rest
    }

    /**
     * Voice / Assistant play-from-search: resolve extras + query, take the best
     * hit, expand to album (or artist top tracks). Returns empty on no hit —
     * callers must log (do not silent-succeed). ADR-0131: do not converge with
     * browse [onSearch] list results.
     */
    suspend fun searchAndNavidromeExpand(
        query: String,
        artistExtra: String? = null,
        albumExtra: String? = null,
        titleExtra: String? = null,
        mediaFocus: String? = null,
    ): List<MediaItem> {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        val baseUrl = DynamicBaseUrl.url.trimEnd('/')
        if (username.isEmpty() || password.isEmpty() || !DynamicBaseUrl.isConfigured()) {
            android.util.Log.d("ftpmusic", "[MediaSessionCallback] searchAndNavidromeExpand: credentials not available")
            return emptyList()
        }

        val auth = authHelper.buildAuthParams(username, password)
        val effectiveQuery = buildVoiceSearchQuery(query, artistExtra, albumExtra, titleExtra)
        if (effectiveQuery.isBlank() && artistExtra.isNullOrBlank()) {
            android.util.Log.d("ftpmusic", "[MediaSessionCallback] searchAndNavidromeExpand: empty query")
            return emptyList()
        }

        val focus = mediaFocus.orEmpty()
        val artistOnly = focus == MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE ||
            (titleExtra.isNullOrBlank() && albumExtra.isNullOrBlank() && !artistExtra.isNullOrBlank())
        val albumFocus = focus == MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE ||
            (!albumExtra.isNullOrBlank() && titleExtra.isNullOrBlank())

        // Prefer local FTS/LIKE corpus (same as Search tab), then search3.
        try {
            if (artistOnly && !artistExtra.isNullOrBlank()) {
                val artistHit = resolveArtistVoice(artistExtra)
                if (artistHit != null) {
                    android.util.Log.d(
                        "ftpmusic",
                        "[MediaSessionCallback] searchAndNavidromeExpand: artist hit '$artistExtra' → ${artistHit.id}",
                    )
                    return expandForPlaybackArtist(artistHit.id)
                }
            }
            val local = localSearch?.search(effectiveQuery.ifBlank { artistExtra.orEmpty() }, limit = 10, playableOnly = false)
            if (artistOnly) {
                val localArtist = local?.artists?.firstOrNull()
                if (localArtist != null) {
                    return expandForPlaybackArtist(localArtist.id)
                }
            }
            // Album-focused Assistant extras: expand album before any track hit.
            if (albumFocus) {
                val localAlbum = local?.albums?.firstOrNull()
                if (localAlbum != null) {
                    android.util.Log.d(
                        "ftpmusic",
                        "[MediaSessionCallback] searchAndNavidromeExpand: local album '$effectiveQuery' → ${localAlbum.id}",
                    )
                    return browseCatalog?.expandForPlayback(AutoBrowseIds.album(localAlbum.id)).orEmpty()
                }
            }
            val localTrack = local?.tracks?.firstOrNull()
            if (localTrack != null) {
                android.util.Log.d(
                    "ftpmusic",
                    "[MediaSessionCallback] searchAndNavidromeExpand: local hit '$effectiveQuery' → ${localTrack.id}",
                )
                return expandToAlbum(localTrack.id, auth)
                    ?: listOfNotNull(singleTrackMediaItem(localTrack, auth))
            }
            val localAlbum = local?.albums?.firstOrNull()
            if (localAlbum != null) {
                return browseCatalog?.expandForPlayback(AutoBrowseIds.album(localAlbum.id)).orEmpty()
            }
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic", "[MediaSessionCallback] local search failed: ${e.message}")
        }

        // ADR-0136: LocalOnly / offline → Room only (no search3).
        if (isLocalOnly()) {
            android.util.Log.d(
                "ftpmusic",
                "[MediaSessionCallback] searchAndNavidromeExpand: local-only — no hit for '$effectiveQuery'",
            )
            return emptyList()
        }

        val response = api.search3(
            effectiveQuery.ifBlank { artistExtra.orEmpty() },
            songCount = 10,
            artistCount = 20,
            albumCount = 10,
            auth = auth,
        )
        val sr = response["subsonic-response"] as? Map<*, *> ?: run {
            android.util.Log.d(
                "ftpmusic",
                "[MediaSessionCallback] searchAndNavidromeExpand: no subsonic-response in result",
            )
            return emptyList()
        }
        val searchResult = sr["searchResult3"] as? Map<*, *> ?: run {
            android.util.Log.d("ftpmusic", "[MediaSessionCallback] searchAndNavidromeExpand: no searchResult3")
            return emptyList()
        }

        if (artistOnly) {
            val artists: List<*> = when (val raw = searchResult["artist"]) {
                is List<*> -> raw
                is Map<*, *> -> listOf(raw)
                else -> emptyList<Any>()
            }
            val firstArtist = artists.firstOrNull() as? Map<*, *>
            val artistId = songIdOf(firstArtist?.get("id"))
            if (artistId != null) {
                android.util.Log.d(
                    "ftpmusic",
                    "[MediaSessionCallback] searchAndNavidromeExpand: network artist '$artistExtra' → $artistId",
                )
                return expandForPlaybackArtist(artistId)
            }
        }

        if (albumFocus) {
            val albums: List<*> = when (val raw = searchResult["album"]) {
                is List<*> -> raw
                is Map<*, *> -> listOf(raw)
                else -> emptyList<Any>()
            }
            val firstAlbum = albums.firstOrNull() as? Map<*, *>
            val albumId = songIdOf(firstAlbum?.get("id"))
            if (albumId != null) {
                android.util.Log.d(
                    "ftpmusic",
                    "[MediaSessionCallback] searchAndNavidromeExpand: network album '$effectiveQuery' → $albumId",
                )
                return browseCatalog?.expandForPlayback(AutoBrowseIds.album(albumId)).orEmpty()
            }
        }

        val songs: List<*> = when (val raw = searchResult["song"]) {
            is List<*> -> raw
            is Map<*, *> -> listOf(raw)
            else -> null
        } ?: run {
            android.util.Log.d(
                "ftpmusic",
                "[MediaSessionCallback] searchAndNavidromeExpand: no songs for '$effectiveQuery'",
            )
            return emptyList()
        }
        if (songs.isEmpty()) return emptyList()

        val firstSong = songs.first() as? Map<*, *> ?: return emptyList()
        val songId = songIdOf(firstSong["id"]) ?: return emptyList()
        android.util.Log.d(
            "ftpmusic",
            "[MediaSessionCallback] searchAndNavidromeExpand: matched '$effectiveQuery' → songId=$songId",
        )

        return expandToAlbum(songId, auth)
            ?: listOfNotNull(singleTrackFromSongMap(firstSong, songId, auth, baseUrl))
    }

    private fun buildVoiceSearchQuery(
        query: String,
        artistExtra: String?,
        albumExtra: String?,
        titleExtra: String?,
    ): String {
        titleExtra?.takeIf { it.isNotBlank() }?.let { title ->
            val artist = artistExtra?.takeIf { it.isNotBlank() }
            return if (artist != null) "$title $artist" else title
        }
        albumExtra?.takeIf { it.isNotBlank() }?.let { album ->
            val artist = artistExtra?.takeIf { it.isNotBlank() }
            return if (artist != null) "$album $artist" else album
        }
        if (query.isNotBlank()) return query.trim()
        return artistExtra?.trim().orEmpty()
    }

    private suspend fun resolveArtistVoice(name: String): com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity? {
        metadataDao.getArtistByExactName(name)?.let { return it }
        val normalized = com.lucasdss.ftpmusic.app.data.search.ArtistNameNormalizer.normalize(name)
        metadataDao.getArtistByNormalizedName(normalized)?.let { return it }
        val local = localSearch?.search(name, limit = 5, playableOnly = false)
        return local?.artists?.firstOrNull()
    }

    private suspend fun expandForPlaybackArtist(artistId: String): List<MediaItem> =
        browseCatalog?.expandForPlayback(AutoBrowseIds.artist(artistId)).orEmpty()

    /** ADR-0132: single-track stream item when album expand is unavailable. */
    private fun singleTrackMediaItem(
        track: TrackEntity,
        auth: Map<String, String>,
    ): MediaItem? {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        val baseUrl = DynamicBaseUrl.url.trimEnd('/')
        if (username.isEmpty() || password.isEmpty() || !DynamicBaseUrl.isConfigured()) return null
        val url = authHelper.buildStreamUrl(baseUrl, track.id, username, password)
        val authQs = auth.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album)
            .apply {
                track.coverArtUrl?.let {
                    setArtworkUri(Uri.parse("$baseUrl/rest/getCoverArt?id=$it&$authQs"))
                }
                setExtras(
                    Bundle().apply {
                        putLong("duration", (track.durationSeconds ?: 0) * 1000L)
                        putString("type", "music")
                        putString("artistId", track.artistId)
                        putString("albumId", track.albumId)
                        with(ReplayGainUtil) { putReplayGainExtras(track.toPlaybackTrack()) }
                    },
                )
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()
    }

    private suspend fun singleTrackFromSongMap(
        song: Map<*, *>,
        songId: String,
        auth: Map<String, String>,
        baseUrl: String,
    ): MediaItem? {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        if (username.isEmpty() || password.isEmpty()) return null
        val url = authHelper.buildStreamUrl(baseUrl, songId, username, password)
        val authQs = auth.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val coverArt = songIdOf(song["coverArt"])
        val playback = playbackTrackFromSong(song, songId)
        val metadata = MediaMetadata.Builder()
            .setTitle(song["title"] as? String ?: songId)
            .setArtist(song["artist"] as? String)
            .setAlbumTitle(song["album"] as? String)
            .apply {
                if (coverArt != null) {
                    setArtworkUri(Uri.parse("$baseUrl/rest/getCoverArt?id=$coverArt&$authQs"))
                }
                setExtras(
                    Bundle().apply {
                        val duration = when (val d = song["duration"]) {
                            is Number -> d.toLong() * 1000L
                            is String -> d.toLongOrNull()?.times(1000L) ?: 0L
                            else -> 0L
                        }
                        putLong("duration", duration)
                        putString("type", "music")
                        putString("artistId", songIdOf(song["artistId"]))
                        putString("albumId", songIdOf(song["albumId"]))
                        with(ReplayGainUtil) { putReplayGainExtras(playback) }
                    },
                )
            }
            .build()
        return MediaItem.Builder()
            .setMediaId(songId)
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()
    }

    /**
     * OpenSubsonic tags on the song map, then Room local LUFS / hasLocalAudio
     * for any null the map did not set.
     */
    private suspend fun playbackTrackFromSong(song: Map<*, *>, songId: String): Track {
        val rg = ReplayGainParse.fromSongMap(song)
        val tagged = with(ReplayGainParse) {
            Track(
                id = songId,
                title = song["title"] as? String ?: songId,
                artist = song["artist"] as? String,
                album = song["album"] as? String,
                albumId = songIdOf(song["albumId"]),
                artistId = songIdOf(song["artistId"]),
            ).withReplayGain(rg)
        }
        val room = try {
            trackDao.getTrack(songId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return tagged
        return with(ReplayGainParse) {
            tagged.withRoomLoudness(
                rgTrackGain = room.rgTrackGain,
                rgAlbumGain = room.rgAlbumGain,
                rgTrackPeak = room.rgTrackPeak,
                rgAlbumPeak = room.rgAlbumPeak,
                rgLocalGain = room.rgLocalGain,
                rgLocalPeak = room.rgLocalPeak,
                hasLocalAudio = room.isDownloaded || !room.cachedFilePath.isNullOrBlank(),
            )
        }
    }

    /** Album-cache rows have no rg_*. Missing Room rows play untagged. */
    private suspend fun loudnessById(ids: List<String>): Map<String, TrackEntity> {
        if (ids.isEmpty()) return emptyMap()
        return try {
            val out = HashMap<String, TrackEntity>(ids.size)
            for (chunk in ids.chunked(500)) {
                trackDao.getTracksByIds(chunk).forEach { out[it.id] = it }
            }
            out
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
    }

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val current = try {
            session.player.currentMediaItem
        } catch (_: Exception) {
            null
        }
        val radio = isRadioCurrent(current)
        val snap = reactionController?.reactions?.value
        val forAuto = session.isAutoCompanionController(controller) ||
            session.isAutomotiveController(controller)
        val buttons = if (radio) {
            ImmutableList.of()
        } else {
            MediaSessionReactionCommands.buttons(
                isStarred = snap?.isStarred == true,
                isDisliked = snap?.isDisliked == true,
                forAutoCompanion = forAuto,
            )
        }
        val ctx = appContext
        val storage = secureStorage
        if (ctx != null && storage != null) {
            try {
                AutoConnectAlertNotifier.maybeNotify(ctx, session, controller, storage)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-aa", "connect alert failed: ${e.message}")
            }
        }
        val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
            .buildUpon()
            .add(MediaSessionReactionCommands.LIKE_COMMAND)
            .add(MediaSessionReactionCommands.DISLIKE_COMMAND)
            .add(MediaSessionQueueCommands.PLAY_NEXT_COMMAND)
            .add(MediaSessionQueueCommands.ADD_TO_QUEUE_COMMAND)
            .add(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
            .build()
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommands)
            .setMediaButtonPreferences(buttons)
            .setCustomLayout(buttons)
            .build()
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val action = customCommand.customAction
        if (MediaSessionQueueCommands.isQueueAction(action)) {
            return handleQueueCustomCommand(session, action, args)
        }
        if (action != MediaSessionReactionCommands.ACTION_LIKE &&
            action != MediaSessionReactionCommands.ACTION_DISLIKE
        ) {
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        }
        val controllerRef = reactionController
            ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        return scope.future {
            val current = withContext(mainDispatcher) { session.player.currentMediaItem }
            if (isRadioCurrent(current)) {
                return@future SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED)
            }
            val trackId = current?.mediaId
            if (trackId.isNullOrBlank()) {
                return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
            }
            try {
                // Emit via controller — MediaService.wireReactionSurfaceUpdates refreshes
                // session buttons / ThumbRating / notification (ADR-0118).
                when (action) {
                    MediaSessionReactionCommands.ACTION_LIKE -> controllerRef.toggleLike(trackId)
                    else -> controllerRef.toggleDislike(trackId, announce = false)
                }
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] reaction failed: ${e.message}")
                SessionResult(SessionResult.RESULT_ERROR_UNKNOWN)
            }
        }
    }

    /** ADR-0137: Play Next / Add for browse-item mediaId in command args. */
    private fun handleQueueCustomCommand(
        session: MediaSession,
        action: String,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        val pm = playbackManager
            ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        return scope.future {
            val mediaId = args.getString(MediaConstants.EXTRA_KEY_MEDIA_ID)
                ?.takeIf { it.isNotBlank() }
                ?: withContext(mainDispatcher) { session.player.currentMediaItem?.mediaId }
            if (mediaId.isNullOrBlank()) {
                return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
            }
            if (AutoBrowseIds.isRadioMediaId(mediaId) ||
                AutoBrowseIds.isBrowseNode(mediaId) ||
                AutoBrowseIds.isQueueTrack(mediaId)
            ) {
                return@future SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED)
            }
            val entity = trackDao.getTrack(mediaId)
                ?: return@future SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE)
            val streamUri = streamUriForTrackId(mediaId)
                ?: return@future SessionResult(SessionResult.RESULT_ERROR_BAD_VALUE)
            val track = entity.toPlaybackTrack()
            try {
                withContext(mainDispatcher) {
                    val player = session.player
                    val wasEmpty = player.mediaItemCount == 0
                    when (action) {
                        MediaSessionQueueCommands.ACTION_PLAY_NEXT ->
                            pm.playNext(track, streamUri.toString())

                        MediaSessionQueueCommands.ACTION_ADD_TO_QUEUE ->
                            pm.addToQueue(track, streamUri.toString())
                    }
                    if (wasEmpty && player.mediaItemCount > 0) {
                        player.prepare()
                        A2dpSpeakerHold.clear()
                        player.play()
                    }
                }
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] queue command failed: ${e.message}")
                SessionResult(SessionResult.RESULT_ERROR_UNKNOWN)
            }
        }
    }

    private fun streamUriForTrackId(trackId: String): Uri? {
        val username = SubsonicCredentials.username
        val password = SubsonicCredentials.password
        val baseUrl = DynamicBaseUrl.url.trimEnd('/')
        if (username.isEmpty() || password.isEmpty() || !DynamicBaseUrl.isConfigured()) {
            return null
        }
        return Uri.parse(authHelper.buildStreamUrl(baseUrl, trackId, username, password))
    }

    override fun onSetRating(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        rating: Rating,
    ): ListenableFuture<SessionResult> {
        val controllerRef = reactionController
            ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        if (rating !is ThumbRating) {
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        }
        return scope.future {
            val currentItem = withContext(mainDispatcher) { session.player.currentMediaItem }
            if (isRadioCurrent(currentItem)) {
                return@future SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED)
            }
            val trackId = currentItem?.mediaId
            if (trackId.isNullOrBlank()) {
                return@future SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE)
            }
            try {
                val current = controllerRef.load(trackId)
                when {
                    !rating.isRated -> {
                        when {
                            current.isStarred -> controllerRef.toggleLike(trackId, wasStarred = true)
                            current.isDisliked ->
                                controllerRef.toggleDislike(trackId, wasDisliked = true, announce = false)
                            else -> Unit
                        }
                    }

                    rating.isThumbsUp -> {
                        if (!current.isStarred) {
                            controllerRef.toggleLike(trackId, wasStarred = false)
                        }
                    }

                    else -> {
                        if (!current.isDisliked) {
                            controllerRef.toggleDislike(trackId, wasDisliked = false, announce = false)
                        }
                    }
                }
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaSessionCallback] onSetRating failed: ${e.message}")
                SessionResult(SessionResult.RESULT_ERROR_UNKNOWN)
            }
        }
    }

    /** Refresh overflow / Auto-slot buttons + ThumbRating after a reaction change. */
    fun refreshReactionSurfaces(session: MediaSession, snap: CurrentTrackReactionController.Snapshot) {
        val current = try {
            session.player.currentMediaItem
        } catch (_: Exception) {
            null
        }
        if (isRadioCurrent(current)) {
            try {
                session.setMediaButtonPreferences(ImmutableList.of())
                session.setCustomLayout(ImmutableList.of())
                for (controller in session.connectedControllers) {
                    session.setMediaButtonPreferences(controller, ImmutableList.of())
                    session.setCustomLayout(controller, ImmutableList.of())
                }
            } catch (_: Exception) {
                // Session may be released during teardown.
            }
            return
        }
        val overflowButtons = MediaSessionReactionCommands.buttons(
            snap.isStarred,
            snap.isDisliked,
            forAutoCompanion = false,
        )
        val autoButtons = MediaSessionReactionCommands.buttons(
            snap.isStarred,
            snap.isDisliked,
            forAutoCompanion = true,
        )
        try {
            // Default / notification controllers keep overflow-only thumbs (ADR-0118).
            session.setMediaButtonPreferences(overflowButtons)
            session.setCustomLayout(overflowButtons)
            // ADR-0159: Auto companion gets forward/back slots for visible feedback.
            for (controller in session.connectedControllers) {
                val forAuto = session.isAutoCompanionController(controller) ||
                    session.isAutomotiveController(controller)
                val buttons = if (forAuto) autoButtons else overflowButtons
                session.setMediaButtonPreferences(controller, buttons)
                session.setCustomLayout(controller, buttons)
            }
        } catch (_: Exception) {
            // Session may be released during teardown.
        }
        MediaSessionReactionCommands.applyThumbRatingToCurrentItem(
            session.player,
            snap.isStarred,
            snap.isDisliked,
        )
    }

    /**
     * ADR-0088: MediaSessionCallback is a DI singleton — do **not** cancel its
     * CoroutineScope on MediaService destroy or onPlaybackResumption dies until
     * process death. ADR-0132: clear search cache on service teardown.
     */
    fun destroy() {
        clearSearchCache()
    }
}
