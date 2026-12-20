package com.lucasdss.ftpmusic.app.playback

import android.app.PendingIntent
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerAudioProcessor
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerOutputMonitor
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.MediaQueue
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.lucasdss.ftpmusic.app.data.cache.CacheSpanState
import com.lucasdss.ftpmusic.app.data.cache.StickyUnplayableRegistry
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.QueueJournalDao
import com.lucasdss.ftpmusic.app.data.db.QueueJournalEntity
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.repository.ScrobbleService
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder
import com.lucasdss.ftpmusic.app.di.SubsonicCredentials
import com.lucasdss.ftpmusic.app.ui.player.CastButtonState
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Media playback service with Cast support.
 * Pattern adapted from Tempo's MediaService.kt
 */

/** Action taken by the error auto-skip guard after a track fails to play. */
internal enum class ErrorSkipAction {
    SKIP_NEXT,
    LAST_TRACK_STOP,
    RETRY_LIMIT_STOP,
    RADIO_IGNORE,

    /** Cross-track Source-error circuit tripped (ADR-0111). */
    CIRCUIT_STOP,

    /** N1-C: bounded burst — pause and resume past the failed run on the next play. */
    PAUSE_BURST,
}

/** SQLite host-parameter budget for journal hydration IN (...) reads. */
private const val JOURNAL_HYDRATE_CHUNK = 500

/** Bounded rows per CP-6 fallback tier (target is `maxTracks` = 10). */
private const val CONTINUOUS_PLAY_FALLBACK_LIMIT = 50

/** Autoplay tracks appended per CP-6 fallback burst. */
private const val CONTINUOUS_PLAY_FALLBACK_TARGET = 10

/**
 * Pure decision logic for [MediaService]'s error auto-skip guard.
 *
 * @param errorCount consecutive errors on the current track (resets on transition)
 * @param currentMediaId media id of the failed track (null when unknown)
 * @param currentIndex current queue index
 * @param mediaItemCount total items in the queue
 */
internal fun decideErrorSkipAction(
    errorCount: Int,
    currentMediaId: String?,
    currentIndex: Int,
    mediaItemCount: Int,
): ErrorSkipAction = when {
    errorCount > 3 -> ErrorSkipAction.RETRY_LIMIT_STOP

    currentMediaId != null && AutoBrowseIds.isRadioMediaId(currentMediaId) ->
        ErrorSkipAction.RADIO_IGNORE

    currentIndex + 1 < mediaItemCount -> ErrorSkipAction.SKIP_NEXT

    else -> ErrorSkipAction.LAST_TRACK_STOP
}

/**
 * Non-sticky [ErrorSkipAction.LAST_TRACK_STOP] after sticky IO (ADR-0164 harden):
 * if Continuous Play already grew the timeline during the hop, jump to the first
 * new index ([itemCountAtError]); else stop and arm [MediaService] autoSkipLeftIdle.
 */
internal enum class NonStickyLastFinish {
    SEEK_FIRST_NEW,
    STOP_IDLE,
}

internal fun decideNonStickyLastFinish(
    liveMediaItemCount: Int,
    itemCountAtError: Int,
): NonStickyLastFinish =
    if (liveMediaItemCount > itemCountAtError) {
        NonStickyLastFinish.SEEK_FIRST_NEW
    } else {
        NonStickyLastFinish.STOP_IDLE
    }

/**
 * After sticky [REMOVE_TERMINAL] excised current. Mid-queue resumes; last index
 * prefers CP first-new over replaying previous (dump 17:11 shape).
 */
internal enum class StickyRemoveCurrentFinish {
    /** Mid-queue: Media3 already advanced on remove-current — prepare/play. */
    RESUME_MID,

    /** Last index and CP/items already sit at [seekIndex] — seek + prepare/play. */
    SEEK_FIRST_NEW,

    /** Last index, no next yet — stop and arm autoSkipLeftIdle for a later CP append. */
    STOP_IDLE,
}

internal fun decideStickyRemoveCurrentFinish(
    wasLastIndex: Boolean,
    liveCountAfterRemove: Int,
    removeIdx: Int,
): StickyRemoveCurrentFinish = when {
    !wasLastIndex -> StickyRemoveCurrentFinish.RESUME_MID
    liveCountAfterRemove > removeIdx -> StickyRemoveCurrentFinish.SEEK_FIRST_NEW
    else -> StickyRemoveCurrentFinish.STOP_IDLE
}

/**
 * When the Subsonic server is unreachable, skip past uncached queue items to
 * the next fully-cached track (cache-only playback). Returns null if none.
 */
internal fun findNextCachedIndex(
    fromIndex: Int,
    mediaItemCount: Int,
    mediaIdAt: (Int) -> String?,
    isCached: (String) -> Boolean,
): Int? {
    for (i in (fromIndex + 1) until mediaItemCount) {
        val id = mediaIdAt(i) ?: continue
        if (AutoBrowseIds.isRadioMediaId(id)) continue
        if (isCached(id)) return i
    }
    return null
}

/**
 * ADR-0101/0106: BT/offline seat — prefer fully-cached index at or after
 * [fromIndex] (includes current), then wrap before [fromIndex]. Skips radio.
 * Null when none playable from cache.
 */
internal fun resolveOfflineStartIndex(
    fromIndex: Int,
    mediaItemCount: Int,
    mediaIdAt: (Int) -> String?,
    isCached: (String) -> Boolean,
): Int? {
    if (mediaItemCount <= 0) return null
    val start = fromIndex.coerceIn(0, mediaItemCount - 1)
    for (offset in 0 until mediaItemCount) {
        val i = (start + offset) % mediaItemCount
        val id = mediaIdAt(i) ?: continue
        if (AutoBrowseIds.isRadioMediaId(id)) continue
        if (isCached(id)) return i
    }
    return null
}

/**
 * ADR-0101/0106: same gates as [OfflineAwareHttpDataSource] open path —
 * offline mode, no OS net, server unreachable, or cellular LOCAL_ONLY.
 */
internal fun computeBtPlaybackNetworkBlocked(
    offlineQueueEnabled: Boolean,
    hasOsNetwork: Boolean,
    serverReachable: Boolean,
    cellularHardLocal: Boolean,
): Boolean = offlineQueueEnabled || !hasOsNetwork || !serverReachable || cellularHardLocal

/**
 * Dual index for party AUTO CAS. Prefer the Dual-mapped diagnostic index over
 * [Player.currentMediaItemIndex] — while casting the latter is the trimmed
 * receiver window, not Dual.
 */
internal fun partyAutoAdvanceDualIndex(
    dualMappedIndex: Int?,
    playerWindowIndex: Int?,
): Int = (dualMappedIndex ?: playerWindowIndex?.takeIf { it >= 0 }) ?: 0

/**
 * Cast+party AUTO index: receiver currentItemId → Dual first, then transition
 * [queueEntryId] (duplicate mediaId safe), then mediaId / window fallbacks.
 * Avoids mediaId-first matching that rewinds CAS to an earlier duplicate.
 */
internal fun partyAutoAdvanceIndexCasting(
    receiverMappedIndex: Int?,
    transitionEntryId: Int,
    dualIndexForEntryId: (Int) -> Int,
    mediaIdMappedIndex: Int?,
    playerWindowIndex: Int?,
): Int {
    if (receiverMappedIndex != null && receiverMappedIndex >= 0) return receiverMappedIndex
    if (transitionEntryId > 0) {
        val byEntry = dualIndexForEntryId(transitionEntryId)
        if (byEntry >= 0) return byEntry
    }
    return partyAutoAdvanceDualIndex(mediaIdMappedIndex, playerWindowIndex)
}

/**
 * User-facing message when a manual Cast connect times out (no session events
 * within the timeout window). First sentence keeps the historical text; the
 * second gives actionable recovery. A connect that produces NO
 * onSessionStarted / onSessionStartFailed / onDeviceInfoChanged(remote=true)
 * means the failure happened inside Google Play Services (e.g. a corrupted
 * Cast dynamite module — logcat shows DynamiteLoaderV2Impl "Module APK has
 * been modified" — or the phone and device on different networks), which is
 * invisible to the app because no SessionManager callback fires. The message
 * must therefore tell the user what to check instead of a bare "try again".
 * Pure function, unit-tested.
 */
internal fun buildCastConnectTimeoutMessage(deviceName: String): String =
    "Couldn't connect to \"$deviceName\". Please try again. " +
        "If it keeps failing, make sure the phone and cast device are on the " +
        "same Wi-Fi, and that Google Play Services is up to date " +
        "(Settings → Apps → Google Play Services → Storage → Clear cache)."

/** CastStatusCodes.TIMEOUT — transient; reconnect may succeed. */
internal const val CAST_END_TIMEOUT = 2155

/** CastStatusCodes.APPLICATION_NOT_RUNNING — receiver launching; reconnect. */
internal const val CAST_END_APP_NOT_RUNNING = 2161

/**
 * Cache key for a Subsonic stream URL — the track id query parameter, falling
 * back to the full URL when absent. Must be identical across ALL cache users
 * (CacheDataSource streaming writes, DownloadManager imports, Cast proxy) so a
 * stream-cached track is a read-cache hit and vice versa.
 */
internal fun streamCacheKey(uriString: String): String {
    val uri = android.net.Uri.parse(uriString)
    return uri.getQueryParameter("id") ?: uriString
}

/**
 * Subsonic stream track id from a URL query (`id=`), or null when absent.
 * String-based so JVM unit tests do not need a live [android.net.Uri].
 */
internal fun streamUrlTrackId(uriString: String): String? {
    val match = Regex("""[?&]id=([^&]*)""").find(uriString) ?: return null
    return try {
        java.net.URLDecoder.decode(match.groupValues[1], "UTF-8")
    } catch (_: Exception) {
        match.groupValues[1]
    }
}

/**
 * Ensure a stream URL's `id=` query matches [trackId]. Mismatched zip of
 * persisted track metadata + URL (UI ANIMAL / audio TAKE IT) is rewritten
 * before MediaItem build so mediaId, metadata, cache key, and bytes agree.
 */
internal fun alignStreamUrlToTrackId(trackId: String, url: String): String {
    val uriId = streamUrlTrackId(url) ?: return url
    if (uriId == trackId) return url
    android.util.Log.e(
        "ftpmusic-playback",
        "identity mismatch mediaId=$trackId uriId=$uriId — rewriting stream URL",
    )
    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
        "ftpmusic-playback",
        "identity mismatch mediaId=$trackId uriId=$uriId",
    )
    return url.replace(Regex("""([?&])id=[^&]*"""), "$1id=$trackId")
}

internal object MediaServiceStartRequest {
    const val ACTION_INITIALIZE = "com.lucasdss.ftpmusic.action.INITIALIZE_PLAYBACK"
    const val ACTION_PLAYBACK = "com.lucasdss.ftpmusic.action.START_PLAYBACK"

    /** Bluetooth A2DP resume: promote FGS + restore queue + play (ADR-0072). */
    const val ACTION_BT_AUTOPLAY = "com.lucasdss.ftpmusic.action.BT_AUTOPLAY"

    /** Legacy alias (ADR-0071) — still accepted for in-flight PendingIntents. */
    const val ACTION_CAR_BT_AUTOPLAY = "com.lucasdss.ftpmusic.action.CAR_BT_AUTOPLAY"

    /**
     * Resume-notification PendingIntent marks user gesture so API ≥37 may play()
     * (ADR-0133). Background A2DP wakes leave this false.
     */
    const val EXTRA_USER_INITIATED_RESUME =
        "com.lucasdss.ftpmusic.extra.USER_INITIATED_RESUME"

    /** Warm AudioDeviceCallback vs cold ACL/manifest — Intent + static (ADR-0161 harden). */
    const val EXTRA_BT_AUTOPLAY_SOURCE = "com.lucasdss.ftpmusic.extra.BT_AUTOPLAY_SOURCE"
    const val BT_SOURCE_WARM = "warm"
    const val BT_SOURCE_COLD = "cold"

    /** Coalesce rapid user-play FGS reasserts (album tap storms). */
    const val FOREGROUND_PROMOTE_COALESCE_MS = 1_500L

    @Volatile
    var foregroundRequested: Boolean = false

    /** When true, queue restore must not pause; consume once handled. */
    @Volatile
    var btAutoplayRequested: Boolean = false

    /**
     * True when BT wake came from Resume notif tap (user-initiated WIU).
     * Cleared with [clearBtAutoplayFlags].
     */
    @Volatile
    var userInitiatedResume: Boolean = false

    /**
     * [BT_SOURCE_WARM] or [BT_SOURCE_COLD] for the in-flight Path B wake.
     * Cleared with [clearBtAutoplayFlags].
     */
    @Volatile
    var btAutoplaySource: String = BT_SOURCE_COLD

    /**
     * MainActivity ACTION_INITIALIZE warm-start — skip early FGS notification.
     * Default false so MediaButton / unknown FGS wakes promote early (ADR-0088).
     */
    @Volatile
    var backgroundWarmStart: Boolean = false

    /**
     * True after a successful mediaPlayback [startForeground] / reassert on the
     * live service. Cleared on destroy. Used to coalesce user-play promotes.
     */
    @Volatile
    var foregroundLive: Boolean = false

    /** [android.os.SystemClock.elapsedRealtime] of last successful FGS assert. */
    @Volatile
    var lastForegroundAssertAtMs: Long = 0L

    private val serviceEpochCounter = java.util.concurrent.atomic.AtomicLong(0L)

    /** Bump on each MediaService onCreate — identifies the live instance. */
    fun nextServiceEpoch(): Long = serviceEpochCounter.incrementAndGet()

    fun currentServiceEpoch(): Long = serviceEpochCounter.get()

    fun markForegroundAsserted(nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        foregroundLive = true
        lastForegroundAssertAtMs = nowMs
    }

    fun clearForegroundLive() {
        foregroundLive = false
    }

    /** Clear BT autoplay flags after seat / play / abort. */
    fun clearBtAutoplayFlags() {
        btAutoplayRequested = false
        userInitiatedResume = false
        btAutoplaySource = BT_SOURCE_COLD
    }
}

/** Skip redundant user-play FGS promote when already live and recently asserted. */
internal fun shouldCoalesceUserPlaybackPromote(
    foregroundLive: Boolean,
    lastAssertAtMs: Long,
    nowMs: Long,
    coalesceMs: Long = MediaServiceStartRequest.FOREGROUND_PROMOTE_COALESCE_MS,
): Boolean = foregroundLive && coalesceMs > 0L && (nowMs - lastAssertAtMs) < coalesceMs

/** Destroy-time queue persist belongs only to the live MediaService epoch. */
internal fun shouldPersistTeardownQueue(
    instanceEpoch: Long,
    liveEpoch: Long,
): Boolean = instanceEpoch > 0L && instanceEpoch == liveEpoch

/** Restore cancel must not be logged as failure or clear BT flags. */
internal fun isQueueRestoreCancellation(error: Throwable): Boolean =
    error is kotlinx.coroutines.CancellationException ||
        error.cause is kotlinx.coroutines.CancellationException

/**
 * Promote mediaPlayback FGS before heavy onCreate work.
 * INITIALIZE warm-start stays background; BT / MediaButton / playback promote.
 */
internal fun shouldPromotePlaybackOnCreate(
    foregroundRequested: Boolean,
    btAutoplayRequested: Boolean = false,
    backgroundWarmStart: Boolean = false,
): Boolean = foregroundRequested || btAutoplayRequested || !backgroundWarmStart

internal fun shouldReassertPlayback(action: String?): Boolean =
    action == MediaServiceStartRequest.ACTION_PLAYBACK || isBtAutoplayAction(action)

internal fun isBtAutoplayAction(action: String?): Boolean = action == MediaServiceStartRequest.ACTION_BT_AUTOPLAY ||
    action == MediaServiceStartRequest.ACTION_CAR_BT_AUTOPLAY

internal fun playbackServiceStartMode(action: String?): Int =
    if (action == MediaServiceStartRequest.ACTION_INITIALIZE) {
        android.app.Service.START_NOT_STICKY
    } else {
        android.app.Service.START_STICKY
    }

@AndroidEntryPoint
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MediaService : MediaLibraryService() {

    @Inject lateinit var mediaSession: MediaLibraryService.MediaLibrarySession

    @Inject lateinit var playbackProvider: MediaSessionPlaybackProvider

    @Inject lateinit var persistenceManager: QueuePersistenceManager

    @Inject lateinit var playbackManager: PlaybackManager

    @Inject lateinit var scrobbleService: ScrobbleService

    @Inject lateinit var downloadManager: com.lucasdss.ftpmusic.app.data.cache.DownloadManager

    @Inject lateinit var castPreferences: CastPreferences

    @Inject lateinit var authHelper: SubsonicAuthHelper

    @Inject lateinit var cacheService: com.lucasdss.ftpmusic.app.data.cache.CacheService

    @Inject lateinit var queueJournalDao: QueueJournalDao

    @Inject lateinit var trackDao: TrackDao

    @Inject lateinit var metadataDao: CachedMetadataDao

    @Inject lateinit var secureStorage: com.lucasdss.ftpmusic.app.data.security.SecureStorage

    @Inject lateinit var serverConfigStore: com.lucasdss.ftpmusic.app.di.ServerConfigStore

    /** Cast tier 3 (castFromPhone): LAN proxy serving cached audio to the Cast receiver. */
    @Inject lateinit var playbackProxy: PlaybackProxy

    /** Unified audio cache shared with DownloadManager, CacheService and the Cast proxy. */
    @Inject lateinit var unifiedAudioCache: SimpleCache

    @Inject lateinit var mediaSessionCallback: MediaSessionCallback

    @Inject lateinit var reactionController: CurrentTrackReactionController

    @Inject lateinit var offlineModeManager: com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager

    /** N11-3: authenticated album verification + guarded purge after a confirmed removal. */
    @Inject lateinit var albumReconciler: AlbumReconciler

    @Inject lateinit var partyHostCommander: com.lucasdss.ftpmusic.app.party.PartyHostCommander

    @Inject lateinit var partySessionController: com.lucasdss.ftpmusic.app.party.PartySessionController

    // Cached CastContext — avoids repeated getSharedInstance() calls
    private val castCtx: CastContext? by lazy {
        try {
            CastContext.getSharedInstance(this)
        } catch (_: Exception) {
            null
        }
    }

    /** ADR-0123: live-session requestStatus heartbeat (not a non-GMS ping). */
    private val castHeartbeatHandler = Handler(Looper.getMainLooper())
    private var castHeartbeatRunnable: Runnable? = null
    private var castHeartbeatAwaitingResult = false
    private var castHeartbeatMissCount = 0

    @VisibleForTesting
    internal var castHeartbeatIntervalMs: Long = 12_000L

    @VisibleForTesting
    internal var castHeartbeatTimeoutMs: Long = 8_000L

    @VisibleForTesting
    internal var castHeartbeatWeakThreshold: Int = 2

    /** Registered MediaQueue.Callback for receiver queue change tracking. */
    private var mediaQueueCallback: MediaQueue.Callback? = null

    /** The receiver's MediaQueue (set after queueLoad). */
    private var castMediaQueue: MediaQueue? = null

    /** Registered RemoteMediaClient.Callback for queue status updates. */
    private var rmcCallback: RemoteMediaClient.Callback? = null

    /** SessionManagerListener handles suspend/resume lifecycle. */
    private val sessionManagerListener = object : SessionManagerListener<CastSession> {
        override fun onSessionSuspended(session: CastSession, reason: Int) {
            android.util.Log.w("ftpmusic-cast", "[SessionManager] onSessionSuspended: reason=$reason")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cast",
                "session suspended reason=$reason",
            )
            // Session suspended (network drop). Don't clear Cast state —
            // framework will auto-resume. PlayerHolder.isCasting stays true.
            // A suspension is NOT a manual disconnect: clear the stale flag so
            // a later remote=false cleanup can never be skipped by a leftover
            // disconnectingManually=true (phone-playback divergence, Bug C).
            disconnectingManually = false
            notificationProvider?.notifyChanged()
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            android.util.Log.w("ftpmusic-cast", "[SessionManager] onSessionResumed: wasSuspended=$wasSuspended")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cast",
                "session resumed wasSuspended=$wasSuspended",
            )
            sessionWasResumed = CastSessionResumePolicy.onSessionResumed()
            // Per Cast SDK docs: onSessionResumed fires when a session is resumed
            // after suspension OR after the application is restarted (process death).
            // The SDK is telling us a session is NOW active — restore Cast state
            // unconditionally. PlayerHolder.isCasting is false after process death
            // and must not block this (that was the chicken-and-egg deadlock).
            PlayerHolder.isCasting = true
            CastButtonState.isCasting.value = true
            val sessionDevice = session.castDevice
            val deviceName = sessionDevice?.friendlyName
            if (deviceName != null) {
                PlayerHolder.castDeviceName = deviceName
                CastButtonState.connectedDeviceName.value = deviceName
            }
            PlayerHolder.pendingCastVolume = null
            PlayerHolder.pendingCastVolumeTimestamp = 0L
            PlayerHolder.seedFromSessionVolume(session.volume)
            playbackProvider.republishAfterCastVolumeSeed()
            startCastHeartbeat()
            // Re-register both RemoteMediaClient and MediaQueue callbacks.
            // On resume, the receiver is the source of truth — sync remote→local.
            val rmc = session.remoteMediaClient
            if (rmc != null) {
                val oldRmc = rmcCallback
                rmcCallback = null
                oldRmc?.let {
                    try {
                        rmc.unregisterCallback(it)
                    } catch (_: Exception) {}
                }
                val newRmcCb = object : RemoteMediaClient.Callback() {
                    override fun onQueueStatusUpdated() {
                        val remoteIds = rmc.mediaQueue?.getItemIds()?.toList() ?: return
                        if (remoteIds.isNotEmpty()) {
                            syncReceiverPosition(rmc)
                        }
                    }
                }
                rmc.registerCallback(newRmcCb)
                rmcCallback = newRmcCb
                // Re-register MediaQueue.Callback
                val oldMq = mediaQueueCallback
                mediaQueueCallback = null
                oldMq?.let {
                    try {
                        castMediaQueue?.unregisterCallback(it)
                    } catch (_: Exception) {}
                }
                val mq = rmc.getMediaQueue()
                castMediaQueue = mq
                val newMqCb = object : MediaQueue.Callback() {
                    override fun itemsUpdatedAtIndexes(indexes: IntArray) {
                        syncReceiverPosition(rmc)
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
                mq.registerCallback(newMqCb)
                mediaQueueCallback = newMqCb
                // Sync current position from the receiver — queue stays local.
                if (rmc.mediaQueue?.itemCount ?: 0 > 0) {
                    syncReceiverPosition(rmc)
                }
            }
            // A resume can follow a cleanup that nulled the mirror (FIND-04):
            // re-wire it so the UI never blanks while isCasting=true.
            wireCastStateMirror()
            // Re-seat the primary player to CastPlayer (Bug C). media3 keeps
            // DeviceInfo remote across suspension (session non-null on both
            // sides), so onDeviceInfoChanged(remote=true) never fires on resume
            // — without this, PlayerHolder.player stays the local ExoPlayer from
            // the drop cleanup while isCasting=true: blue icon, but Play starts
            // the phone (observed 2026-08-27 Soundbar).
            attachCastPlayerToSession()
            notificationProvider?.notifyChanged()
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            android.util.Log.w("ftpmusic-cast", "[SessionManager] onSessionResumeFailed: error=$error")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cast",
                "session resume failed error=$error",
            )
            // Resume failed after suspension — fall back to local playback
            // to avoid being stuck in a broken Cast state.
            if (PlayerHolder.isCasting) {
                handler.post {
                    // M4: never kill an in-flight manual connect — its deferred
                    // route.select + timeout own the recovery. A resume-failure
                    // of the OLD session during a switch must not clear the
                    // connect attempt.
                    if (castConnectInFlight) return@post
                    clearCastConnectAttempt()
                    PlayerHolder.isCasting = false
                    PlayerHolder.castDeviceName = null
                    PlayerHolder.castVolume = 0f
                    PlayerHolder.castDeviceVolume = 0.5f
                    PlayerHolder.pendingCastVolume = null
                    PlayerHolder.pendingCastVolumeTimestamp = 0L
                    PlayerHolder.castDeviceMuted = false
                    CastButtonState.isCasting.value = false
                    CastButtonState.connectedDeviceName.value = null
                    CastButtonState.connectingDeviceName.value = null
                    sessionWasResumed = CastSessionResumePolicy.onSessionEnded()
                    // Restore slider intent — never blast to 1.0 after Cast mute.
                    exoPlayer?.volume = PlayerHolder.userVolume.coerceIn(0f, 1f)
                    switchToLocalPlayback()
                    notificationProvider?.notifyChanged()
                }
            }
        }

        override fun onSessionEnding(session: CastSession) {
            // Re-seat the session player to ExoPlayer SYNCHRONOUSLY, before
            // RemoteCastPlayer flushes its shrinking/empty timeline — the
            // MediaSession's PlayerWrapper crashes (checkState currentIndex <
            // windowCount) when the cast timeline shrinks mid-teardown
            // (crash observed 2026-08-21). CastPlayer.onDeviceInfoChanged
            // handles the rest of the cleanup.
            detachCastSessionFromMediaSession()
        }
        override fun onSessionStarting(session: CastSession) {
            // Queue load will happen in onDeviceInfoChanged(remote=true).
            // This is a safety net if that callback doesn't fire.
            castSessionStartingDeviceId = session.castDevice?.deviceId
            android.util.Log.d("ftpmusic-cast", "[SessionManager] onSessionStarting")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d("ftpmusic-cast", "session starting")
        }
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            android.util.Log.d("ftpmusic-cast", "[SessionManager] onSessionStarted: sessionId=$sessionId")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-cast",
                "session started sessionId=$sessionId",
            )
            castSessionStartingDeviceId = null
            // ADR-0124: user already aborted — reject late SDK success.
            if (CastButtonState.connectUserAborted) {
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[SessionManager] rejecting late onSessionStarted after user abort",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-cast",
                    "session started rejected user-abort sessionId=$sessionId",
                )
                endCurrentCastSession()
                return
            }
            // Supersede / retarget: reject late handshake for a device that is
            // no longer the active connect target (A still finishing after B tap).
            // Mark switch-pending so onSessionEnded of the rejected session does
            // not clearCastConnectAttempt() and kill the in-flight B connect.
            val targetId = castConnectTargetDeviceId
            val startedId = session.castDevice?.deviceId
            if (targetId != null && startedId != null && targetId != startedId) {
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[SessionManager] rejecting late onSessionStarted for $startedId (target=$targetId)",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-cast",
                    "session started rejected wrong-device started=$startedId target=$targetId",
                )
                castSwitchInProgress = true
                endCurrentCastSession()
                return
            }
            // A NEW session starts a fresh context — the previous resume flag is
            // stale. Without this reset, isReconnectingToExistingSession() stays
            // true forever after the first resume and every later session skips
            // the queue (re)load, leaving the phone-side timeline empty
            // (EDGE-03).
            sessionWasResumed = CastSessionResumePolicy.onSessionStarted()
            // Manual-connect success: cancel the connect timeout/in-flight lock so
            // the UI never hangs on "Connecting…" (Bug B).
            clearCastConnectAttempt()
            // Re-seat the MediaSession to CastPlayer (Bug C). onDeviceInfoChanged
            // (remote=true) usually fires right after, but attaching here closes
            // the window where a session is live yet the player is still local.
            attachCastPlayerToSession()
            // Ensure queue is loaded if onDeviceInfoChanged hasn't done it yet.
            // The receiver may already have a queue from a previous session.
            // NOTE: no queue-load is scheduled here — setupRemoteCastSession
            // (via onDeviceInfoChanged(remote=true) → setupRemoteCastSessionWithRetry)
            // is the canonical load with its own retry + reconnect guards. An
            // additional 300L post here caused a DOUBLE queueLoad ~200ms apart
            // (audible restart, L11); the PLAY_PAUSE idle self-heal remains the
            // fallback if remote=true is ever missed.
            // Resumed/new session → the receiver-state mirror must be active
            // even if onDeviceInfoChanged's setup is still retrying.
            wireCastStateMirror()
            PlayerHolder.seedFromSessionVolume(session.volume)
            playbackProvider.republishAfterCastVolumeSeed()
            startCastHeartbeat()
        }
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            android.util.Log.w("ftpmusic-cast", "[SessionManager] onSessionStartFailed: error=$error")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cast",
                "session start failed error=$error",
            )
            castSessionStartingDeviceId = null
            // A failed start definitively ends the connect attempt. NO isCasting
            // guard (M5): during a device switch isCasting is still true, and a
            // start-failure there must clean up instead of deferring to the 10s
            // timeout (which then leaves a stuck cast state).
            failCastConnect(
                deviceName = CastButtonState.connectingDeviceName.value ?: "device",
                message = "Cast connection failed (start error $error)",
            )
            CastButtonState.showDialog.value = false
        }
        override fun onSessionResuming(session: CastSession, sessionId: String) {
            android.util.Log.d("ftpmusic-cast", "[SessionManager] onSessionResuming: sessionId=$sessionId")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-cast",
                "session resuming sessionId=$sessionId",
            )
            // UI will show "Casting to [device]" while the session reconnects —
            // PlayerHolder.isCasting stays true, no UI flicker.
        }
        override fun onSessionEnded(session: CastSession, error: Int) {
            android.util.Log.w("ftpmusic-cast", "[SessionManager] onSessionEnded: error=$error")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w("ftpmusic-cast", "session ended error=$error")
            castSessionStartingDeviceId = null
            // Safety net (see onSessionEnding): never let the MediaSession
            // process a shrinking cast timeline.
            detachCastSessionFromMediaSession()
            // Edge-01 (2026-08-27 review): a device switch tears down the OLD
            // session BEFORE selecting the new route. That teardown reaches
            // here — clearing the connect attempt would kill the deferred
            // route.select(B) (its in-flight guard) and the reconnect retry
            // would silently re-select the OLD device. When a switch is
            // pending, keep the connect attempt alive and skip the retry.
            val switchPending = castSwitchInProgress
            if (!switchPending) {
                // A session end terminates any in-flight manual connect (Bug B).
                // Preserve connectUserAborted: cancel → endCurrentCastSession →
                // onSessionEnded must not wipe the abort flag before a late
                // onSessionStarted (ADR-0124).
                clearCastConnectAttempt(clearUserAbort = false)
                // Cache the device for the reconnect retry before it's gone.
                if (session.castDevice != null) castLastDevice = session.castDevice
            }
            // Session is gone — a future onSessionStarted is a FRESH session and
            // must re-load the queue (sticky-resume fix, EDGE-03).
            sessionWasResumed = CastSessionResumePolicy.onSessionEnded()
            // Clean up immediately — gen guard prevents cross-contamination with new sessions
            if (PlayerHolder.isCasting) {
                val endGen = ++castDisconnectGen
                handler.post {
                    if (endGen != castDisconnectGen) {
                        android.util.Log.w(
                            "ftpmusic-cast",
                            "[SessionManager] onSessionEnded: new session started, skipping cleanup",
                        )
                        return@post
                    }
                    if (switchPending) {
                        // The deferred route.select() in connectToCastDevice will
                        // establish the new session — never reconnect to the old
                        // device or force local playback here.
                        android.util.Log.w(
                            "ftpmusic-cast",
                            "[SessionManager] onSessionEnded: device switch pending — leaving connect to route.select",
                        )
                        return@post
                    }
                    // Transient errors only (2155 TIMEOUT, 2161 APP_NOT_RUNNING).
                    // Other ends (e.g. 2055) fall back to local immediately —
                    // reconnect thrash was observed against non-transient codes.
                    if (isTransientCastEndError(error) && attemptCastReconnect(endGen)) return@post
                    android.util.Log.w("ftpmusic-cast", "[SessionManager] onSessionEnded: forcing local playback")
                    PlayerHolder.isCasting = false
                    PlayerHolder.castDeviceName = null
                    PlayerHolder.castVolume = 0f
                    PlayerHolder.castDeviceVolume = 0.5f
                    PlayerHolder.pendingCastVolume = null
                    PlayerHolder.pendingCastVolumeTimestamp = 0L
                    PlayerHolder.castDeviceMuted = false
                    CastButtonState.isCasting.value = false
                    CastButtonState.connectedDeviceName.value = null
                    CastButtonState.connectingDeviceName.value = null
                    // Restore slider intent — never blast to 1.0 after Cast mute.
                    exoPlayer?.volume = PlayerHolder.userVolume.coerceIn(0f, 1f)
                    switchToLocalPlayback()
                    notificationProvider?.notifyChanged()
                }
            }
        }
    }

    /** Local ExoPlayer. Typed as [Player] — only the Player API is used on it
     *  (also keeps it mockable in unit tests). */
    private var exoPlayer: Player? = null
    private var exoPlayerCache: SimpleCache? = null
    internal val audioCache: SimpleCache? get() = exoPlayerCache

    /** Primary cast player (media3 CastPlayer wrapping ExoPlayer + RemoteCastPlayer).
     *  Typed as [Player] because only the Player API is used on it — also keeps it
     *  mockable in unit tests. */
    private var castPlayer: Player? = null

    /** media3 RemoteCastPlayer inside [castPlayer]. Its `isCastSessionAvailable()`
     *  decides whether CastPlayer commands actually route to the receiver: while
     *  false, CastPlayerImpl forwards setMediaItems to the LOCAL ExoPlayer
     *  (device-switch window, early onSessionStarted) and a "cast" queue load
     *  would silently land on the phone. Used by loadFullQueueToReceiver and
     *  ClearAndPlay to pick setMediaItems vs raw queueLoad. */
    private var remoteCastPlayer: androidx.media3.cast.RemoteCastPlayer? = null
    private var lastTrackId: String? = null
    private var playerErrorCount = 0

    /** Cross-track Source-error circuit (ADR-0111) — survives per-track reset. */
    private var sourceErrorCircuit = SourceErrorCircuitState()

    /**
     * N1-C: set when a burst of auto-skips paused playback. The next play command
     * resumes past the failed item instead of retrying it (index/position survive
     * [Player.pause]). Cleared on queue set, explicit item select, user seek and
     * verified play.
     */
    private var burstPaused = false

    /**
     * Set when auto-skip stops into IDLE (LAST_TRACK_STOP / remove-to-empty).
     * Continuous Play append while this is set seeks+resumes the first new item.
     * Cleared on user pause, verified play, Cast, or after resume.
     */
    @Volatile
    private var autoSkipLeftIdle = false

    /** N11-2: remembers the first REMOTE_MISSING album so the second collapses the run. */
    private val missingAlbumRun = MissingAlbumRun()

    /** N1-C/N2: aggregate of consecutive auto-skips for the bound and the terminal line. */
    private val autoSkipBurst = AutoSkipBurst()

    /** Bumped on each SKIP_NEXT / sticky last-track launch — stale coroutines abort on Main. */
    private var autoSkipGeneration = 0
    private var hasLoadedContinuation = false

    /** ADR-0087/0088: ensure Room→player restore runs once, as early as possible. */
    private val queueRestoreStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True while BT/cold restore is seating — onGetSession may wait briefly. */
    @Volatile
    private var queueRestoreInFlight: Boolean = false

    private val queueRestoreLatch = java.util.concurrent.CountDownLatch(1)

    /** CP-14: keeps a STATE_ENDED retry that arrives while a load is in flight. */
    private val continuousPlayRetry = ContinuousPlayRetry()

    /** Serializes fast-forward seeks so overlapping seeks can't interleave with a transition. */
    private val seekCoalescer = SeekCoalescer()

    /** Apply a (coalesced) seek to the current track — no clamp (end-of-track skip is intentional). */
    private fun performSeek(player: androidx.media3.common.Player, fraction: Float) {
        val dur = player.duration
        if (dur > 0) {
            val ms = (dur * fraction).toLong()
            if (player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
                player.seekTo(ms)
            }
        }
    }
    private var disconnectingManually = false

    @Volatile private var castProxyStarted = false

    @Volatile private var castDisconnectGen = 0

    /** Reconnect retry: attempts remaining within the 10s window after a session
     *  ends with a transient error. Reset on successful connect / manual disconnect. */
    @Volatile private var castReconnectAttempts = 0

    /** Device the retry loop re-selects when the session died transiently. */
    @Volatile private var castLastDevice: com.google.android.gms.cast.CastDevice? = null

    /** Last Cast deviceId that owned a remote session — used to force queue reload on A→B. */
    @Volatile private var castSessionDeviceId: String? = null

    /** True while a manual connect (route.select) is awaiting session establishment.
     *  Serializes connect requests so a double-tap can't start two teardowns. */
    @Volatile private var castConnectInFlight = false

    /** Absolute deadline (System.currentTimeMillis) of the active connect attempt; 0 = none.
     *  Guards the "Connecting…" hang when route.select() is a no-op (GMS SessionManager
     *  still owns a desynced/phantom session — observed 2026-08-27 Soundbar). */
    @Volatile private var castConnectDeadlineMs = 0L

    /** How long a manual connect may take before it is failed and reset. */
    @VisibleForTesting
    internal val castConnectTimeoutMs = 10_000L

    /** True while a connect/switch is tearing down the OLD session before
     *  selecting the NEW route. In that window, onSessionEnded of the old
     *  session must NOT clear the connect attempt, cache the old device for
     *  reconnect, or run the reconnect retry — the deferred route.select()
     *  establishes the new session (Edge-01, 2026-08-27 review). */
    @Volatile private var castSwitchInProgress = false

    /** deviceId of the device the active manual connect is targeting. The
     *  connect timeout aborts only when NO CONNECTED session exists on this
     *  target — a surviving session on another device (failed switch, GMS
     *  endCurrentSession no-op) must not suppress the timeout (M5). */
    @Volatile private var castConnectTargetDeviceId: String? = null

    /** deviceId while Cast SDK reports onSessionStarting — used so the connect
     *  timeout does not fire mid-handshake (timeout then session-started race). */
    @Volatile private var castSessionStartingDeviceId: String? = null

    /** Monotonic token for the active connect attempt. Captured by the
     *  deferred 800ms route.select and compared at execution: a cancelled or
     *  superseded attempt's select is invalidated by bumping the token — the
     *  deadline-capture equivalent for the deferred select (M7). */
    @Volatile private var castConnectSeq = 0

    /** True when Last.fm scrobble threshold met for current track (ADR-0128). */
    @Volatile private var hasMetScrobbleThreshold = false

    /** Accumulated heard playtime while [Player.isPlaying] (pause-aware). */
    @Volatile private var accumulatedHeardMs = 0L

    /** Wall clock of last poll tick while playing; 0 when paused. */
    @Volatile private var lastPollWallMs = 0L

    @Volatile private var lastTrackedPositionMs = 0L

    /** Prevents double insert when both transition and STATE_ENDED fire (ADR-0047). */
    @Volatile private var lastScrobbledTrackId: String? = null

    /** True once startForeground succeeded — lets onStartCommand retry it. */
    @Volatile private var foregroundStarted = false

    /** Live-instance id from [MediaServiceStartRequest.nextServiceEpoch]. */
    @Volatile private var serviceEpoch: Long = 0L

    /** ADR-0119: warm A2DP adds while service alive (complements manifest receiver). */
    private var btWarmAudioDeviceMonitor: BtWarmAudioDeviceMonitor? = null
    private var eqOutputMonitor: EqualizerOutputMonitor? = null

    /** Last real media notification from Media3's provider callback — used to
     *  re-assert foreground in [onStartCommand] without flashing the
     *  placeholder ("Ready to play") over the actual track. */
    @Volatile private var lastForegroundNotification: android.app.Notification? = null

    /**
     * Minimal pre-init notification that satisfies the 5s startForeground
     * deadline while MediaService.onCreate still runs its heavy setup. The real
     * media notification replaces it once playback state is available.
     */
    @VisibleForTesting
    internal fun buildPlaceholderNotification(context: android.content.Context): android.app.Notification =
        android.app.Notification.Builder(context, PlaybackNotificationProvider.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("ftpmusic")
            .setContentText("Ready to play")
            .setPriority(android.app.Notification.PRIORITY_LOW)
            .build()
    private val handler = Handler(Looper.getMainLooper())

    /** ADR-0148 V4: diagnostics-only muted-play detector (not positionPoller). */
    private val playSuppressionWatch = PlaySuppressionWatch(
        schedule = { delayMs, token, runnable -> handler.postDelayed(runnable, token, delayMs) },
        cancelScheduled = { token -> handler.removeCallbacksAndMessages(token) },
    )

    // ADR-0122: fire-and-forget jobs must not kill the process on throw.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
                android.util.Log.e("ftpmusic", "[MediaService] scope failed: ${t.message}", t)
            },
    )

    /** Process-lifetime best-effort persistence scope. NEVER cancelled in
     *  onDestroy: teardown persistence (playback state + queue) drains here so
     *  the Room writes never park the main thread while the system idle-stops
     *  the service (09-07 freeze wedge). */
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal var notificationProvider: PlaybackNotificationProvider? = null // accessible for state-triggered updates

    /** Service-owned sleep timer job. Owned here (not the ViewModel) so the
     *  pause fires even after a recents-swipe (service survives onTaskRemoved)
     *  and is re-armed from persisted state after process death. */
    private var sleepTimerJob: Job? = null

    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var audioFocusRequest: AudioFocusRequest? = null

    /** Max retries for remote-session setup when remoteMediaClient is momentarily null. */
    @Suppress("ktlint:standard:property-naming", "VariableNaming")
    private val MAX_CAST_SETUP_RETRIES = 5

    private val playerListener: Player.Listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // Bug-A guard: never let MediaSessionImpl observe CastPlayer's empty
            // timeline. PlayerWrapper.createPositionInfo crashes with
            // checkState(currentIndex < windowCount) when RemoteCastPlayer flushes
            // an empty timeline during session teardown while the MediaSession is
            // still attached (process deaths 2026-08-24/08-27). This listener is
            // registered on CastPlayer BEFORE MediaSession's own listener (both go
            // through CastPlayerImpl's ListenerSet in registration order), so
            // re-seating the MediaSession here preempts the crash dispatch.
            if (shouldDetachEmptyTimeline(
                    unwrapSessionPlayer(mediaSession.player),
                    castPlayer,
                    castPlayer?.mediaItemCount ?: 0,
                    hasLiveCastSession(),
                )
            ) {
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[CastPlayer] empty timeline with no session while attached — detaching MediaSession from CastPlayer",
                )
                detachCastSessionFromMediaSession()
            }
            // ADR-0132: Auto/Media3 may seat items without Dual — adopt on playlist change.
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                val p = PlayerHolder.player
                if (p != null && !PlayerHolder.isCasting) {
                    maybeAdoptExternalTimeline(p)
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val p = PlayerHolder.player
            playSuppressionWatch.onPlayerSnapshot(
                playWhenReady = playWhenReady,
                isPlaying = p?.isPlaying == true,
                playbackState = p?.playbackState ?: Player.STATE_IDLE,
                casting = PlayerHolder.isCasting,
            )
            // V4: media-notif / System UI Play → USER_REQUEST (not handlePlaybackControl).
            if (playWhenReady &&
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST &&
                !PlayerHolder.isCasting
            ) {
                armPlaySuppressionWatch("user_play")
            }
            // User pause must not be overridden by a later CP append after auto-skip stop.
            if (!playWhenReady &&
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
            ) {
                autoSkipLeftIdle = false
            }
            // Headset unplug. Hold even if the A2DP-removed callback is late, so a
            // later focus gain cannot start the phone speaker. Do not trust
            // isBluetoothA2dpOn here: it stays true after the car is gone.
            if (!playWhenReady &&
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY &&
                !PlayerHolder.isCasting
            ) {
                A2dpSpeakerHold.hold()
            }
            if (playWhenReady && A2dpSpeakerHold.held && !PlayerHolder.isCasting) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-bt",
                    "result=speaker_resume_blocked via=focus",
                )
                BtResumeEvents.record("speaker_resume_blocked", "via=focus")
                PlayerHolder.player?.pause()
            }
            // Exo pauses itself on focus loss / headset unplug. Party session
            // must CAS the same pause or the heartbeat resumes playback.
            onPartyExternalPause(playWhenReady, reason)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            android.util.Log.d(
                "ftpmusic-playback",
                "[DEBUG-aud] isPlaying=$isPlaying player=${PlayerHolder.player} casting=${PlayerHolder.isCasting}",
            )
            val p = PlayerHolder.player
            playSuppressionWatch.onPlayerSnapshot(
                playWhenReady = p?.playWhenReady == true,
                isPlaying = isPlaying,
                playbackState = p?.playbackState ?: Player.STATE_IDLE,
                casting = PlayerHolder.isCasting,
            )
            notificationProvider?.notifyChanged()
            if (isPlaying) {
                autoSkipLeftIdle = false
                handler.post(positionPoller)
                val currentId = lastTrackId
                if (currentId != null) {
                    val meta = PlayerHolder.player?.currentMediaItem?.mediaMetadata
                    val extras = meta?.extras
                    scope.launch {
                        scrobbleService.nowPlaying(
                            currentId,
                            meta?.title?.toString(),
                            meta?.artist?.toString(),
                            extras?.getString("albumId"),
                            extras?.getString("artistId"),
                            // QueueManager stores duration as milliseconds.
                            ((extras?.getLong("duration") ?: 0L) / 1000L).toInt().takeIf { it > 0 },
                            meta?.artworkUri?.lastPathSegment,
                        )
                    }
                }
            } else {
                handler.removeCallbacks(positionPoller)
                // Cast disconnect: stop() fires isPlaying=false while handoff is
                // armed — do not let pause save persist CastPlayer window index.
                if (!CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)) {
                    saveQueueState(src = "pause")
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                // ADR-0095: do not wipe sticky error during auto-skip settle
                PlayerHolder.clearPlaybackErrorIfSettled()
            }
            if (playbackState == Player.STATE_ENDED) {
                val trackId = lastTrackId ?: return
                if (hasMetScrobbleThreshold) {
                    scrobbleTrackIfNeeded(
                        trackId,
                        PlayerHolder.player?.currentMediaItem?.mediaMetadata,
                    )
                }
                // Empty journal / offline miss left hasLoadedContinuation false —
                // retry Continuous Play when the last item truly ends (ADR-0053).
                // ADR-0095: pre-gate on Dual while casting (CastPlayer may be empty).
                val p = PlayerHolder.player ?: return
                val casting = PlayerHolder.isCasting
                val (gateIndex, gateCount) = ContinuousPlayGate.resolveTimeline(
                    isCasting = casting,
                    playerIndex = p.currentMediaItemIndex,
                    playerCount = p.mediaItemCount,
                    dualIndex = playbackManager.currentQueueIndex(),
                    dualCount = playbackManager.dualQueueSize,
                )
                if (ContinuousPlayGate.shouldLoadContinuation(
                        isCasting = casting,
                        currentIndex = gateIndex,
                        mediaItemCount = gateCount,
                        hasLoadedContinuation = false,
                        continuousPlayEnabled = playbackManager.continuousPlayEnabled,
                        sessionAutoplayEnabled = playbackManager.sessionAutoplayEnabled,
                        isAutoplayFlags = playbackManager.isAutoplayFlags(),
                    )
                ) {
                    maybeLoadContinuousPlay(
                        player = p,
                        previousTrackId = trackId,
                        mediaId = trackId,
                        forceRetry = true,
                    )
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // N11-2 / N1: capture the marker BEFORE the ADR-0095 block consumes it.
            // The transition emitted by an auto-skip is not a successful transition:
            // it must not clear the album run, the burst aggregate or burstPaused.
            val wasErrorSkip = PlayerHolder.playbackErrorAutoSkipInFlight
            // ADR-0138: playhead advance changes Up Next bands even without Dual mutate.
            handler.post { notifyAutoQueueBrowseChildren() }
            // CastPlayer handles Cast track loading automatically via RemoteCastPlayer
            // Capture previous track metadata NOW — currentMediaItem is still the old track at this point
            val previousMeta = PlayerHolder.player?.currentMediaItem?.mediaMetadata
            // Scrobble previous track when Last.fm threshold met (ADR-0128).
            // No AUTO shortcut under threshold — pause-aware accumulated heard time.
            val previousTrackId = lastTrackId
            val newMediaId = mediaItem?.mediaId
            if (!newMediaId.isNullOrBlank()) {
                lastTrackId = newMediaId
            }
            playerErrorCount = 0 // Reset error counter on new track
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                // A new queue is a fresh session: no album run, no burst, no pause.
                resetPlaybackErrorTrackers(src = "queue-set")
            } else if (!wasErrorSkip) {
                // Natural / user transition: the previous error run ended.
                missingAlbumRun.clear()
                if (autoSkipBurst.count > 0) {
                    autoSkipBurst.drainSummary()?.let {
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                            "ftpmusic-playback",
                            it,
                        )
                    }
                }
                burstPaused = false
            }
            // ADR-0095: keep sticky banner across error auto-skip transition.
            // Do NOT clear playbackErrorAutoSkipInFlight here — Media3 fires
            // onMediaItemTransition before onPositionDiscontinuity(SEEK /
            // SEEK_ADJUSTMENT). Clearing early let the discontinuity guard see
            // flag=false and reset the circuit as a false "user-seek".
            if (!PlayerHolder.playbackErrorAutoSkipInFlight) {
                PlayerHolder.clearPlaybackErrorIfSettled()
            }
            if (previousTrackId != null &&
                hasMetScrobbleThreshold &&
                shouldScrobbleAfterListen(accumulatedHeardMs)
            ) {
                scrobbleTrackIfNeeded(previousTrackId, previousMeta)
            }
            // Replaying the same track after a scrobble — allow another completion event.
            if (mediaItem?.mediaId != null && mediaItem.mediaId == lastScrobbledTrackId) {
                lastScrobbledTrackId = null
            }
            hasMetScrobbleThreshold = false
            accumulatedHeardMs = 0L
            lastPollWallMs = 0L
            lastTrackedPositionMs = 0L

            // Persist queue + enqueue upcoming tracks for download (local-first:
            // every track after the current one is progressively cached, next 3
            // urgent — see ADR-0022 §6 / F7).
            // Only touch ExoPlayer's queue during local playback — CastPlayer items are transient
            if (!PlayerHolder.isCasting) {
                val player = PlayerHolder.player
                if (player != null && player.mediaItemCount > 0) {
                    // TransferCallback seats the receiver window on Exo. That
                    // window index is not Dual, so skip the warm pass until
                    // restore expands the queue.
                    if (CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)) {
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-download",
                            "enqueue-pass skip src=transition handoff=1 " +
                                "idx=${player.currentMediaItemIndex} count=${player.mediaItemCount}",
                        )
                    } else {
                        val (tracks, urls) = playbackManager.buildQueueStateFromDual()
                        if (tracks.isNotEmpty()) {
                            val idx = player.currentMediaItemIndex.coerceIn(0, tracks.lastIndex)
                            playbackManager.enqueuePlayQueue(tracks, urls, idx, src = "transition")
                        }
                    }
                }
            }

            if (mediaItem != null && !mediaItem.mediaId.isNullOrBlank()) {
                val metadata = mediaItem.mediaMetadata
                val player = PlayerHolder.player
                val logIdx = transitionLogIndex(
                    player,
                    mediaItem.mediaId,
                    entryId = mediaItem.queueEntryId(),
                )
                val logCount = if (PlayerHolder.isCasting) {
                    PlayerHolder.exoPlayer?.mediaItemCount ?: player?.mediaItemCount
                } else {
                    player?.mediaItemCount
                }
                android.util.Log.w(
                    "ftpmusic",
                    "[MediaService] onMediaItemTransition: title=${metadata.title} artist=${metadata.artist} album=${metadata.albumTitle} idx=$logIdx count=$logCount",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-playback",
                    "transition id=${mediaItem.mediaId} reason=$reason idx=$logIdx count=$logCount",
                )
                // Party Class C: natural AUTO must CAS-advance session entryId so a
                // later queue delta cannot JumpTo the finished track.
                // While casting prefer receiver currentItemId → Dual (entryId), not
                // mediaId-first transitionLogIndex (duplicate Play Next poison).
                if (partyHostCommander.isPartyActive()) {
                    val dualIds = playbackManager.currentQueueMediaIdList()
                    val idx = if (PlayerHolder.isCasting) {
                        val exo = PlayerHolder.exoPlayer
                        val itemId = castCtx?.sessionManager?.currentCastSession
                            ?.remoteMediaClient?.mediaStatus?.currentItemId
                        val receiverMapped = if (exo != null && itemId != null) {
                            mapReceiverItemToDualIndex(exo, itemId)
                        } else {
                            null
                        }
                        partyAutoAdvanceIndexCasting(
                            receiverMappedIndex = receiverMapped,
                            transitionEntryId = mediaItem.queueEntryId(),
                            dualIndexForEntryId = { eid -> playbackManager.indexOfQueueEntry(eid) },
                            mediaIdMappedIndex = logIdx,
                            playerWindowIndex = player?.currentMediaItemIndex,
                        )
                    } else {
                        partyAutoAdvanceDualIndex(logIdx, player?.currentMediaItemIndex)
                    }
                    partyHostCommander.onLocalAutoAdvance(dualIds, idx, reason)
                }
                val uriId = mediaItem.localConfiguration?.uri?.toString()?.let { streamUrlTrackId(it) }
                if (uriId != null && uriId != mediaItem.mediaId) {
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playback",
                        "identity mismatch mediaId=${mediaItem.mediaId} uriId=$uriId",
                    )
                }
                if (playbackManager.isUrlSwapInProgress) {
                    // URL-only swap — don't reset position or metadata, just update track index
                    // idx is read from Player directly by PlaybackState.fromPlayer
                } else {
                    hasLoadedContinuation = false
                }
                // Loudness leveling: always re-apply (resets untagged sticky gain)
                ReplayGainUtil.applyPlaybackVolume(
                    exo = exoPlayer,
                    userVolume = PlayerHolder.userVolume,
                    item = mediaItem,
                    levelingOn = PlayerHolder.loudnessLevelingEnabled,
                    casting = PlayerHolder.isCasting,
                    allowLocalFill = PlayerHolder.loudnessOfflineLufsEnabled,
                )

                // DownloadManager caches tracks on play-queue enqueue — no proxy involved in local playback
                android.util.Log.d(
                    "ftpmusic-playback",
                    "[DEBUG-aud] mediaItem.uri=${mediaItem.localConfiguration?.uri} player=${PlayerHolder.player}",
                )

                // Continuous play: journal-based smart track selection (ADR-0053).
                // Sole local end-extend path (ADR-0074): vestigial QueueAutoLoader removed —
                // Dual/playAll already holds the full local queue; Cast loads Dual-only via
                // ensureExoMatchesDual / loadFullQueueToReceiver.
                if (player != null) {
                    maybeLoadContinuousPlay(
                        player = player,
                        previousTrackId = previousTrackId,
                        mediaId = mediaItem.mediaId,
                    )
                }
            } else {
                // Suppress clear during transient null transitions (e.g., Cast setup).
                // Real queue-empty is handled via saveQueueState + player state elsewhere.
                android.util.Log.d("ftpmusic", "[MediaService] onMediaItemTransition: null item suppressed")
            }
            // Cast EMPTY / blank mediaId: do not persist idx from CastPlayer window
            // (ADR-0111 storm guard). Real queue empty handled elsewhere.
            val persistOk = mediaItem != null && !mediaItem.mediaId.isNullOrBlank()
            if (persistOk) {
                // Cast: receiver handles auto-advance with full queue loaded.
                // Local-first: persist queue to DB immediately, sync to server async
                saveQueueState(src = "transition")
            }
            // ADR-0121: reload Room reactions for shade/lock thumbs when UI dead.
            // ADR-0132: clear reaction buttons immediately on radio so stale like/dislike
            // from the previous track cannot hit the shade during async load.
            val transitionTrackId = mediaItem?.mediaId
            val transitionIsRadio = mediaItem != null && (
                AutoBrowseIds.isRadioMediaId(transitionTrackId.orEmpty()) ||
                    mediaItem.mediaMetadata.extras?.getString("type") == "radio"
                )
            if (!transitionTrackId.isNullOrBlank()) {
                reactionController.clear()
                if (transitionIsRadio) {
                    handler.post {
                        mediaSessionCallback.refreshReactionSurfaces(
                            mediaSession,
                            CurrentTrackReactionController.Snapshot(
                                trackId = transitionTrackId,
                                isStarred = false,
                                isDisliked = false,
                            ),
                        )
                        // Clear stale thumbs in PlaybackState extras (notif falls back to these).
                        val cur = playbackProvider.playbackState.value
                        playbackProvider.updateExtraState(
                            isStarred = false,
                            sleepTimerEndMs = cur.sleepTimerEndMs,
                            downloadedTrackIds = cur.downloadedTrackIds,
                            isDisliked = false,
                            trackRating = 0,
                        )
                        notificationProvider?.notifyChanged()
                    }
                } else {
                    scope.launch {
                        try {
                            reactionController.load(transitionTrackId)
                        } catch (e: Exception) {
                            android.util.Log.w(
                                "ftpmusic",
                                "[MediaService] reaction load failed: ${e.message}",
                            )
                        }
                    }
                }
            }
            // Rebuild the QS/notification metadata on EVERY track change, including
            // gapless auto-advance (onIsPlayingChanged doesn't fire there, so the
            // notification previously froze on the old track). Deferred via
            // handler.post: onMediaItemTransition fires while currentMediaItem
            // still points at the old track, and buildNotification re-derives
            // fresh state from the player — both need the transition to settle.
            // Guarded on mediaItem != null to avoid flashing the placeholder
            // during Cast's transient null transitions.
            if (mediaItem != null) {
                handler.post { notificationProvider?.notifyChanged() }
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            // D3: was Logcat-silent; needed to classify the 18:52:56 position jump.
            // Consume lastTransportAction on SEEK so Share can attribute jumps.
            val seekReason =
                reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            val intent = when {
                seekReason && PlayerHolder.pipelineFlushSeekInFlight -> {
                    PlayerHolder.lastTransportAction = null
                    "PIPELINE_FLUSH"
                }
                seekReason ->
                    PlayerHolder.lastTransportAction.also { PlayerHolder.lastTransportAction = null }
                else -> null
            }
            val intentSuffix = intent?.let { " intent=$it" }.orEmpty()
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-playback",
                "positionDiscontinuity reason=$reason " +
                    "oldIdx=${oldPosition.mediaItemIndex} oldPos=${oldPosition.positionMs} " +
                    "newIdx=${newPosition.mediaItemIndex} newPos=${newPosition.positionMs}" +
                    intentSuffix,
            )
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                // N1: the reset was meant for *user* seeks, but every programmatic
                // seek (including our own error auto-skip) shares the reason. The
                // error path sets [PlayerHolder.playbackErrorAutoSkipInFlight]
                // before it seeks. Flag must survive transition (cleared here, not
                // in onMediaItemTransition) and SEEK_ADJUSTMENT must not reset the
                // circuit after SEEK already cleared the flag — Media3 often emits
                // SEEK then SEEK_ADJUSTMENT for seekToNextMediaItem. In-app seeks
                // reset explicitly in [handlePlaybackControl] SEEK_TO; external
                // controller seeks via MediaSessionCallback -> [onUserSeekIntent].
                if (PlayerHolder.pipelineFlushSeekInFlight) {
                    PlayerHolder.pipelineFlushSeekInFlight = false
                } else if (PlayerHolder.playbackErrorAutoSkipInFlight) {
                    PlayerHolder.playbackErrorAutoSkipInFlight = false
                } else if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    resetPlaybackErrorTrackers(src = "user-seek")
                }
            }
            // Position is read from Player directly by MediaSessionPlaybackProvider.
            // The seek coalescer treats a discontinuity as the settle point: apply
            // the next coalesced seek (if any) so rapid fast-forwards serialize.
            val next = seekCoalescer.onSettled()
            if (next != null) {
                val p = PlayerHolder.player ?: return
                performSeek(p, next)
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            // Repeat mode is read from Player directly by MediaSessionPlaybackProvider
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            // Shuffle mode is read from Player directly by MediaSessionPlaybackProvider
        }

        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
            val isRemote = deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
            android.util.Log.w("ftpmusic-cast", "[CastPlayer] onDeviceInfoChanged: remote=$isRemote")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w("ftpmusic-cast", "remote=$isRemote")
            if (isRemote) {
                // ADR-0124: user aborted connect — do not promote casting from a
                // late route.select() handshake.
                if (CastButtonState.connectUserAborted) {
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[CastPlayer] rejecting remote=true after user abort",
                    )
                    endCurrentCastSession()
                    return
                }
                val remoteTargetId = castConnectTargetDeviceId
                val remoteStartedId = castCtx?.sessionManager?.currentCastSession?.castDevice?.deviceId
                if (remoteTargetId != null && remoteStartedId != null && remoteTargetId != remoteStartedId) {
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[CastPlayer] rejecting remote=true for $remoteStartedId (target=$remoteTargetId)",
                    )
                    castSwitchInProgress = true
                    endCurrentCastSession()
                    return
                }
                // Successful (re)connect — stop the reconnect retry loop and cache the device.
                castReconnectAttempts = 0
                val sessionDevice = castCtx?.sessionManager?.currentCastSession?.castDevice
                sessionDevice?.let { castLastDevice = it }
                // DeviceId change (soundbar → Mini): force full queue reload.
                noteCastDeviceForQueuePolicy(sessionDevice?.deviceId)
                // Skip phantom remote=true — authenticated by session existence, not UI state.
                // After process death, connectingDeviceName/connectedDeviceName are reset to
                // null, but the Cast SDK may auto-reconnect (ReconnectionService). In that
                // case currentCastSession is non-null and the event is REAL, not phantom.
                // Derive the device name from the session when UI state was wiped.
                if (CastButtonState.connectingDeviceName.value == null &&
                    CastButtonState.connectedDeviceName.value == null &&
                    sessionDevice == null
                ) {
                    android.util.Log.w("ftpmusic-cast", "[CastPlayer] Ignoring phantom remote=true (no session)")
                    return
                }
                // A REAL remote session is here — invalidate any pending disconnect
                // cleanup (stale onDeviceInfoChanged(remote=false) from a device switch).
                // NOTE: the gen bump happens AFTER the phantom check, so a phantom event
                // can no longer cancel a legitimate pending cleanup.
                castDisconnectGen++
                // Manual-connect success (Bug B): a real remote session means the
                // connect completed — release the in-flight lock + timeout so the
                // UI never hangs on "Connecting…".
                clearCastConnectAttempt()
                // A genuine remote session is NOT a manual disconnect — clear the
                // stale flag so a later remote=false cleanup is never skipped
                // (Bug C phone-playback divergence).
                disconnectingManually = false
                // Promote connecting device name to connected when session establishes.
                // Fall back to the actual session device (auto-reconnect after process death).
                val deviceName = CastButtonState.connectingDeviceName.value
                    ?: CastButtonState.connectedDeviceName.value
                    ?: sessionDevice?.friendlyName
                    ?: "Cast Device"
                if (CastButtonState.connectingDeviceName.value != null) {
                    CastButtonState.connectedDeviceName.value = deviceName
                }
                CastButtonState.connectingDeviceName.value = null
                CastButtonState.showDialog.value = false
                PlayerHolder.isCasting = true
                PlayerHolder.castDeviceName = deviceName
                CastButtonState.isCasting.value = true
                autoSkipLeftIdle = false
                // Cast tier 3: start LAN proxy so the receiver can stream cached audio from the phone
                if (castPreferences.castFromPhone) {
                    // LAN proxy: the Cast receiver streams cached files from the
                    // phone — explicit user opt-in (castFromPhone setting).
                    playbackProxy.start(listenOnAllInterfaces = true)
                    castProxyStarted = true
                }
                // ExoPlayer muted during Cast — Cast receiver provides audio
                exoPlayer?.volume = 0f
                // Switch primary player to CastPlayer for remote control
                attachCastPlayerToSession()
                // CastPlayer may still be in STATE_IDLE after switching to remote.
                // Force prepare so play/pause commands work during Cast.
                handler.postDelayed({ castPlayer?.prepare() }, 200L)
                // Load full queue to receiver + register receiver callbacks, retrying
                // when the session's remoteMediaClient is momentarily unavailable.
                setupRemoteCastSessionWithRetry()
                notificationProvider?.notifyChanged()
            } else {
                // Snap Dual seat BEFORE tearing down MediaQueue / RMC — after
                // unregister the customData entryId hint and approx position are gone.
                if (!disconnectingManually && castDisconnectSnapshot == null) {
                    captureCastDisconnectSnapshot(armManual = false)
                }
                // Bug-A guard: detach the MediaSession from CastPlayer
                // SYNCHRONOUSLY. The deferred cleanup below runs 300ms later,
                // by which time RemoteCastPlayer has already flushed its
                // shrinking/empty timeline — crashing MediaSessionImpl's
                // PlayerWrapper if still attached (process deaths 08-24/08-27).
                // Guarded on a live session so a device-switch A→B (session B
                // already connected) keeps CastPlayer attached for B's setup.
                if (unwrapSessionPlayer(mediaSession.player) === castPlayer && !hasLiveCastSession()) {
                    detachCastSessionFromMediaSession()
                }
                // Unregister Cast receiver callbacks
                mediaQueueCallback?.let { cb ->
                    try {
                        castMediaQueue?.unregisterCallback(cb)
                    } catch (_: Exception) {}
                }
                mediaQueueCallback = null
                castMediaQueue = null
                rmcCallback?.let { cb ->
                    try {
                        castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                            ?.unregisterCallback(cb)
                    } catch (_: Exception) {}
                }
                rmcCallback = null
                // Handle asynchronously — CastPlayer may still be transitioning
                val disconnectGen = ++castDisconnectGen
                handler.postDelayed({
                    // If a new Cast session started while this cleanup was pending,
                    // skip entirely — the new session's setup already handles state.
                    // Prevents stale cleanup from overwriting PlayerHolder/Player
                    // during a device switch (e.g., A→B within 300ms).
                    if (disconnectGen != castDisconnectGen) return@postDelayed

                    // Edge-02 (2026-08-27 review): during an in-flight connect/
                    // switch the old session's remote=false cleanup must NOT run a
                    // full local teardown in the gap before the new session
                    // establishes — the deferred route.select(B) owns the state.
                    if (castConnectInFlight) {
                        android.util.Log.w(
                            "ftpmusic-cast",
                            "[CastPlayer] remote=false during in-flight connect — skipping deferred cleanup",
                        )
                        return@postDelayed
                    }

                    if (castProxyStarted) {
                        playbackProxy.stop()
                        castProxyStarted = false
                    }
                    clearCastMirror()
                    if (disconnectingManually) {
                        disconnectingManually = false
                        notificationProvider?.notifyChanged()
                        return@postDelayed
                    }
                    // Prefer pre-teardown Dual snapshot (captureCastDisconnectSnapshot).
                    // Do not re-sample CastPlayer window index / currentPosition=0.
                    val snap = castDisconnectSnapshot
                    if (snap != null && castDisconnectSaveJob == null) {
                        castDisconnectSaveJob = persistenceScope.launch {
                            try {
                                persistenceManager.savePositionOnly(snap.dualIndex, snap.positionMs)
                            } catch (_: Exception) {}
                        }
                    }
                    PlayerHolder.isCasting = false
                    PlayerHolder.castDeviceName = null
                    PlayerHolder.castVolume = 0f
                    PlayerHolder.castDeviceVolume = 0.5f
                    PlayerHolder.pendingCastVolume = null
                    PlayerHolder.pendingCastVolumeTimestamp = 0L
                    PlayerHolder.castDeviceMuted = false
                    CastButtonState.isCasting.value = false
                    CastButtonState.connectedDeviceName.value = null
                    CastButtonState.connectingDeviceName.value = null
                    // Restore slider intent — never blast to 1.0 after Cast mute.
                    exoPlayer?.volume = PlayerHolder.userVolume.coerceIn(0f, 1f)
                    // Sole restore path: switchToLocalPlayback → applySwitchToLocalRestore
                    switchToLocalPlayback()
                    notificationProvider?.notifyChanged()
                }, 300L) // wait for CastPlayer internal transition
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            val ep = exoPlayer
            val failedId = ep?.currentMediaItem?.mediaId
            val fromIdx = ep?.currentMediaItemIndex ?: -1
            val itemCount = ep?.mediaItemCount ?: 0
            val albumId = ep?.currentMediaItem?.albumIdExtra()
            val httpCode = playbackErrorHttpCode(error)
            val causeName = error.cause?.javaClass?.simpleName
            val causeMessage = error.cause?.message ?: error.message
            // Cached-jump gate matches OfflineAwareHttpDataSource: offline, no OS
            // net, unreachable, OR cellular LOCAL_ONLY. Server ping alone is not
            // enough — LOCAL_ONLY still blocks upstream opens.
            val mediaNetworkAllowed = !isBtPlaybackNetworkBlocked()
            android.util.Log.e("MediaService", "Playback error: ${error.message}", error)
            // N11-1: the export must be able to tell a deleted track (HTTP 404 /
            // REMOTE_MISSING) from a dead network or a corrupt local span.
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.e(
                "ftpmusic-playback",
                "player error trackId=${failedId ?: "-"} idx=$fromIdx " +
                    "code=${error.errorCode} name=${error.errorCodeName} " +
                    "http=${httpCode ?: "-"} cause=${causeName ?: "-"} " +
                    "msg=${error.message?.take(120) ?: "-"}",
                error,
            )
            PlayerHolder.setPlaybackError(error.message?.take(160) ?: "Playback failed")
            // Edge 40: recovery must not require STATE_IDLE — an error arriving
            // while the player is mid-transition (buffering) previously skipped
            // ALL recovery and left the player stuck in the error state. The
            // playerError null-check alone identifies a genuine failure.
            if (ep == null || ep.playerError == null) return
            playerErrorCount++
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val baseAction = decideErrorSkipAction(playerErrorCount, failedId, fromIdx, itemCount)
            // Provisional, file-free classification. 2008/3003/4003 also consult
            // the local span, but those are re-classified on IO below; for the
            // common 404/network codes this already decides which counter owns
            // the run.
            val provisionalKind =
                classifySourceError(
                    error.errorCode,
                    httpCode,
                    causeName,
                    CacheSpanState.NONE,
                    causeMessage,
                )
            val remoteMissing = provisionalKind == SourceErrorKind.REMOTE_MISSING
            val advancing =
                mediaNetworkAllowed && baseAction == ErrorSkipAction.SKIP_NEXT && !remoteMissing
            val circuitTripped = if (remoteMissing) {
                // N11-2: a missing item is not a systemic failure. Album runs are
                // bounded by [missingAlbumRun]; track-level removals by the
                // [autoSkipBurst] threshold.
                false
            } else {
                val (nextCircuit, tripped) = sourceErrorCircuit.onSourceError(
                    nowMs,
                    windowMs = if (advancing) AUTO_SKIP_BURST_WINDOW_MS else SOURCE_ERROR_CIRCUIT_WINDOW_MS,
                    threshold = if (advancing) AUTO_SKIP_BURST_THRESHOLD else SOURCE_ERROR_CIRCUIT_THRESHOLD,
                )
                sourceErrorCircuit = nextCircuit
                tripped
            }
            val skipAction = chooseErrorSkipAction(baseAction, circuitTripped, advancing)
            when (skipAction) {
                ErrorSkipAction.SKIP_NEXT -> handleSkipNext(
                    ep = ep,
                    error = error,
                    failedId = failedId,
                    albumId = albumId,
                    fromIdx = fromIdx,
                    itemCount = itemCount,
                    httpCode = httpCode,
                    causeName = causeName,
                    causeMessage = causeMessage,
                    reachable = mediaNetworkAllowed,
                    nowMs = nowMs,
                )

                ErrorSkipAction.LAST_TRACK_STOP -> handleLastTrackStop(
                    ep = ep,
                    error = error,
                    failedId = failedId,
                    fromIdx = fromIdx,
                    itemCount = itemCount,
                    httpCode = httpCode,
                    nowMs = nowMs,
                )

                ErrorSkipAction.RETRY_LIMIT_STOP -> {
                    android.util.Log.e("ftpmusic", "[MediaService] Too many errors ($playerErrorCount) — stopping")
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.e(
                        "ftpmusic-playback",
                        "autoSkip action=RETRY_LIMIT_STOP trackId=$failedId errorCount=$playerErrorCount",
                    )
                    playerErrorCount = 0
                    resetPlaybackErrorTrackers(src = "retry-limit-stop", resetCircuit = false)
                    ep.stop()
                }

                ErrorSkipAction.CIRCUIT_STOP -> {
                    android.util.Log.e(
                        "ftpmusic",
                        "[MediaService] Source-error circuit tripped — stopping (errors=${sourceErrorCircuit.consecutiveErrors})",
                    )
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playback",
                        "autoSkip action=CIRCUIT_STOP errors=${sourceErrorCircuit.consecutiveErrors} " +
                            "trackId=$failedId reachable=$mediaNetworkAllowed",
                    )
                    playerErrorCount = 0
                    // Clear sticky circuit so the next play session can seek/skip again
                    // instead of immediately re-tripping inside the window (ADR-0112).
                    resetPlaybackErrorTrackers(src = "circuit-stop")
                    // Sticky banner already set via setPlaybackError — do not wipe more cache.
                    ep.stop()
                }

                ErrorSkipAction.PAUSE_BURST -> pauseAfterBurst(ep, fromIdx, provisionalKind, failedId)

                ErrorSkipAction.RADIO_IGNORE -> {
                    // Radio streams — no cached file, no queue position to advance.
                    // Leave the player as-is; the radio listener owns its lifecycle.
                    android.util.Log.w("ftpmusic", "[MediaService] Radio stream error — not retrying")
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playback",
                        "autoSkip action=RADIO_IGNORE trackId=$failedId errorCount=$playerErrorCount",
                    )
                    playerErrorCount = 0
                }
            }
        }
    }

    /** N11-2: album identity for the queue's media items (written by QueueManager). */
    private fun MediaItem.albumIdExtra(): String? =
        mediaMetadata.extras?.getString("albumId")?.takeIf { it.isNotBlank() }

    /** N11-1: the only place the HTTP status is available is the data-source cause. */
    private fun playbackErrorHttpCode(error: PlaybackException): Int? {
        var cause: Throwable? = error.cause
        var depth = 0
        while (cause != null && depth < 4) {
            if (cause is HttpDataSource.InvalidResponseCodeException) return cause.responseCode
            cause = cause.cause
            depth++
        }
        return null
    }

    /**
     * N11-2 / N1-C: the auto-skip path. Classification, span probe, eviction and
     * the cached-index scan run off main; only the seek/prepare returns to main.
     */
    private fun handleSkipNext(
        ep: Player,
        error: PlaybackException,
        failedId: String?,
        albumId: String?,
        fromIdx: Int,
        itemCount: Int,
        httpCode: Int?,
        causeName: String?,
        causeMessage: String?,
        reachable: Boolean,
        nowMs: Long,
    ) {
        PlayerHolder.playbackErrorAutoSkipInFlight = true
        val skipGen = ++autoSkipGeneration
        // Player access is main-thread bound; sample the ids once before leaving.
        val mediaIds = if (!reachable) {
            (0 until itemCount).map { i ->
                runCatching { ep.getMediaItemAt(i).mediaId }.getOrNull()
            }
        } else {
            emptyList()
        }
        scope.launch {
            val span = withContext(Dispatchers.IO) {
                if (failedId.isNullOrEmpty()) {
                    CacheSpanState.NONE
                } else {
                    runCatching { cacheService.spanState(failedId) }.getOrDefault(CacheSpanState.NONE)
                }
            }
            val kind = classifySourceError(
                error.errorCode,
                httpCode,
                causeName,
                span,
                causeMessage,
            )
            // N11-2: only a demonstrably local fault may evict. A remote 404 that
            // happened to have a stale pointer must not destroy a usable span.
            val evicted = if (kind == SourceErrorKind.LOCAL_FAULT && !failedId.isNullOrEmpty()) {
                try {
                    cacheService.removeCached(failedId)
                    1
                } catch (_: Exception) {
                    0
                }
            } else {
                0
            }
            val cachedIdx = if (!reachable) {
                findNextCachedIndex(
                    fromIndex = fromIdx,
                    mediaItemCount = itemCount,
                    mediaIdAt = { i -> mediaIds.getOrNull(i) },
                    isCached = { id ->
                        runCatching { cacheService.hasPlayableSpan(id) }.getOrDefault(false)
                    },
                )
            } else {
                null
            }
            val hasFailedCt = if (!failedId.isNullOrEmpty()) {
                StickyUnplayableRegistry.contains(failedId) ||
                    runCatching { downloadManager.isStickyCt(failedId) }.getOrDefault(false)
            } else {
                false
            }
            withContext(Dispatchers.Main) {
                if (skipGen != autoSkipGeneration) {
                    android.util.Log.w(
                        "ftpmusic",
                        "[MediaService] Auto-skip aborted — superseded gen=$skipGen current=$autoSkipGeneration",
                    )
                    PlayerHolder.playbackErrorAutoSkipInFlight = false
                    return@withContext
                }
                val stillOnFailed =
                    failedId.isNullOrEmpty() || ep.currentMediaItem?.mediaId == failedId
                if (!stillOnFailed) {
                    android.util.Log.w(
                        "ftpmusic",
                        "[MediaService] Auto-skip aborted — item changed past $failedId",
                    )
                    PlayerHolder.playbackErrorAutoSkipInFlight = false
                    return@withContext
                }
                // Sticky corpse (failed_ct / live sticky) — REMOVE before kind switch so
                // NETWORK/UNKNOWN live errors on already-poison tracks still excise.
                val sticky = isStickyUnplayable(error.errorCode, span, hasFailedCt)
                if (sticky && !PlayerHolder.isCasting) {
                    applyRemoveTerminal(
                        ep = ep,
                        failedId = failedId,
                        fromIdx = fromIdx,
                        itemCount = itemCount,
                        httpCode = httpCode,
                        nowMs = nowMs,
                        errorCode = error.errorCode,
                    )
                    return@withContext
                }
                if (!reachable) {
                    applyUnreachableSkip(ep, failedId, fromIdx, cachedIdx)
                    return@withContext
                }
                if (kind == SourceErrorKind.REMOTE_MISSING) {
                    applyRemoteMissingSkip(
                        ep = ep,
                        failedId = failedId,
                        albumId = albumId,
                        fromIdx = fromIdx,
                        itemCount = itemCount,
                        httpCode = httpCode,
                        nowMs = nowMs,
                        errorCode = error.errorCode,
                        span = span,
                        hasFailedCt = hasFailedCt,
                    )
                    return@withContext
                }
                autoSkipBurst.record(
                    index = fromIdx,
                    nowMs = nowMs,
                    skipped = 1,
                    evictedDelta = evicted,
                    disruptiveEntry = true,
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-playback",
                    "autoSkip action=SKIP_NEXT trackId=$failedId idx=$fromIdx count=$itemCount " +
                        "errorCount=$playerErrorCount reachable=true kind=$kind " +
                        "span=$span evicted=${evicted > 0}",
                )
                if (autoSkipBurst.atThreshold()) {
                    pauseAfterBurst(ep, fromIdx, kind, failedId)
                    return@withContext
                }
                ep.seekToNextMediaItem()
                resumeAfterSkip(ep)
            }
        }
    }

    /**
     * Last queue index failed: sticky + local → REMOVE_TERMINAL (empty → stop);
     * Cast / non-sticky → stop and arm [autoSkipLeftIdle] for CP append resume.
     */
    private fun handleLastTrackStop(
        ep: Player,
        error: PlaybackException,
        failedId: String?,
        fromIdx: Int,
        itemCount: Int,
        httpCode: Int?,
        nowMs: Long,
    ) {
        PlayerHolder.playbackErrorAutoSkipInFlight = true
        val skipGen = ++autoSkipGeneration
        scope.launch {
            val span = withContext(Dispatchers.IO) {
                if (failedId.isNullOrEmpty()) {
                    CacheSpanState.NONE
                } else {
                    runCatching { cacheService.spanState(failedId) }.getOrDefault(CacheSpanState.NONE)
                }
            }
            val hasFailedCt = if (!failedId.isNullOrEmpty()) {
                StickyUnplayableRegistry.contains(failedId) ||
                    runCatching { downloadManager.isStickyCt(failedId) }.getOrDefault(false)
            } else {
                false
            }
            withContext(Dispatchers.Main) {
                if (skipGen != autoSkipGeneration) {
                    PlayerHolder.playbackErrorAutoSkipInFlight = false
                    return@withContext
                }
                val sticky = isStickyUnplayable(error.errorCode, span, hasFailedCt)
                if (sticky && !PlayerHolder.isCasting) {
                    applyRemoveTerminal(
                        ep = ep,
                        failedId = failedId,
                        fromIdx = fromIdx,
                        itemCount = itemCount,
                        httpCode = httpCode,
                        nowMs = nowMs,
                        errorCode = error.errorCode,
                    )
                    return@withContext
                }
                playerErrorCount = 0
                resetPlaybackErrorTrackers(src = "last-track-stop", resetCircuit = false)
                PlayerHolder.playbackErrorAutoSkipInFlight = false
                // CP may have appended during sticky IO — jump to first new instead of stop.
                when (decideNonStickyLastFinish(ep.mediaItemCount, itemCount)) {
                    NonStickyLastFinish.SEEK_FIRST_NEW -> {
                        android.util.Log.w(
                            "ftpmusic",
                            "[MediaService] Last track failed — CP already appended; seek first new idx=$itemCount",
                        )
                        DiagnosticLog.w(
                            "ftpmusic-playback",
                            "autoSkip action=LAST_TRACK_STOP trackId=$failedId errorCount=0 " +
                                "sticky=$sticky casting=${PlayerHolder.isCasting} finish=SEEK_FIRST_NEW " +
                                "seekIdx=$itemCount liveCount=${ep.mediaItemCount}",
                        )
                        ep.seekTo(itemCount, 0L)
                        resumeAfterSkip(ep)
                    }
                    NonStickyLastFinish.STOP_IDLE -> {
                        android.util.Log.w(
                            "ftpmusic",
                            "[MediaService] Last track failed — stopping sticky=$sticky casting=${PlayerHolder.isCasting}",
                        )
                        DiagnosticLog.w(
                            "ftpmusic-playback",
                            "autoSkip action=LAST_TRACK_STOP trackId=$failedId errorCount=0 " +
                                "sticky=$sticky casting=${PlayerHolder.isCasting} finish=STOP_IDLE",
                        )
                        autoSkipLeftIdle = true
                        ep.stop()
                    }
                }
            }
        }
    }

    /**
     * N8: server unreachable → jump to the next fully cached item, or stop when
     * nothing ahead is playable offline. Runs on main; the span scan already ran
     * on IO. Cached jumps that reach this path (typically provisional
     * REMOTE_MISSING decode/parse with a real span, which bypasses the 3/15s
     * stuck circuit) count as disruptive and pause at 8/120s. Unreachable
     * UNKNOWN/NETWORK/file-not-found still trip CIRCUIT_STOP at 3 by design.
     */
    private fun applyUnreachableSkip(ep: Player, failedId: String?, fromIdx: Int, cachedIdx: Int?) {
        if (cachedIdx != null) {
            android.util.Log.w(
                "ftpmusic",
                "[MediaService] Server unreachable — skip to cached idx=$cachedIdx past $failedId",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-playback",
                "autoSkip action=CACHED_JUMP trackId=$failedId fromIdx=$fromIdx toIdx=$cachedIdx " +
                    "errorCount=$playerErrorCount reachable=false",
            )
            val nowMs = android.os.SystemClock.elapsedRealtime()
            if (recordUnreachableCachedJump(autoSkipBurst, fromIdx, cachedIdx, nowMs)) {
                pauseAfterBurst(ep, fromIdx, SourceErrorKind.NETWORK, failedId)
                return
            }
            ep.seekTo(cachedIdx, 0L)
            resumeAfterSkip(ep)
            return
        }
        android.util.Log.w(
            "ftpmusic",
            "[MediaService] Server unreachable — no cached track ahead; stopping after $failedId",
        )
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-playback",
            "autoSkip action=STOP_NO_CACHED trackId=$failedId idx=$fromIdx " +
                "errorCount=$playerErrorCount reachable=false",
        )
        playerErrorCount = 0
        PlayerHolder.playbackErrorAutoSkipInFlight = false
        resetPlaybackErrorTrackers(src = "stop-no-cached", resetCircuit = false)
        ep.stop()
    }

    /**
     * N11-2 short-circuit: the first same-album REMOTE_MISSING takes one item;
     * the second (30 s / ≤2 positions) jumps the whole consecutive album run in
     * a single seek. N11-3 verification then runs in the background.
     *
     * Sticky CT / parse-unsupported with no playable span: [REMOVE_TERMINAL]
     * excises the Dual+Exo item (no seekToNext — Media3 advances on remove-current).
     * Cast stays seek-only in v1.
     */
    private fun applyRemoteMissingSkip(
        ep: Player,
        failedId: String?,
        albumId: String?,
        fromIdx: Int,
        itemCount: Int,
        httpCode: Int?,
        nowMs: Long,
        errorCode: Int,
        span: CacheSpanState,
        hasFailedCt: Boolean,
    ) {
        val sticky = isStickyUnplayable(errorCode, span, hasFailedCt)
        if (sticky && !PlayerHolder.isCasting) {
            applyRemoveTerminal(
                ep = ep,
                failedId = failedId,
                fromIdx = fromIdx,
                itemCount = itemCount,
                httpCode = httpCode,
                nowMs = nowMs,
                errorCode = errorCode,
            )
            return
        }
        val albumRunTripped = missingAlbumRun.onRemoteMissing(albumId, fromIdx, nowMs)
        if (albumRunTripped && albumId != null) {
            // Re-read the count on the current (main) thread: itemCount was sampled
            // before the IO hop and the timeline may have changed. Each access is
            // guarded so a shrinking queue cannot throw on the media3 looper.
            val liveCount = ep.mediaItemCount
            val albums = ArrayList<String?>(liveCount)
            for (i in 0 until liveCount) {
                albums.add(runCatching { ep.getMediaItemAt(i).albumIdExtra() }.getOrNull())
            }
            val toIdx = findNextAlbumIndex(albums, fromIdx)
            DiagnosticLog.w(
                "ftpmusic-playback",
                "autoSkip action=SKIP_MISSING_ALBUM albumId=$albumId trackId=$failedId " +
                    "fromIdx=$fromIdx toIdx=${if (toIdx >= liveCount) "end" else toIdx.toString()} " +
                    "n=${(toIdx - fromIdx).coerceAtLeast(1)} after=2 http=${httpCode ?: "-"}",
            )
            autoSkipBurst.record(
                index = fromIdx,
                nowMs = nowMs,
                skipped = (toIdx - fromIdx).coerceAtLeast(1),
                disruptiveEntry = false,
            )
            if (toIdx >= liveCount) {
                // The run reaches the end of the queue: stop rather than seek past it.
                playerErrorCount = 0
                PlayerHolder.playbackErrorAutoSkipInFlight = false
                resetPlaybackErrorTrackers(src = "album-end", resetCircuit = false)
                ep.stop()
            } else {
                ep.seekTo(toIdx, 0L)
                resumeAfterSkip(ep)
            }
            // N11-3: only on the confirmed second failure, never on the first.
            if (::albumReconciler.isInitialized) {
                scope.launch {
                    albumReconciler.reconcileAfterConfirmedMissing(albumId)
                }
            }
            return
        }
        autoSkipBurst.record(
            index = fromIdx,
            nowMs = nowMs,
            skipped = 1,
            evictedDelta = 0,
            disruptiveEntry = true,
        )
        DiagnosticLog.w(
            "ftpmusic-playback",
            "autoSkip action=SKIP_MISSING trackId=$failedId albumId=${albumId ?: "-"} " +
                "idx=$fromIdx count=$itemCount errorCount=$playerErrorCount " +
                "http=${httpCode ?: "-"} reachable=true",
        )
        if (autoSkipBurst.atThreshold()) {
            pauseAfterBurst(ep, fromIdx, SourceErrorKind.REMOTE_MISSING, failedId)
            return
        }
        ep.seekToNextMediaItem()
        resumeAfterSkip(ep)
    }

    /**
     * Excise a sticky-unplayable current (or Dual-matched) item. Media3 advances
     * on remove-current — do **not** also [Player.seekToNextMediaItem].
     */
    private fun applyRemoveTerminal(
        ep: Player,
        failedId: String?,
        fromIdx: Int,
        itemCount: Int,
        httpCode: Int?,
        nowMs: Long,
        errorCode: Int,
    ) {
        autoSkipBurst.record(
            index = fromIdx,
            nowMs = nowMs,
            skipped = 1,
            evictedDelta = 0,
            disruptiveEntry = true,
        )
        if (!failedId.isNullOrEmpty()) {
            StickyUnplayableRegistry.mark(failedId)
            scope.launch {
                runCatching { downloadManager.markFailedCt(failedId, reason = "playback_error_$errorCode") }
            }
        }
        // H2: Party fence blocks Dual remove — CAS path may no-op; skip native
        // REMOVE_TERMINAL so sticky corpses are not trapped under partyBlocksNative.
        if (playbackManager.blocksNativeQueueMutation()) {
            DiagnosticLog.w(
                "ftpmusic-playback",
                "autoSkip action=REMOVE_TERMINAL_SKIP_PARTY trackId=${failedId ?: "-"} " +
                    "idx=$fromIdx count=$itemCount errorCode=$errorCode",
            )
            if (autoSkipBurst.atThreshold()) {
                pauseAfterBurst(ep, fromIdx, SourceErrorKind.REMOTE_MISSING, failedId)
                return
            }
            if (fromIdx < itemCount - 1) {
                ep.seekToNextMediaItem()
                resumeAfterSkip(ep)
            } else {
                ep.pause()
                PlayerHolder.playbackErrorAutoSkipInFlight = false
            }
            return
        }
        val dualIds = playbackManager.currentQueueMediaIdList()
        val removeIdx = when {
            !failedId.isNullOrEmpty() -> dualIds.indexOf(failedId).takeIf { it >= 0 }
                ?: fromIdx.takeIf { it in dualIds.indices }
            fromIdx in dualIds.indices -> fromIdx
            else -> null
        }
        DiagnosticLog.w(
            "ftpmusic-playback",
            "autoSkip action=REMOVE_TERMINAL trackId=${failedId ?: "-"} " +
                "idx=${removeIdx ?: fromIdx} count=$itemCount errorCount=$playerErrorCount " +
                "http=${httpCode ?: "-"} errorCode=$errorCode wroteFailedCt=${!failedId.isNullOrEmpty()} " +
                "advancedBy=remove casting=false",
        )
        if (removeIdx == null) {
            if (autoSkipBurst.atThreshold()) {
                pauseAfterBurst(ep, fromIdx, SourceErrorKind.REMOTE_MISSING, failedId)
                return
            }
            ep.seekToNextMediaItem()
            resumeAfterSkip(ep)
            return
        }
        val removingCurrent = ep.currentMediaItemIndex == removeIdx ||
            (!failedId.isNullOrEmpty() && ep.currentMediaItem?.mediaId == failedId)
        // itemCount is the error-time sample; last-index sticky prefers CP over previous.
        val wasLastIndex = removeIdx == itemCount - 1
        playbackManager.removeFromQueue(removeIdx)
        if (ep.mediaItemCount == 0) {
            playerErrorCount = 0
            PlayerHolder.playbackErrorAutoSkipInFlight = false
            resetPlaybackErrorTrackers(src = "remove-terminal-empty", resetCircuit = false)
            autoSkipLeftIdle = true
            ep.stop()
            return
        }
        if (autoSkipBurst.atThreshold()) {
            pauseAfterBurst(ep, ep.currentMediaItemIndex.coerceAtLeast(0), SourceErrorKind.REMOTE_MISSING, failedId)
            return
        }
        if (removingCurrent) {
            when (
                decideStickyRemoveCurrentFinish(
                    wasLastIndex = wasLastIndex,
                    liveCountAfterRemove = ep.mediaItemCount,
                    removeIdx = removeIdx,
                )
            ) {
                StickyRemoveCurrentFinish.RESUME_MID -> resumeAfterSkip(ep)
                StickyRemoveCurrentFinish.SEEK_FIRST_NEW -> {
                    DiagnosticLog.w(
                        "ftpmusic-playback",
                        "autoSkip action=REMOVE_TERMINAL_LAST finish=SEEK_FIRST_NEW " +
                            "seekIdx=$removeIdx liveCount=${ep.mediaItemCount}",
                    )
                    ep.seekTo(removeIdx, 0L)
                    resumeAfterSkip(ep)
                }
                StickyRemoveCurrentFinish.STOP_IDLE -> {
                    DiagnosticLog.w(
                        "ftpmusic-playback",
                        "autoSkip action=REMOVE_TERMINAL_LAST finish=STOP_IDLE " +
                            "removeIdx=$removeIdx liveCount=${ep.mediaItemCount}",
                    )
                    playerErrorCount = 0
                    PlayerHolder.playbackErrorAutoSkipInFlight = false
                    autoSkipLeftIdle = true
                    ep.stop()
                }
            }
        } else {
            ep.seekToNextMediaItem()
            resumeAfterSkip(ep)
        }
    }

    /** N1-C: pause (not stop) so index/position survive; the next play resumes past it. */
    private fun pauseAfterBurst(ep: Player, fromIdx: Int, kind: SourceErrorKind, failedId: String?) {
        // The bound that can fire is `disruptive >= threshold`; album-run
        // collapses stay non-disruptive (inflate `count` only). Offline cached
        // jumps are disruptive. The circuit path pauses on the tripping error
        // before it is recorded, so take the larger of the two.
        val burstDisruptive = autoSkipBurst.disruptive
        val n = maxOf(burstDisruptive, sourceErrorCircuit.consecutiveErrors)
        autoSkipBurst.drainSummary()?.let {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w("ftpmusic-playback", it)
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "circuit clear src=burst",
        )
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-playback",
            "autoSkip action=PAUSE_BURST n=$n disruptive=$burstDisruptive " +
                "trackId=$failedId fromIdx=$fromIdx kind=$kind " +
                "reachable=${ReachabilityStateHolder.isReachable.value}",
        )
        playerErrorCount = 0
        sourceErrorCircuit = sourceErrorCircuit.onSuccessfulPlay()
        missingAlbumRun.clear()
        burstPaused = true
        PlayerHolder.playbackErrorAutoSkipInFlight = false
        PlayerHolder.setPlaybackError("$n tracks failed to play — tap play to resume")
        ep.pause()
    }

    /** Shared tail of every successful skip: seeking does not resume by itself. */
    private fun resumeAfterSkip(ep: Player) {
        // with playWhenReady=false (audio-focus loss, pause-before-error) the
        // player would sit in STATE_IDLE forever — Now Playing / QuickSettings
        // show "stopped". media3's internal error-advance policy would have
        // prepared + played, which the old retry loop suppressed.
        autoSkipLeftIdle = false
        ep.playWhenReady = true
        ep.prepare()
    }

    /**
     * After Continuous Play appends while auto-skip left the player IDLE (last-track
     * stop / remove-to-empty), seek to the first new item and resume. No-op when
     * casting or flag already cleared. User pause clears [autoSkipLeftIdle] in
     * [onPlayWhenReadyChanged] — do not gate on [Player.playWhenReady] here:
     * Media3 [Player.stop] leaves it true after a playing → stop idle path (ADR-0164).
     *
     * @param firstNewIndex first appended media index after eviction (from
     *   [PlaybackManager.appendToContext]), or -1 if nothing was appended.
     */
    @VisibleForTesting
    internal fun maybeResumeAfterAutoSkipIdle(
        player: Player?,
        firstNewIndex: Int,
        casting: Boolean = PlayerHolder.isCasting,
    ) {
        if (!autoSkipLeftIdle || casting || player == null) return
        val count = player.mediaItemCount
        if (count <= 0 || firstNewIndex < 0 || firstNewIndex >= count) {
            autoSkipLeftIdle = false
            return
        }
        DiagnosticLog.d(
            "ftpmusic-playback",
            "continuous-play resume-after-auto-skip-idle seekIdx=$firstNewIndex count=$count",
        )
        player.seekTo(firstNewIndex, 0L)
        resumeAfterSkip(player)
    }

    /**
     * Clears every tracker that bounds an error run. [resetCircuit] is false for
     * terminal stops (the run ended, but it is not a user/verified-play reset).
     */
    private fun resetPlaybackErrorTrackers(src: String, resetCircuit: Boolean = true) {
        val hadRun = sourceErrorCircuit.consecutiveErrors > 0 ||
            autoSkipBurst.count > 0 ||
            burstPaused ||
            missingAlbumRun.peekAlbumId() != null
        if (resetCircuit) {
            sourceErrorCircuit = sourceErrorCircuit.onUserSeek()
        }
        missingAlbumRun.clear()
        autoSkipBurst.drainSummary()?.let {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w("ftpmusic-playback", it)
        }
        burstPaused = false
        if (hadRun && resetCircuit) {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-playback",
                "circuit clear src=$src",
            )
        }
    }

    /** Scrobble once per track completion; shared by transition + STATE_ENDED (ADR-0047). */
    private fun scrobbleTrackIfNeeded(trackId: String, meta: androidx.media3.common.MediaMetadata?) {
        if (trackId == lastScrobbledTrackId) return
        val extras = meta?.extras
        val computed = computeScrobbleListenedSeconds(
            trackId = trackId,
            durationMs = extras?.getLong("duration") ?: 0L,
            accumulatedHeardMs = accumulatedHeardMs,
        ) ?: return
        val (durationSec, listenedSec) = computed
        lastScrobbledTrackId = trackId
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "scrobble track=$trackId secs=$listenedSec heardMs=$accumulatedHeardMs",
        )
        scope.launch {
            scrobbleService.scrobble(
                trackId,
                meta?.title?.toString(),
                meta?.artist?.toString(),
                extras?.getString("albumId"),
                extras?.getString("artistId"),
                durationSec.takeIf { it > 0 },
                meta?.artworkUri?.lastPathSegment,
                extras?.getString("genre"),
                listenedSeconds = listenedSec,
                albumName = meta?.albumTitle?.toString(),
            )
        }
    }

    private val positionPoller = object : Runnable {
        private var pollCount = 0
        override fun run() {
            // CastPlayer handles Cast progress and auto-advance internally via RemoteCastPlayer
            val player = PlayerHolder.player ?: run {
                handler.postDelayed(this, 500L)
                return
            }
            if (player.isPlaying) {
                // Accumulate content-heard time (Last.fm pause-aware): wall delta
                // × playback speed. Seek does not inflate (no position jumps).
                val nowWall = android.os.SystemClock.elapsedRealtime()
                if (lastPollWallMs > 0L) {
                    val delta = (nowWall - lastPollWallMs).coerceIn(0L, 1_000L)
                    val speed = player.playbackParameters.speed.coerceIn(0.25f, 3f)
                    accumulatedHeardMs += (delta * speed).toLong()
                }
                lastPollWallMs = nowWall
                lastTrackedPositionMs = player.currentPosition
                if (player.playerError == null &&
                    lastTrackedPositionMs >= SOURCE_ERROR_CIRCUIT_SUCCESS_PLAY_MS &&
                    (
                        sourceErrorCircuit.consecutiveErrors > 0 ||
                            autoSkipBurst.count > 0 ||
                            missingAlbumRun.peekAlbumId() != null ||
                            burstPaused
                        )
                ) {
                    resetPlaybackErrorTrackers(src = "verified-play")
                }
                if (!hasMetScrobbleThreshold &&
                    hasMetScrobbleThreshold(player.duration, accumulatedHeardMs)
                ) {
                    hasMetScrobbleThreshold = true
                }
                pollCount++
                // Sender-driven advance (timer path, <=800ms tail cut): check every
                // poll (200ms) so the 800ms window is never missed. The cheap
                // duration/position guards in preloadNextIfNeeded make this free
                // until the last second of the track. The event path
                // (onStatusUpdated IDLE+FINISHED) is the zero-cut primary.
                if (PlayerHolder.isCasting) {
                    preloadNextIfNeeded(player.currentPosition, player.duration)
                }
                if (pollCount % 25 == 0) {
                    // Cast: map receiver currentItemId → Dual/Exo index + approx
                    // stream position. Never persist CastPlayer's window index
                    // (HITL 2026-12-05: window idx 3 poisoned Room beside 46-row Dual).
                    val target = castPositionPollPersistTarget(player)
                    if (target != null) {
                        val (idx, pos) = target
                        scope.launch {
                            persistenceManager.savePositionOnly(idx, pos)
                        }
                    }
                }
            } else {
                // Pause — stop wall accumulation without clearing heard total.
                lastPollWallMs = 0L
            }
            handler.postDelayed(this, 200L)
        }
    }

    override fun onCreate() {
        try {
            // The placeholder notification targets ftpmusic_playback — the
            // channel MUST exist before the first startForeground or the system
            // rejects it ("Bad notification", kills the process on fresh
            // install). Create it first; the provider's init is idempotent.
            PlaybackNotificationProvider.ensureChannel(this)
            // PlaybackManager marks foreground starts before calling
            // startForegroundService. Promote before heavy player/Cast setup to
            // satisfy the five-second deadline. Plain app initialization stays
            // background and does not show an idle playback notification.
            serviceEpoch = MediaServiceStartRequest.nextServiceEpoch()
            val warmStart = MediaServiceStartRequest.backgroundWarmStart
            if (shouldPromotePlaybackOnCreate(
                    foregroundRequested = MediaServiceStartRequest.foregroundRequested,
                    btAutoplayRequested = MediaServiceStartRequest.btAutoplayRequested,
                    backgroundWarmStart = warmStart,
                )
            ) {
                try {
                    startForeground(
                        PlaybackNotificationProvider.NOTIFICATION_ID,
                        buildPlaceholderNotification(this),
                    )
                    foregroundStarted = true
                    MediaServiceStartRequest.markForegroundAsserted()
                } finally {
                    MediaServiceStartRequest.foregroundRequested = false
                }
            }
            MediaServiceStartRequest.backgroundWarmStart = false

            // Restore credentials AFTER super.onCreate() — Hilt injects @Inject
            // fields inside super.onCreate(), so touching them before it throws
            // UninitializedPropertyAccessException (previously swallowed here,
            // making this restore path a silent no-op).
            super.onCreate()
            // Sticky NP error: auto-clear after window even without STATE_READY (ADR-0095).
            PlayerHolder.stickyClearScheduler = { delayMs, action ->
                handler.postDelayed(action, delayMs)
            }
            PlayerHolder.onPlaybackErrorCleared = {
                playbackProvider.clearPlaybackError()
            }
            try {
                serverConfigStore.initialize(force = true)
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-network", "[MediaService] config restore failed: ${e.message}")
            }
            android.util.Log.w("ftpmusic", "[MediaService] super.onCreate OK, building ExoPlayer...")

            // Unified SimpleCache (DI singleton) — same directory CacheService uses,
            // shared with DownloadManager and the Cast proxy. Size is user-configurable
            // via the AdjustableCacheEvictor (Settings → Audio cache size).
            val simpleCache = unifiedAudioCache
            exoPlayerCache = simpleCache
            // Streaming auto-cache: the write sink is ENABLED so every track played is
            // persisted to SimpleCache as it streams (Rolling Cache design). The
            // DownloadManager handles the tracks AHEAD of the current one (priority 0);
            // CacheDataSink writes the CURRENT track in parallel with playback. The two
            // never target the same track simultaneously (DownloadManager starts at
            // currentIndex+1), so CacheService.importIntoCache's removeResource() cannot
            // destroy spans while CacheDataSink is writing them. 1MB fragments give
            // fine-grained LRU eviction granularity for Opus tracks (3-5MB each).
            val cacheDataSourceFactory = CacheDataSource.Factory()
                .setCache(simpleCache)
                .setUpstreamDataSourceFactory(
                    OfflineAwareHttpDataSourceFactory(offlineModeManager),
                )
                .setCacheWriteDataSinkFactory(
                    CacheDataSink.Factory().setCache(simpleCache).setFragmentSize(1024L * 1024L),
                )
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .setCacheKeyFactory { dataSpec -> streamCacheKey(dataSpec.uri.toString()) }

            @OptIn(UnstableApi::class)
            val eqProcessor = EqualizerAudioProcessor()
            val gainProcessor =
                com.lucasdss.ftpmusic.app.playback.loudness.LoudnessGainAudioProcessor()
            val limiterProcessor =
                com.lucasdss.ftpmusic.app.playback.loudness.SoftLimiterAudioProcessor()
            EqualizerController.attach(eqProcessor, this)
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.attach(
                gainProcessor,
                limiterProcessor,
            )
            // Gain can still become active without a leveling session. EQ and
            // the limiter stay chain-armed, so mid-song EQ toggles do not seek.
            val pipelineFlush = flush@{
                if (PlayerHolder.isCasting) return@flush
                val exo = PlayerHolder.exoPlayer ?: return@flush
                PlayerHolder.pipelineFlushSeekInFlight = true
                try {
                    exo.seekTo(exo.currentPosition)
                } catch (_: Exception) {
                    PlayerHolder.pipelineFlushSeekInFlight = false
                }
                handler.postDelayed({ PlayerHolder.pipelineFlushSeekInFlight = false }, 500L)
            }
            EqualizerController.requestPipelineFlush = pipelineFlush
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.requestPipelineFlush =
                pipelineFlush
            if (eqOutputMonitor == null) {
                eqOutputMonitor = EqualizerOutputMonitor(this, audioManager).also { it.start() }
            } else {
                eqOutputMonitor?.refresh()
            }
            val renderersFactory = object : DefaultRenderersFactory(this) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): androidx.media3.exoplayer.audio.AudioSink {
                    // EQ/gain/limiter are PCM_16BIT-only — never enable float output here
                    // or onConfigure throws UnhandledAudioFormatException.
                    // Chain: EQ → RG gain → soft limiter (then Exo user volume).
                    return DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(false)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(
                            arrayOf(eqProcessor, gainProcessor, limiterProcessor),
                        )
                        .build()
                }
            }
            exoPlayer = ExoPlayer.Builder(this)
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(cacheDataSourceFactory),
                )
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()
            android.util.Log.w("ftpmusic", "[MediaService] ExoPlayer built OK")

            // Wire CastPlayer for seamless local↔remote playback.
            val castContext = castCtx
            if (castContext != null) {
                val converter = SubsonicMediaItemConverter(castPreferences, secureStorage)
                val remotePlayer = RemoteCastPlayer.Builder(this)
                    .setMediaItemConverter(converter)
                    .setSeekBackIncrementMs(10_000L)
                    .setSeekForwardIncrementMs(10_000L)
                    .setMaxSeekToPreviousPositionMs(30_000L)
                    .build()
                remoteCastPlayer = remotePlayer
                castPlayer = CastPlayer.Builder(this)
                    .setLocalPlayer(exoPlayer!!)
                    .setRemotePlayer(remotePlayer)
                    // media3 1.10.1's TransferCallback.DEFAULT is a plain
                    // PlayerTransferState.setToPlayer() with NO null-URI filtering.
                    // A null-URI MediaItem (MediaItem.EMPTY produced by
                    // CastTimelineTracker for the current item when the in-memory
                    // contentId map is empty — e.g. after process death/reinstall
                    // reconnect) crashes DefaultMediaSourceFactory.checkNotNull
                    // during the Cast→ExoPlayer transfer. This mirrors the upstream
                    // DefaultCastPlayerTransferCallback filter (added after 1.10.1).
                    .setTransferCallback { sourcePlayer, targetPlayer ->
                        CastTransferFilter.transferFilteredState(sourcePlayer, targetPlayer)
                    }
                    .build()
                castPlayer!!.addListener(playerListener)
                android.util.Log.w("ftpmusic-cast", "[MediaService] CastPlayer created as primary player")
            } else {
                android.util.Log.w("ftpmusic-cast", "[MediaService] No CastContext — local-only playback")
            }

            // Register SessionManagerListener for suspend/resume lifecycle.
            // This handles network drops (automatic session recovery) and
            // re-syncs volume/queue state on session resume.
            castCtx?.sessionManager?.addSessionManagerListener(
                sessionManagerListener,
                CastSession::class.java,
            )

            // CastPlayer forwards ExoPlayer callbacks when local, RemoteCastPlayer when remote.
            // Only register on CastPlayer — ExoPlayer listener would cause duplicate events.
            // ExoPlayer listener removed — CastPlayer is the single listener source.
            // Attach the LOCAL player by default. CastPlayer must never be the
            // MediaSession's player while no Cast session exists: RemoteCastPlayer
            // flushes a shrinking/empty timeline when a (possibly stale/phantom)
            // session tears down, and MediaSessionImpl's PlayerWrapper crashes on
            // it with checkState(currentIndex < windowCount) — process death
            // observed 2026-08-27, 08-24 (media3 1.10.1; fixed upstream in 1.11).
            // A live session re-seats CastPlayer via onSessionResumed /
            // onSessionStarted / onDeviceInfoChanged(remote=true), all of which
            // call attachCastPlayerToSession().
            val sessionPlayer: Player = exoPlayer!!
            val diPlaceholderPlayer = mediaSession.player
            seatSessionPlayer(sessionPlayer)
            PlayerHolder.player = sessionPlayer
            PlayerHolder.exoPlayer = exoPlayer
            // onDestroy seats PartySessionTransportPlayer(idle Exo). Unwrap before
            // release or the idle player leaks across service restarts.
            val previous = unwrapSessionPlayer(diPlaceholderPlayer)
            if (previous is ExoPlayer && previous !== sessionPlayer) {
                previous.release()
            }

            // ADR-0088: BT cold start seats Room queue synchronously (local DB)
            // before external controllers bind; other starts use async restore.
            if (MediaServiceStartRequest.btAutoplayRequested) {
                seatQueueForBtSync()
            } else {
                launchQueueRestoreIfNeeded()
            }

            // ADR-0119: warm-path A2DP while MediaService already running.
            try {
                val am = getSystemService(android.media.AudioManager::class.java)
                if (am != null) {
                    btWarmAudioDeviceMonitor = BtWarmAudioDeviceMonitor(
                        context = this,
                        storage = secureStorage,
                        audioManager = am,
                        mainHandler = handler,
                    ).also { it.start() }
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-bt", "warm monitor start failed: ${e.message}")
            }

            // Process-death auto-reconnect seeding (Edge-04): the Cast SDK's
            // ReconnectionService can re-establish a session before/without
            // onSessionResumed reaching us. If a session already exists at startup,
            // restore Cast state so the UI reflects the receiver (and Disconnect is
            // available) instead of showing a phone-bound player for an active cast.
            try {
                val existing = castCtx?.sessionManager?.currentCastSession
                if (existing != null && existing.isConnected) {
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[MediaService] seeding Cast state from existing session at startup (${existing.castDevice?.friendlyName})",
                    )
                    PlayerHolder.isCasting = true
                    CastButtonState.isCasting.value = true
                    existing.castDevice?.friendlyName?.let {
                        PlayerHolder.castDeviceName = it
                        CastButtonState.connectedDeviceName.value = it
                    }
                    PlayerHolder.seedFromSessionVolume(existing.volume)
                    playbackProvider.republishAfterCastVolumeSeed()
                    attachCastPlayerToSession()
                    wireCastStateMirror()
                    startCastHeartbeat()
                }
            } catch (_: Exception) {}

            // Wire bi-directional Cast queue sync: local queue changes → receiver
            playbackManager.castQueueListener = { action ->
                syncLocalToRemote(action)
            }
            // Party JumpTo mapper: receiver-assigned insert ids → Dual entryId.
            playbackManager.castEntryIdHint = { receiverItemId ->
                resolveCastEntryIdFromReceiverItemId(receiverItemId)
            }
            playbackManager.castApproxPositionMs = {
                castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                    ?.approximateStreamPosition
            }

            // Wire UI control callbacks to actual Player commands
            playbackProvider.setControlCallback { control ->
                handlePlaybackControl(control)
            }

            val provider = PlaybackNotificationProvider(
                this,
                authHelper,
                { playbackProvider.playbackState.value },
                {
                    secureStorage.get(
                        com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_PLAYBACK_NOTIFICATIONS,
                    )?.toBooleanStrictOrNull()
                        ?: true
                },
            )
            provider.onCustomAction = { action -> handleReactionCustomAction(action) }
            ReactionCommandBridge.handler = { action -> handleReactionCustomAction(action) }
            com.lucasdss.ftpmusic.app.party.PartyTransportBridge.handler =
                com.lucasdss.ftpmusic.app.party.PartyTransportBridge.Handler { op ->
                    when (op) {
                        com.lucasdss.ftpmusic.app.party.PartyTransportBridge.Op.PLAY_PAUSE ->
                            handlePlaybackControl(PlaybackControl.PLAY_PAUSE)
                        com.lucasdss.ftpmusic.app.party.PartyTransportBridge.Op.SKIP_NEXT ->
                            handlePlaybackControl(PlaybackControl.SKIP_NEXT)
                        com.lucasdss.ftpmusic.app.party.PartyTransportBridge.Op.SKIP_PREV ->
                            handlePlaybackControl(PlaybackControl.SKIP_PREV)
                    }
                }
            StickyPreviousBridge.handler = { p -> requestStickyPrevious(p) }
            notificationProvider = provider
            setMediaNotificationProvider(provider)
            wireReactionSurfaceUpdates()
            wireAutoQueueBrowseUpdates()
            wireAutoPartyBrowseUpdates()

            // Connect Player listener so UI reads Player state directly
            playbackProvider.connect()

            // Pre-stop snapshot: must run before CastButtonState.disconnect() stop().
            CastButtonState.onDisconnectPrepare = {
                prepareCastDisconnectHandoff()
            }
            // Register disconnect callback — update notification immediately on user-initiated disconnect
            CastButtonState.onDisconnectRequested = {
                disconnectingManually = true // prevent duplicate switchToLocalPlayback from onDeviceInfoChanged
                sessionWasResumed = CastSessionResumePolicy.onManualDisconnect() // force queue load on next connect
                castReconnectAttempts = 0 // manual disconnect stops any retry loop
                castLastDevice = null
                // 1. Pause the Cast receiver before tearing down, so the remote
                //    device stops playback immediately rather than drifting.
                try {
                    castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                        ?.pause(null)
                } catch (_: Exception) {}
                // 2. Room position: prefer pre-stop snapshot (prepareCastDisconnectHandoff).
                //    Do not re-sample after stop() — IDLE + window index poison Room.
                val snap = castDisconnectSnapshot
                if (snap != null && castDisconnectSaveJob == null) {
                    castDisconnectSaveJob = persistenceScope.launch {
                        try {
                            persistenceManager.savePositionOnly(snap.dualIndex, snap.positionMs)
                        } catch (_: Exception) {}
                    }
                }
                // 2b. Party-live: CAS pause at the snap so guests stop and the
                //     first local Play resumes instead of CAS-pausing a still-
                //     playing session. Local restore stays playWhenReady=false.
                if (::partyHostCommander.isInitialized && partyHostCommander.isPartyActive()) {
                    val pos = snap?.positionMs
                        ?: PlayerHolder.player?.currentPosition?.coerceAtLeast(0L)
                        ?: 0L
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "control op=pause via=cast_disconnect pos=$pos",
                    )
                    partyHostCommander.pause(pos)
                }
                castSessionDeviceId = null
                // 3. Unregister Cast receiver callbacks before disconnecting
                mediaQueueCallback?.let { cb ->
                    try {
                        castMediaQueue?.unregisterCallback(cb)
                    } catch (_: Exception) {}
                }
                mediaQueueCallback = null
                castMediaQueue = null
                rmcCallback?.let { cb ->
                    try {
                        castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                            ?.unregisterCallback(cb)
                    } catch (_: Exception) {}
                }
                rmcCallback = null
                PlayerHolder.isCasting = false
                PlayerHolder.castDeviceName = null
                PlayerHolder.castVolume = 0f
                PlayerHolder.castDeviceVolume = 0.5f
                PlayerHolder.pendingCastVolume = null
                PlayerHolder.pendingCastVolumeTimestamp = 0L
                PlayerHolder.castDeviceMuted = false
                CastButtonState.isCasting.value = false
                CastButtonState.connectedDeviceName.value = null
                // Restore slider intent — never blast to 1.0 after Cast mute.
                exoPlayer?.volume = PlayerHolder.userVolume.coerceIn(0f, 1f)
                // 4. Switch to local playback (awaits position save, then async restore)
                switchToLocalPlayback()
                // 5. Tell the Cast SDK to tear down the session so its SessionManager
                //    state is clean. Without this, SessionManager keeps the old session
                //    alive internally and subsequent route.select() calls are no-ops,
                //    preventing the user from reconnecting to the same device.
                endCurrentCastSession()
                notificationProvider?.notifyChanged()
            }

            // Device-switch flow (A→B): end the old session + deselect its route so
            // route.select(B) creates a FRESH connection. No state clearing — the
            // new session's onDeviceInfoChanged(remote=true) restores Cast state.
            CastButtonState.onEndSessionForSwitchRequested = {
                endCurrentCastSession()
            }

            // Manual connect flow (Bug B): MediaService owns route selection so
            // connects are serialized against session teardown and guarded by a
            // timeout — the UI never hangs on "Connecting…" after a disconnect.
            CastButtonState.onConnectRequested = { device ->
                connectToCastDevice(device)
            }

            // Picker Cancel/dismiss while a connect is pending (Bug B).
            CastButtonState.onConnectCancelled = {
                cancelCastConnect()
            }

            // scrobbleFlushJob removed with pending_scrobbles table (dead code)

            // Initialize the notification provider so MediaStyle's setMediaSession()
            // links the notification to the platform MediaSession for lock screen controls.
            // This must be called to set up lastSession/lastActionFactory/lastCallback.
            val reactionButtons = MediaSessionReactionCommands.buttons(
                playbackProvider.playbackState.value.isStarred,
                playbackProvider.playbackState.value.isDisliked,
            )
            provider.createNotification(
                mediaSession,
                reactionButtons,
                object : androidx.media3.session.MediaNotification.ActionFactory {
                    // E9: every action the APP builds (warm-up + notifyChanged
                    // posts) must carry a LIVE PendingIntent. The media3-driven
                    // invocations use media3's own DefaultActionFactory (session
                    // command intents); this factory covers the app-driven path
                    // with MEDIA_ACTION broadcasts routed to MediaActionReceiver.
                    // Null intents here made lock-screen/shade buttons dead until
                    // media3's next update replaced the notification.
                    override fun createMediaAction(
                        s: MediaSession,
                        icon: androidx.core.graphics.drawable.IconCompat,
                        name: CharSequence,
                        code: Int,
                    ) = androidx.core.app.NotificationCompat.Action.Builder(
                        icon,
                        name,
                        createMediaActionPendingIntent(s, code),
                    ).build()
                    override fun createCustomAction(
                        s: MediaSession,
                        icon: androidx.core.graphics.drawable.IconCompat,
                        name: CharSequence,
                        action: String,
                        extras: android.os.Bundle,
                    ) = androidx.core.app.NotificationCompat.Action.Builder(
                        icon,
                        name,
                        createCustomActionPendingIntent(action),
                    ).build()
                    override fun createCustomActionFromCustomCommandButton(
                        s: MediaSession,
                        button: androidx.media3.session.CommandButton,
                    ): androidx.core.app.NotificationCompat.Action {
                        val action = button.sessionCommand?.customAction
                            ?: MediaSessionReactionCommands.ACTION_LIKE
                        val iconRes = when (action) {
                            MediaSessionReactionCommands.ACTION_LIKE ->
                                com.lucasdss.ftpmusic.app.R.drawable.ic_thumb_up

                            MediaSessionReactionCommands.ACTION_DISLIKE ->
                                com.lucasdss.ftpmusic.app.R.drawable.ic_thumb_down

                            MediaSessionQueueCommands.ACTION_PLAY_NEXT ->
                                com.lucasdss.ftpmusic.app.R.drawable.ic_playlist_add

                            MediaSessionQueueCommands.ACTION_ADD_TO_QUEUE ->
                                com.lucasdss.ftpmusic.app.R.drawable.ic_queue_add

                            else ->
                                if (button.iconResId != 0) {
                                    button.iconResId
                                } else {
                                    android.R.drawable.ic_media_play
                                }
                        }
                        return androidx.core.app.NotificationCompat.Action.Builder(
                            androidx.core.graphics.drawable.IconCompat.createWithResource(
                                this@MediaService,
                                iconRes,
                            ),
                            button.displayName,
                            createCustomActionPendingIntent(action),
                        ).build()
                    }
                    override fun createMediaActionPendingIntent(s: MediaSession, commandCode: Int) =
                        PendingIntent.getBroadcast(
                            this@MediaService,
                            commandCode,
                            Intent(MediaActionReceiver.ACTION).apply {
                                putExtra(MediaActionReceiver.EXTRA_COMMAND, commandCode.toLong())
                            },
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                },
                object : androidx.media3.session.MediaNotification.Provider.Callback {
                    override fun onNotificationChanged(notification: MediaNotification) {
                        // Cache the REAL media notification so a later foreground
                        // re-assert (onStartCommand after system FGS demotion) can
                        // re-promote with the actual track UI instead of the
                        // placeholder ("Ready to play").
                        lastForegroundNotification = notification.notification
                        startForeground(PlaybackNotificationProvider.NOTIFICATION_ID, notification.notification)
                    }
                },
            )
            notificationProvider?.notifyChanged()

            // Fallback if early seat path was skipped (e.g. player not ready yet).
            launchQueueRestoreIfNeeded()
            // Process-death rebind: restore host party node/SSE if durable creds exist.
            scope.launch(Dispatchers.IO) {
                runCatching { partySessionController.tryRestoreParty() }
                    .onFailure {
                        android.util.Log.w(
                            "ftpmusic-party",
                            "tryRestoreParty failed: ${it.message}",
                        )
                    }
            }
        } catch (e: Exception) {
            android.util.Log.e("ftpmusic", "[MediaService] onCreate FAILED: ${e.message}", e)
            // Never survive half-wired: a running service with PlayerHolder.player
            // unset makes every transport control a silent no-op until restart
            // (09-07 incident). Tear down cleanly; MainActivity's resume/control
            // self-heal re-starts us.
            try {
                stopSelf()
            } catch (_: Exception) {}
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession {
        // The service is exported (required for Android Auto / Bluetooth /
        // external controllers). Media3 routes commands through the session
        // callback; log unknown packages for diagnostics without blocking —
        // media apps must accept system controllers even when untrusted.
        if (!controllerInfo.isTrusted) {
            android.util.Log.d(
                "ftpmusic",
                "[MediaService] Session controller: pkg=${controllerInfo.packageName} trusted=false",
            )
        }
        // ADR-0088: brief wait while BT restore seats — fail-open on timeout.
        val playerEmpty = PlayerHolder.player?.mediaItemCount == 0
        if (PlaybackResumptionMapper.shouldWaitForRestoreOnGetSession(
                playerEmpty = playerEmpty,
                restoreInFlight = queueRestoreInFlight,
            )
        ) {
            try {
                queueRestoreLatch.await(
                    PlaybackResumptionMapper.ON_GET_SESSION_WAIT_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                )
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return (mediaSession as MediaLibrarySession)
    }

    override fun onDestroy() {
        performDestroyCleanup()
        super.onDestroy()
    }

    /**
     * All destroy-time cleanup except `super.onDestroy()` (which requires a
     * real Looper — not available in plain-JVM tests). Kept internal so the
     * mirror-leak fix and cast-state resets are directly unit-testable.
     */
    @VisibleForTesting
    internal fun performDestroyCleanup() {
        // N7: the export needs a process/teardown boundary.
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-service",
            "service teardown reason=destroy pid=${android.os.Process.myPid()}",
        )
        MediaServiceStartRequest.clearForegroundLive()
        eqOutputMonitor?.stop()
        eqOutputMonitor = null
        EqualizerController.requestPipelineFlush = null
        com.lucasdss.ftpmusic.app.playback.loudness.LoudnessDsp.requestPipelineFlush = null
        // Persist state BEFORE any cleanup. State is snapshotted synchronously
        // here; the Room writes drain async on persistenceScope (never parking
        // main — an idle-stop teardown blocking main on Room was the 09-07
        // freeze wedge). Skip when a newer MediaService epoch already owns the
        // process — overlapping destroy must not clobber the live DualQueue.
        persistPlaybackState()
        if (shouldPersistTeardownQueue(serviceEpoch, MediaServiceStartRequest.currentServiceEpoch())) {
            saveQueueStateSync()
        } else {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-queue",
                "saveQueueStateSync skip stale epoch=$serviceEpoch live=${MediaServiceStartRequest.currentServiceEpoch()}",
            )
        }

        // Release the cast-state mirror closure held by the @Singleton provider
        // (a stale closure would leak this service and keep polling a released
        // player after recreation — FIND-03) and reset cast state.
        clearCastMirror()
        PlayerHolder.isCasting = false
        PlayerHolder.castDeviceName = null
        PlayerHolder.castVolume = 0f
        PlayerHolder.castDeviceVolume = 0.5f
        PlayerHolder.pendingCastVolume = null
        PlayerHolder.pendingCastVolumeTimestamp = 0L
        PlayerHolder.castDeviceMuted = false
        // Cancel pending handler callbacks (deferred cast setup, reconnect
        // retries) so none run against this destroyed instance.
        handler.removeCallbacksAndMessages(null)
        PlayerHolder.stickyClearScheduler = null
        PlayerHolder.onPlaybackErrorCleared = null

        lastTrackId = null
        // Only clear the process-wide holder when it still points at THIS
        // instance's player — a newer service may already have rewired it.
        if (PlayerHolder.player === exoPlayer || PlayerHolder.player === castPlayer) {
            PlayerHolder.player = null
        }
        if (PlayerHolder.exoPlayer === exoPlayer) {
            PlayerHolder.exoPlayer = null
        }
        // Unregister Cast receiver callbacks
        mediaQueueCallback?.let { cb ->
            try {
                castMediaQueue?.unregisterCallback(cb)
            } catch (_: Exception) {}
        }
        mediaQueueCallback = null
        castMediaQueue = null
        rmcCallback?.let { cb ->
            try {
                castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                    ?.unregisterCallback(cb)
            } catch (_: Exception) {}
        }
        rmcCallback = null
        // Unregister SessionManagerListener to prevent leaks
        try {
            castCtx?.sessionManager?.removeSessionManagerListener(sessionManagerListener, CastSession::class.java)
        } catch (
            _: Exception,
        ) {}
        // Clear the callback lambdas to release the MediaService reference
        CastButtonState.onDisconnectPrepare = null
        CastButtonState.onDisconnectRequested = null
        CastButtonState.onEndSessionForSwitchRequested = null
        CastButtonState.onConnectRequested = null
        CastButtonState.onConnectCancelled = null
        ReactionCommandBridge.handler = null
        com.lucasdss.ftpmusic.app.party.PartyTransportBridge.handler = null
        StickyPreviousBridge.handler = null
        notificationProvider?.onCustomAction = null
        try {
            btWarmAudioDeviceMonitor?.stop()
        } catch (_: Exception) {
        }
        btWarmAudioDeviceMonitor = null
        playSuppressionWatch.cancel("destroy")
        // Do NOT dispose @Singleton ScrobbleService here. Its scope is
        // process-scoped; cancel() during service teardown permanently kills
        // play_count/listen_events and the queued savePlayQueue write for the
        // rest of the process (MET-1/MET-1a). Keep it alive across restarts.
        playbackManager.destroy()
        playbackProvider.disconnect()
        notificationProvider?.dispose()
        try {
            castPlayer?.removeListener(playerListener)
        } catch (_: Exception) {}
        castPlayer?.release()
        castPlayer = null
        remoteCastPlayer = null
        playbackProxy.stop()
        castProxyStarted = false
        // Do NOT release the cache — it's an app-wide singleton shared with
        // DownloadManager/CacheService and must survive service restarts.
        exoPlayerCache = null
        // De-zombie the singleton MediaSession: it is process-scoped (DI) and
        // outlives this service, so leaving it wired to the released ExoPlayer
        // below keeps a zombie session registered — frozen PlaybackState, dead
        // media-button routing, stale dumpsys owner — until process death
        // (09-07 incident). Re-seat an idle player so any straggler command
        // no-ops instead of touching a released player. The next onCreate swaps
        // in the real player and releases this placeholder.
        try {
            val idlePlayer = ExoPlayer.Builder(this).build()
            seatSessionPlayer(idlePlayer)
        } catch (_: Exception) {}
        exoPlayer?.release()
        exoPlayer = null
        mediaSessionCallback.destroy()
        scope.cancel()
        // NOTE: no super.onDestroy() here — onDestroy() invokes it after this
        // cleanup returns (this method stays plain-JVM testable, and calling
        // super twice from the real lifecycle path is wrong).
    }

    /** Last-chance persist when user swipes app from recents (OS may skip onDestroy).
     *  Bounded sync (<= lastChancePersistBoundMs each) — the process may be killed
     *  right after this returns. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = PlayerHolder.player
        val items = player?.mediaItemCount
        val playing = player?.isPlaying == true
        val keep = shouldKeepSessionOnTaskRemoved(items)
        // Media3 stops the service when playback is not ongoing. A paused queue
        // still has to stay registered so the car sees media after a recents swipe.
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-service",
            "task_removed action=${if (keep) "keep" else "stop"} " +
                "items=${items ?: 0} playing=$playing pid=${android.os.Process.myPid()}",
        )
        persistPlaybackState(waitBoundedMs = lastChancePersistBoundMs)
        saveQueueStateSync(waitBoundedMs = lastChancePersistBoundMs)
        // NOTE: Do NOT remove the SessionManagerListener here. On Android 14+ the
        // foreground service survives task removal — removing the listener would
        // kill Cast session lifecycle handling (network-drop recovery, session-end
        // cleanup) while the service keeps running. onDestroy handles real teardown.
        if (!keep) {
            super.onTaskRemoved(rootIntent)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-service",
            "service start pid=${android.os.Process.myPid()} action=${intent?.action ?: "-"}",
        )
        super.onStartCommand(intent, flags, startId)
        if (isBtAutoplayAction(intent?.action)) {
            MediaServiceStartRequest.btAutoplayRequested = true
            MediaServiceStartRequest.foregroundRequested = true
            // ADR-0133: Resume notif tap carries EXTRA_USER_INITIATED_RESUME.
            // Background A2DP intents omit the extra — do not clobber a pending tap
            // (startAutoplay may have preserved userInitiatedResume across reconnect).
            if (intent?.hasExtra(MediaServiceStartRequest.EXTRA_USER_INITIATED_RESUME) == true) {
                MediaServiceStartRequest.userInitiatedResume =
                    intent.getBooleanExtra(
                        MediaServiceStartRequest.EXTRA_USER_INITIATED_RESUME,
                        false,
                    )
            }
            if (intent?.hasExtra(MediaServiceStartRequest.EXTRA_BT_AUTOPLAY_SOURCE) == true) {
                MediaServiceStartRequest.btAutoplaySource =
                    intent.getStringExtra(MediaServiceStartRequest.EXTRA_BT_AUTOPLAY_SOURCE)
                        ?: MediaServiceStartRequest.BT_SOURCE_COLD
            }
        }
        if (shouldReassertPlayback(intent?.action)) {
            MediaServiceStartRequest.foregroundRequested = false
            reassertForegroundIfNeeded()
        }
        if (isBtAutoplayAction(intent?.action)) {
            // Service already running with a queue: play immediately.
            scope.launch { withContext(Dispatchers.Main) { handleBtAutoplayIfNeeded() } }
        }
        // Handle MEDIA_PLAY_FROM_SEARCH (Google Assistant / Gemini voice commands)
        if (intent?.action == "android.media.action.MEDIA_PLAY_FROM_SEARCH") {
            val query = intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty()
            val artist = intent.getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_ARTIST)
            val album = intent.getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_ALBUM)
            val title = intent.getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_TITLE)
            val focus = intent.getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_FOCUS)
            if (query.isNotBlank() || !artist.isNullOrBlank() || !album.isNullOrBlank() || !title.isNullOrBlank()) {
                android.util.Log.d(
                    "ftpmusic",
                    "[MediaService] MEDIA_PLAY_FROM_SEARCH: query='$query' artist='$artist' album='$album' title='$title' focus='$focus'",
                )
                launchSearchAndPlay(query, artist, album, title, focus)
            } else {
                android.util.Log.w("ftpmusic", "[MediaService] MEDIA_PLAY_FROM_SEARCH ignored — empty query/extras")
            }
        }
        return playbackServiceStartMode(intent?.action)
    }

    /**
     * ADR-0088: BT cold start — Room restore + seat on Main before controllers bind.
     * Local DB only (runBlocking IO); no network on critical path.
     */
    private fun seatQueueForBtSync() {
        if (!queueRestoreStarted.compareAndSet(false, true)) return
        queueRestoreInFlight = true
        try {
            val persistedSleep = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                persistenceManager.sleepTimerEndMs()
            }
            if (persistedSleep > 0L) {
                armSleepTimer(persistedSleep)
                notificationProvider?.notifyChanged()
            }
            val p = PlayerHolder.player
            if (PlaybackResumptionMapper.shouldSkipQueueRestore(
                    mediaItemCount = p?.mediaItemCount ?: 0,
                    isCasting = PlayerHolder.isCasting,
                )
            ) {
                android.util.Log.w("ftpmusic", "[MediaService] Queue already has items — skipping BT sync restore")
                handleBtAutoplayIfNeeded()
                return
            }
            val saved = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                persistenceManager.restore()
            }
            if (saved == null) {
                // ADR-0148: empty Room — informational notice (no Resume action).
                MediaServiceStartRequest.clearBtAutoplayFlags()
                BtAutoplayStarter.cancelResumeNotification(this)
                BtAutoplayStarter.postInformationalNotification(
                    this,
                    com.lucasdss.ftpmusic.app.R.string.bt_info_notif_title_empty,
                    com.lucasdss.ftpmusic.app.R.string.bt_resume_notif_body_empty,
                )
                android.util.Log.w(
                    "ftpmusic-bt",
                    "BT seat — empty Room queue; informational notif posted",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-bt",
                    "result=empty_queue",
                )
                BtResumeEvents.record("empty_queue")
                return
            }
            applyRestoredQueue(saved, userInitiatedPlayback = p?.playWhenReady == true)
        } finally {
            queueRestoreInFlight = false
            queueRestoreLatch.countDown()
        }
    }

    /**
     * ADR-0087: async restore for non-BT warm starts. Seats before long idle;
     * onGetSession may wait briefly while [queueRestoreInFlight].
     */
    private fun launchQueueRestoreIfNeeded() {
        if (!queueRestoreStarted.compareAndSet(false, true)) return
        queueRestoreInFlight = true
        scope.launch {
            QueueRestoreSafely.run(
                onFailure = { e ->
                    if (isQueueRestoreCancellation(e)) {
                        android.util.Log.d(
                            "ftpmusic",
                            "[MediaService] queue restore cancelled: ${e.message}",
                        )
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-playback",
                            "queue_restore_cancelled=${e.javaClass.name}",
                        )
                    } else {
                        android.util.Log.e(
                            "ftpmusic",
                            "[MediaService] queue restore failed: ${e.message}",
                            e,
                        )
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                            "ftpmusic-playback",
                            "queue_restore_failed=${e.javaClass.name}",
                        )
                        MediaServiceStartRequest.clearBtAutoplayFlags()
                    }
                },
                finallyBlock = {
                    queueRestoreInFlight = false
                    queueRestoreLatch.countDown()
                },
            ) {
                val persistedSleep = persistenceManager.sleepTimerEndMs()
                if (persistedSleep > 0L) {
                    armSleepTimer(persistedSleep)
                    notificationProvider?.notifyChanged()
                }

                val btResume = MediaServiceStartRequest.btAutoplayRequested
                val shouldRestore = withContext(Dispatchers.Main) {
                    val p = PlayerHolder.player
                    !PlaybackResumptionMapper.shouldSkipQueueRestore(
                        mediaItemCount = p?.mediaItemCount ?: 0,
                        isCasting = PlayerHolder.isCasting,
                    )
                }
                if (!shouldRestore) {
                    android.util.Log.w("ftpmusic", "[MediaService] Queue already has items — skipping restore")
                    if (btResume) {
                        withContext(Dispatchers.Main) { handleBtAutoplayIfNeeded() }
                    }
                    return@run
                }
                val saved = persistenceManager.restore()
                if (saved == null) {
                    if (btResume) {
                        MediaServiceStartRequest.clearBtAutoplayFlags()
                        BtAutoplayStarter.cancelResumeNotification(this@MediaService)
                        BtAutoplayStarter.postInformationalNotification(
                            this@MediaService,
                            com.lucasdss.ftpmusic.app.R.string.bt_info_notif_title_empty,
                            com.lucasdss.ftpmusic.app.R.string.bt_resume_notif_body_empty,
                        )
                        android.util.Log.w(
                            "ftpmusic-bt",
                            "BT async restore — empty Room queue; informational notif posted",
                        )
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                            "ftpmusic-bt",
                            "result=empty_queue",
                        )
                        BtResumeEvents.record("empty_queue")
                    }
                    return@run
                }
                withContext(Dispatchers.Main) {
                    val p = PlayerHolder.player
                    if (p != null &&
                        PlaybackResumptionMapper.shouldSkipQueueRestore(
                            p.mediaItemCount,
                            PlayerHolder.isCasting,
                        )
                    ) {
                        android.util.Log.w(
                            "ftpmusic",
                            "[MediaService] Queue populated during restore load — skipping",
                        )
                        if (MediaServiceStartRequest.btAutoplayRequested) {
                            handleBtAutoplayIfNeeded()
                        }
                        return@withContext
                    }
                    applyRestoredQueue(saved, userInitiatedPlayback = p?.playWhenReady == true)
                }
            }
        }
    }

    /** Shared seat + BT/A17 play gate after Room restore (main thread). */
    private fun applyRestoredQueue(saved: SavedQueueState, userInitiatedPlayback: Boolean) {
        val p = PlayerHolder.player
        val resumeForBt = MediaServiceStartRequest.btAutoplayRequested
        // ADR-0117/0148: BT owns play/seat decision after seat — never eager-play then
        // pause (audible flash). Non-BT cold restore seats paused unless user asked to play.
        val seatPlayWhenReady = !resumeForBt && userInitiatedPlayback
        val restored = playbackManager.restoreQueue(
            saved.tracks,
            saved.urls,
            saved.currentIndex,
            saved.contextSize,
            saved.isPriorityFlags,
            saved.entryIds,
            saved.nextEntryId,
            saved.positionMs,
            saved.isAutoplayFlags,
            isLateFlags = saved.isLateFlags,
            playWhenReady = seatPlayWhenReady,
        )
        if (restored && saved.isAutoplayFlags?.any { it } == true) {
            hasLoadedContinuation = true
        }
        if (restored && p != null) {
            try {
                PlaybackResumptionMapper.applyTransportExtras(
                    p,
                    saved.repeatMode,
                    saved.shuffleEnabled,
                )
            } catch (e: Exception) {
                android.util.Log.w(
                    "ftpmusic",
                    "[MediaService] applyTransportExtras failed: ${e.message}",
                )
            }
        }
        if (resumeForBt) {
            val tapResume = MediaServiceStartRequest.userInitiatedResume
            val btSource = MediaServiceStartRequest.btAutoplaySource
            MediaServiceStartRequest.clearBtAutoplayFlags()
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-bt",
                "seat idx=${saved.currentIndex} pos=${saved.positionMs} tracks=${saved.tracks.size} source=$btSource",
            )
            applyBtPlayAfterSeat(
                p,
                userInitiated = tapResume,
                a2dpOutputActive = BtAudioRoute.isA2dpOutputActive(audioManager),
                btAutoplaySource = btSource,
            )
        } else if (userInitiatedPlayback) {
            android.util.Log.w(
                "ftpmusic",
                "[MediaService] User requested playback during restore — leaving playing",
            )
        } else {
            p?.pause()
        }
    }

    /**
     * ADR-0154: after BT seat, autoplay on all API levels (Symfonium-class).
     * ADR-0101: when network blocked, prefer fully-cached index before play/info.
     * ADR-0133: Resume-notification tap ([userInitiated]) records `tap_play`.
     */
    @VisibleForTesting
    internal fun applyBtPlayAfterSeat(
        player: Player?,
        sdkInt: Int = android.os.Build.VERSION.SDK_INT,
        userInitiated: Boolean = false,
        postWiuNotif: (android.content.Context) -> Unit = { BtAutoplayStarter.postResumeNotification(it) },
        postOfflineNotif: (android.content.Context) -> Unit = {
            BtAutoplayStarter.postInformationalNotification(
                it,
                com.lucasdss.ftpmusic.app.R.string.bt_info_notif_title_offline,
                com.lucasdss.ftpmusic.app.R.string.bt_resume_notif_body_offline,
            )
        },
        cancelResumeNotif: (android.content.Context) -> Unit = {
            BtAutoplayStarter.cancelResumeNotification(it)
        },
        networkBlocked: Boolean = isBtPlaybackNetworkBlocked(),
        isCached: (String) -> Boolean = { id -> cacheService.hasPlayableSpan(id) },
        /** When null, resolve via [BtAudioRoute] (needs a real service Context). */
        a2dpOutputActive: Boolean? = null,
        /** Warm AudioDeviceCallback vs cold ACL — warm+isPlaying always rebinds. */
        btAutoplaySource: String = MediaServiceStartRequest.BT_SOURCE_COLD,
    ) {
        val a2dpOut = a2dpOutputActive ?: BtAudioRoute.isA2dpOutputActive(audioManager)
        val warmWake = btAutoplaySource == MediaServiceStartRequest.BT_SOURCE_WARM
        // A connect clears the hold before this runs. A Resume-notif tap is a
        // user play and must not be undone by the focus-gain pause.
        if (userInitiated) A2dpSpeakerHold.clear()
        if (player != null && networkBlocked && player.mediaItemCount > 0) {
            val cachedIdx = resolveOfflineStartIndex(
                fromIndex = player.currentMediaItemIndex.coerceAtLeast(0),
                mediaItemCount = player.mediaItemCount,
                mediaIdAt = { i -> player.getMediaItemAt(i).mediaId },
                isCached = isCached,
            )
            if (cachedIdx == null) {
                player.pause()
                // Drop stale Resume 1002 (prior null-mac / FGS-deny) before info 1003.
                cancelResumeNotif(this)
                postOfflineNotif(this)
                android.util.Log.w(
                    "ftpmusic-bt",
                    "BT seat offline — no fully cached track; offline notif posted sdk=$sdkInt",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-bt",
                    "result=offline_empty sdk=$sdkInt",
                )
                BtResumeEvents.record("offline_empty", "sdk=$sdkInt")
                return
            }
            if (cachedIdx != player.currentMediaItemIndex) {
                player.seekTo(cachedIdx, 0L)
                android.util.Log.i(
                    "ftpmusic-bt",
                    "BT seat offline — seek to cached idx=$cachedIdx sdk=$sdkInt",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-bt",
                    "offlineCachedIdx=$cachedIdx sdk=$sdkInt",
                )
            }
        }
        // Cold + already playing on A2DP → market no-op. Warm Path B (AudioDeviceCallback)
        // always reasserts play() even when a2dpOut is already true — Tesla often reports
        // A2DP before Exo has rebound the sink (false skip_playing). Cold + playing but
        // media not yet on A2DP → rebind via play().
        if (!userInitiated && !warmWake && player?.isPlaying == true && a2dpOut) {
            cancelResumeNotif(this)
            android.util.Log.i(
                "ftpmusic-bt",
                "BT seat skip — already playing on A2DP sdk=$sdkInt source=$btAutoplaySource",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-bt",
                "result=skip_playing sdk=$sdkInt isPlaying=true a2dpOut=true source=$btAutoplaySource",
            )
            BtResumeEvents.record(
                "skip_playing",
                "sdk=$sdkInt isPlaying=true a2dpOut=true source=$btAutoplaySource",
            )
            return
        }
        val wasPlaying = player?.isPlaying == true
        val rebind = !userInitiated && wasPlaying && (warmWake || !a2dpOut)
        if (PlaybackResumptionMapper.shouldPlayAfterBtSeat(sdkInt, userInitiated)) {
            if (player == null) {
                android.util.Log.w(
                    "ftpmusic-bt",
                    "BT play gated but player null — skip play/cancel/telemetry sdk=$sdkInt",
                )
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                    "ftpmusic-bt",
                    "result=play_no_player sdk=$sdkInt",
                )
                BtResumeEvents.record("play_no_player", "sdk=$sdkInt")
                return
            }
            if (!player.isPlaying) {
                player.prepareIfLocalIdle(casting = PlayerHolder.isCasting)
            }
            player.play()
            // Car STOP CAS-pauses the party and leaves Exo ready. Path B starts
            // the speaker; without a matching play the session stays paused and
            // the next apply pauses the music that just started. Already-playing
            // rebind does not send another play.
            if (!wasPlaying) {
                playPartyForBtAutoplay()
            }
            cancelResumeNotif(this)
            val resultToken = when {
                userInitiated -> "tap_play"
                rebind -> "autoplay_rebind"
                else -> "autoplay"
            }
            val seatCrumb =
                "sdk=$sdkInt isPlaying=$wasPlaying a2dpOut=$a2dpOut " +
                    "items=${player.mediaItemCount} state=${player.playbackState}"
            android.util.Log.i(
                "ftpmusic",
                "[MediaService] BT $resultToken — play() after restore $seatCrumb",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-bt",
                "result=$resultToken $seatCrumb",
            )
            BtResumeEvents.record(resultToken, seatCrumb)
            armPlaySuppressionWatch(resultToken)
        } else {
            // ADR-0154: shouldPlayAfterBtSeat is always true; defensive seat if gate changes.
            player?.pause()
            cancelResumeNotif(this)
            android.util.Log.w(
                "ftpmusic",
                "[MediaService] BT play gated false — seated paused sdk=$sdkInt",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-bt",
                "result=play_gated sdk=$sdkInt",
            )
            BtResumeEvents.record("play_gated", "sdk=$sdkInt")
        }
    }

    /** Session must follow a Bluetooth resume that starts a paused party seat. */
    private fun playPartyForBtAutoplay() {
        if (!::partyHostCommander.isInitialized || !partyHostCommander.isPartyActive()) return
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-party",
            "control op=play via=bt",
        )
        partyHostCommander.play()
    }

    private fun armPlaySuppressionWatch(src: String) {
        val sdk = android.os.Build.VERSION.SDK_INT
        playSuppressionWatch.arm(src, sdk) {
            val p = PlayerHolder.player
            playSuppressionWatch.evaluate(
                playWhenReady = p?.playWhenReady == true,
                isPlaying = p?.isPlaying == true,
                playbackState = p?.playbackState ?: Player.STATE_IDLE,
                casting = PlayerHolder.isCasting,
            )
        }
    }

    /** Offline / no OS net / unreachable / cellular hard-local — OfflineAwareHttpDataSource gates. */
    @VisibleForTesting
    internal fun isBtPlaybackNetworkBlocked(): Boolean = computeBtPlaybackNetworkBlocked(
        offlineQueueEnabled = offlineModeManager.isQueueEnabled(),
        hasOsNetwork = com.lucasdss.ftpmusic.app.di.NetworkAvailabilityHolder.hasOsNetwork.value,
        serverReachable = com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder.isReachable.value,
        cellularHardLocal = com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState.isCellularHardLocal(),
    )

    /**
     * ADR-0154: when BT resume is pending and a player already has media, autoplay
     * and clear the flag (all API levels).
     * ADR-0133: Resume notif tap sets [MediaServiceStartRequest.userInitiatedResume].
     * F3 + Tesla rebind: already playing on A2DP → skip; playing but not on A2DP →
     * [applyBtPlayAfterSeat] reasserts play() (`autoplay_rebind`).
     */
    @VisibleForTesting
    internal fun handleBtAutoplayIfNeeded() {
        if (!MediaServiceStartRequest.btAutoplayRequested) return
        if (PlayerHolder.isCasting) {
            MediaServiceStartRequest.clearBtAutoplayFlags()
            return
        }
        val p = PlayerHolder.player
        if (p == null || p.mediaItemCount == 0) {
            // Restore still loading — leave flag for restore path.
            return
        }
        val tapResume = MediaServiceStartRequest.userInitiatedResume
        val btSource = MediaServiceStartRequest.btAutoplaySource
        MediaServiceStartRequest.clearBtAutoplayFlags()
        applyBtPlayAfterSeat(
            p,
            userInitiated = tapResume,
            a2dpOutputActive = BtAudioRoute.isA2dpOutputActive(audioManager),
            btAutoplaySource = btSource,
        )
    }

    /**
     * (Re)promote the foreground state on a start command. Returns true when
     * startForeground was issued. Uses the cached real media notification when
     * one exists — never flashes the placeholder over the actual track.
     * Unconditional: covers system FGS demotion (Android 14+ media-session
     * inactivity timeout) where the one-shot flag is stale.
     */
    @VisibleForTesting
    internal fun reassertForegroundIfNeeded(): Boolean = try {
        val notification = lastForegroundNotification
            ?: buildPlaceholderNotification(this)
        startForegroundInternal(PlaybackNotificationProvider.NOTIFICATION_ID, notification)
        foregroundStarted = true
        MediaServiceStartRequest.markForegroundAsserted()
        android.util.Log.d("ftpmusic", "[MediaService] startForeground re-asserted")
        true
    } catch (e: Exception) {
        // Background-start restriction (API 31+) or transient failure — the
        // next start command retries; the activity's onResume path re-arms.
        android.util.Log.w("ftpmusic", "[MediaService] startForeground re-assert failed: ${e.message}")
        false
    }

    /**
     * Indirection over the final [android.app.Service.startForeground] so the
     * re-assert wiring is unit-testable (mockk cannot intercept the final
     * framework method on Robolectric's android.jar classes).
     */
    @VisibleForTesting
    internal fun startForegroundInternal(id: Int, notification: android.app.Notification) {
        startForeground(id, notification)
    }

    private fun launchSearchAndPlay(
        query: String,
        artist: String? = null,
        album: String? = null,
        title: String? = null,
        mediaFocus: String? = null,
    ) {
        scope.launch {
            try {
                val items = withContext(Dispatchers.IO) {
                    mediaSessionCallback.searchAndNavidromeExpand(
                        query = query,
                        artistExtra = artist,
                        albumExtra = album,
                        titleExtra = title,
                        mediaFocus = mediaFocus,
                    )
                }
                if (items.isEmpty()) {
                    android.util.Log.w(
                        "ftpmusic",
                        "[MediaService] Voice search no hit query='$query' artist='$artist' album='$album' title='$title'",
                    )
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    val player = PlayerHolder.player
                    if (player == null) {
                        // E14: the service is still mid-create (player not
                        // attached yet). Retry once shortly after; if still
                        // null the Assistant command is dropped rather than
                        // silently lost on a race.
                        delay(1500)
                        val retried = PlayerHolder.player
                        if (retried == null) {
                            android.util.Log.w(
                                "ftpmusic",
                                "[MediaService] Search dropped: player still null after retry",
                            )
                            return@withContext
                        }
                        playSearchItems(retried, items)
                    } else {
                        playSearchItems(player, items)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaService] Search failed: $query — ${e.message}")
            }
        }
    }

    private fun playSearchItems(player: Player, items: List<MediaItem>) {
        player.stop()
        player.clearMediaItems()
        player.setMediaItems(items)
        player.prepare()
        A2dpSpeakerHold.clear()
        player.play()
        // ADR-0132: voice/Auto search seats the player without Dual — adopt so
        // BT resume / process death persist what just started.
        playbackManager.adoptPlayerTimelineAsContext(items, startIndex = 0, sourceName = "Voice search")
        android.util.Log.d("ftpmusic", "[MediaService] Playing ${items.size} items for search query")
    }

    /**
     * ADR-0132: when Media3 / Android Auto seats a timeline that Dual does not
     * know about, adopt it as CONTEXT so persistence/BT resume stay honest.
     * No-op when casting or when Dual already matches.
     */
    private fun maybeAdoptExternalTimeline(player: Player) {
        if (PlayerHolder.isCasting) return
        // Cast→local handoff: TransferCallback shrinks Exo to the receiver
        // window after isCasting=false — that is not an Android Auto seat.
        if (CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)) return
        // ADR-0132: skip while local Dual→player sync may leave lists briefly unequal.
        if (!playbackManager.shouldAdoptExternalTimeline()) return
        val count = player.mediaItemCount
        if (count <= 0) return
        val playerIds = (0 until count).map { player.getMediaItemAt(it).mediaId }
        val dualIds = playbackManager.currentQueueMediaIdList()
        if (playerIds == dualIds) return
        val items = (0 until count).map { player.getMediaItemAt(it) }
        val start = player.currentMediaItemIndex.coerceIn(0, items.lastIndex)
        playbackManager.adoptPlayerTimelineAsContext(items, start, sourceName = "Android Auto")
    }

    /**
     * CP-6 fallback ladder. Called only after the similar API and journal both
     * produced nothing. Tiers accumulate until [maxTracks] is reached; each
     * tier is bounded and filtered through [ContinuousPlayLoader.resolve], so
     * offline/localOnly and CP-2 dislike ledgers apply identically.
     */
    private suspend fun loadFallbackCandidates(
        currentEntity: TrackEntity?,
        excludedTrackId: String?,
        currentTrackIds: Set<String>,
        localOnly: Boolean,
        dislikedAlbumIds: Set<String>,
        dislikedArtistIds: Set<String>,
        buildStreamUrl: (String) -> String,
        maxTracks: Int,
    ): Pair<List<ContinuousPlayLoader.Candidate>, List<ContinuousPlayFallback.Tier>>? {
        val context = ContinuousPlayFallback.contextOf(currentEntity)
        val pickedIds = LinkedHashSet<String>()
        val out = ArrayList<ContinuousPlayLoader.Candidate>(maxTracks)
        val usedTiers = LinkedHashSet<ContinuousPlayFallback.Tier>()
        for (tier in ContinuousPlayFallback.tiers(context)) {
            if (out.size >= maxTracks) break
            val entities = when (tier) {
                ContinuousPlayFallback.Tier.SAME_GENRE ->
                    context.genre?.let {
                        if (localOnly) {
                            trackDao.getRandomCachedTracksByGenre(it, CONTINUOUS_PLAY_FALLBACK_LIMIT)
                        } else {
                            trackDao.getRandomTracksByGenre(it, CONTINUOUS_PLAY_FALLBACK_LIMIT)
                        }
                    }

                ContinuousPlayFallback.Tier.SAME_ARTIST ->
                    context.artistId?.let {
                        if (localOnly) {
                            trackDao.getRandomCachedTracksByArtist(it, CONTINUOUS_PLAY_FALLBACK_LIMIT)
                        } else {
                            trackDao.getRandomTracksByArtist(it, CONTINUOUS_PLAY_FALLBACK_LIMIT)
                        }
                    }

                ContinuousPlayFallback.Tier.MOST_PLAYED ->
                    if (localOnly) {
                        trackDao.getMostPlayedCached(CONTINUOUS_PLAY_FALLBACK_LIMIT)
                    } else {
                        trackDao.getMostPlayed(CONTINUOUS_PLAY_FALLBACK_LIMIT)
                    }

                ContinuousPlayFallback.Tier.RANDOM ->
                    if (localOnly) {
                        trackDao.getRandomCachedTracks(CONTINUOUS_PLAY_FALLBACK_LIMIT)
                    } else {
                        trackDao.getRandomTracks(CONTINUOUS_PLAY_FALLBACK_LIMIT)
                    }
            } ?: emptyList()
            if (entities.isEmpty()) continue
            val byId = entities.associateBy { it.id }
            val excludedIds = currentTrackIds + pickedIds + listOfNotNull(excludedTrackId)
            val ids = ContinuousPlayFallback.eligibleIds(
                entities = entities,
                excludedIds = excludedIds,
                localOnly = localOnly,
                dislikedAlbumIds = dislikedAlbumIds,
                dislikedArtistIds = dislikedArtistIds,
                limit = maxTracks - out.size,
            )
            if (ids.isEmpty()) continue
            val resolved = ContinuousPlayLoader.resolve(
                selectedIds = ids,
                localOnly = localOnly,
                loadTrack = { byId[it] },
                buildStreamUrl = buildStreamUrl,
                excludedAlbumIds = dislikedAlbumIds,
                excludedArtistIds = dislikedArtistIds,
            )
            if (resolved.isEmpty()) continue
            resolved.forEach {
                pickedIds.add(it.track.id)
                out.add(it)
            }
            usedTiers.add(tier)
        }
        return if (out.isEmpty()) null else out to usedTiers.toList()
    }

    /** Drop CP append if session was killed or master flipped during the fetch. */
    private fun canCommitContinuousPlay(loadEpoch: Int): Boolean =
        loadEpoch == playbackManager.continuousPlayEpoch &&
            playbackManager.continuousPlayEnabled &&
            playbackManager.sessionAutoplayEnabled

    /**
     * Journal → context Autoplay append. First burst only on the last
     * user-selected track; Autoplay tail may re-arm near its end (market
     * timing). Sets [hasLoadedContinuation] only after ≥1 track appended so
     * empty/offline misses can retry (ADR-0053). A `STATE_ENDED` retry that
     * arrives while a load is in flight is kept by [continuousPlayRetry] and
     * replayed once instead of being dropped (CP-14).
     */
    private fun maybeLoadContinuousPlay(
        player: Player,
        previousTrackId: String?,
        mediaId: String,
        forceRetry: Boolean = false,
    ) {
        // Cast disconnect handoff: truncated Exo window must not trigger CP append.
        if (CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)) return
        if (ContinuousPlayGate.shouldResetContinuation(previousTrackId, mediaId)) {
            hasLoadedContinuation = false
        }
        if (forceRetry) hasLoadedContinuation = false
        // ADR-0095: while casting, CastPlayer timeline is not Dual SoT — gate on Dual.
        val casting = PlayerHolder.isCasting
        val (gateIndex, gateCount) = ContinuousPlayGate.resolveTimeline(
            isCasting = casting,
            playerIndex = player.currentMediaItemIndex,
            playerCount = player.mediaItemCount,
            dualIndex = playbackManager.currentQueueIndex(),
            dualCount = playbackManager.dualQueueSize,
        )
        if (!ContinuousPlayGate.shouldLoadContinuation(
                isCasting = casting,
                currentIndex = gateIndex,
                mediaItemCount = gateCount,
                hasLoadedContinuation = hasLoadedContinuation,
                continuousPlayEnabled = playbackManager.continuousPlayEnabled,
                sessionAutoplayEnabled = playbackManager.sessionAutoplayEnabled,
                isAutoplayFlags = playbackManager.isAutoplayFlags(),
            )
        ) {
            return
        }
        if (!continuousPlayRetry.tryBegin(forceRetry)) return
        val loadEpoch = playbackManager.continuousPlayEpoch
        val currentTrackIds = if (casting) {
            playbackManager.currentQueueMediaIds()
        } else {
            val snapshotCount = player.mediaItemCount
            (0 until snapshotCount).mapNotNull {
                player.getMediaItemAt(it)?.mediaId
            }.toSet()
        }
        scope.launch(Dispatchers.IO) {
            var appended = false
            try {
                val localOnly = com.lucasdss.ftpmusic.app.data.cache.LocalOnlyPolicy.isLocalOnly(
                    offlineModeManager.isOffline.value,
                )
                val auth = SubsonicAuthHelper()
                val base = DynamicBaseUrl.url
                val user = SubsonicCredentials.username
                val pass = SubsonicCredentials.password

                // ADR-0094: prefer getSimilarSongs2 (may not be in Room yet), then journal.
                if (!localOnly && mediaId.isNotBlank()) {
                    try {
                        val fetched = scrobbleService.fetchSimilarSongs(mediaId, count = 20)
                        // CP-2: apply local dislike ledgers to API results too.
                        // Do not use filterMixPlayableIds here — it drops IDs that
                        // are not in Room yet and can empty the primary path.
                        val knownById = if (fetched.isEmpty()) {
                            emptyMap()
                        } else {
                            trackDao.getTracksByIds(fetched.map { it.id }).associateBy { it.id }
                        }
                        val dislikedTrackIds = trackDao
                            .getDislikedIdsByIds(fetched.map { it.id })
                            .toSet()
                        val dislikedAlbumIds = metadataDao.getDislikedAlbumIds().toSet()
                        val dislikedArtistIds = metadataDao.getDislikedArtistIds().toSet()
                        val dislikedArtistNames = metadataDao.getDislikedArtistNames().toSet()
                        val similar = fetched.filter { track ->
                            val known = knownById[track.id]
                            // Some servers omit albumId/artistId on
                            // similar-songs payloads; fall back to Room so an
                            // album/artist dislike cannot leak. Name-only rows
                            // that are not in Room still honor artist dislikes.
                            val albumId = track.albumId ?: known?.albumId
                            val artistId = track.artistId ?: known?.artistId
                            !ContinuousPlayLoader.isSimilarExcluded(
                                trackId = track.id,
                                albumId = albumId,
                                artistId = artistId,
                                artistName = track.artist,
                                knownInRoom = known != null,
                                inCurrentQueue = track.id in currentTrackIds,
                                excludedTrackIds = dislikedTrackIds,
                                excludedAlbumIds = dislikedAlbumIds,
                                excludedArtistIds = dislikedArtistIds,
                                dislikedArtistNames = dislikedArtistNames,
                            )
                        }
                        if (similar.isNotEmpty()) {
                            val urls = similar.map {
                                auth.buildStreamUrl(
                                    base,
                                    it.id,
                                    user,
                                    pass,
                                )
                            }
                            withContext(Dispatchers.Main) {
                                if (!canCommitContinuousPlay(loadEpoch)) return@withContext
                                val firstNew = playbackManager.appendToContext(
                                    similar,
                                    urls,
                                    asAutoplay = true,
                                )
                                maybeResumeAfterAutoSkipIdle(PlayerHolder.player, firstNew)
                                appended = true
                                hasLoadedContinuation = true
                                android.util.Log.d(
                                    "ftpmusic-playback",
                                    "Continuous play: similar-songs API primary appended=${similar.size}",
                                )
                                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                                    "ftpmusic-playback",
                                    "continuous-play source=similar appended=${similar.size} " +
                                        "firstNew=$firstNew " +
                                        "session=${playbackManager.sessionAutoplayEnabled} " +
                                        "master=${playbackManager.continuousPlayEnabled}",
                                )
                            }
                            return@launch
                        }
                    } catch (e: Exception) {
                        android.util.Log.w(
                            "ftpmusic-playback",
                            "Continuous play: similar songs failed: ${e.message}",
                        )
                    }
                }
                val entries = queueJournalDao.getAllRecent()
                val journalCap = playbackManager.journalCap
                val parsed = JournalTrackSelector.parse(entries, entryCap = journalCap)
                val currentEntity = mediaId.takeIf { it.isNotBlank() }?.let { trackDao.getTrack(it) }
                val dislikedAlbumIds = metadataDao.getDislikedAlbumIds().toSet()
                val dislikedArtistIds = metadataDao.getDislikedArtistIds().toSet()
                val journalIds = parsed.candidates.map { it.id }
                val hydrated = if (journalIds.isEmpty()) {
                    emptyMap()
                } else {
                    journalIds.chunked(JOURNAL_HYDRATE_CHUNK).flatMap { chunk ->
                        trackDao.getTracksByIds(chunk)
                    }.associateBy { it.id }
                }
                // CP-2: hydrated rows expose the track-level dislike flag directly.
                val dislikedTrackIds = hydrated.values.filter { it.isDisliked }.map { it.id }.toSet()
                val signals = JournalTrackSelector.Signals(
                    currentTrackId = mediaId.takeIf { it.isNotBlank() },
                    currentArtistId = currentEntity?.artistId,
                    currentAlbumId = currentEntity?.albumId,
                    currentGenre = currentEntity?.genre,
                    // CP-3: exclude the whole active queue so CP cannot re-append
                    // tracks that are still queued. Prefix-only exclusion needs a
                    // currentJournalKey/cursor; CP-6 covers a fully-excluded pool.
                    excludedIds = currentTrackIds,
                    dislikedTrackIds = dislikedTrackIds,
                    dislikedAlbumIds = dislikedAlbumIds,
                    dislikedArtistIds = dislikedArtistIds,
                    nowMs = System.currentTimeMillis(),
                )
                val selected = JournalTrackSelector.select(parsed, hydrated, signals)
                val candidates = ContinuousPlayLoader.resolve(
                    selectedIds = selected,
                    localOnly = localOnly,
                    loadTrack = { hydrated[it] },
                    buildStreamUrl = { id ->
                        auth.buildStreamUrl(
                            base,
                            id,
                            user,
                            pass,
                        )
                    },
                
                    excludedTrackIds = dislikedTrackIds,
                    excludedAlbumIds = dislikedAlbumIds,
                    excludedArtistIds = dislikedArtistIds,
                )
                if (candidates.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (!canCommitContinuousPlay(loadEpoch)) return@withContext
                        val firstNew = playbackManager.appendToContext(
                            candidates.map { it.track },
                            candidates.map { it.streamUrl },
                            asAutoplay = true,
                        )
                        maybeResumeAfterAutoSkipIdle(PlayerHolder.player, firstNew)
                        appended = true
                        hasLoadedContinuation = true
                        android.util.Log.d(
                            "ftpmusic-playback",
                            "Continuous play: appended ${candidates.size} autoplay tracks",
                        )
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-playback",
                            "continuous-play source=journal cap=$journalCap " +
                                "considered=${parsed.candidates.size} picked=${selected.size} " +
                                "appended=${candidates.size} firstNew=$firstNew " +
                                "localOnly=$localOnly " +
                                "session=${playbackManager.sessionAutoplayEnabled}",
                        )
                    }
                    return@launch
                }
                android.util.Log.d(
                    "ftpmusic-playback",
                    "Continuous play: no journal candidates (localOnly=$localOnly " +
                        "entries=${entries.size} considered=${parsed.candidates.size} " +
                        "picked=${selected.size} poolTruncated=${parsed.truncated})",
                )
                if (parsed.candidates.isNotEmpty() && selected.isEmpty()) {
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-playback",
                        "continuous-play journal-excluded considered=${parsed.candidates.size} " +
                            "queue=${currentTrackIds.size} localOnly=$localOnly",
                    )
                }
                // CP-6: similar API and journal both missed — try the local ladder.
                val fallback = loadFallbackCandidates(
                    currentEntity = currentEntity,
                    excludedTrackId = mediaId.takeIf { it.isNotBlank() },
                    currentTrackIds = currentTrackIds,
                    localOnly = localOnly,
                    dislikedAlbumIds = dislikedAlbumIds,
                    dislikedArtistIds = dislikedArtistIds,
                    buildStreamUrl = { id ->
                        auth.buildStreamUrl(
                            base,
                            id,
                            user,
                            pass,
                        )
                    },
                
                    maxTracks = CONTINUOUS_PLAY_FALLBACK_TARGET,
                )
                if (fallback != null) {
                    val (fallbackCandidates, tiers) = fallback
                    withContext(Dispatchers.Main) {
                        if (!canCommitContinuousPlay(loadEpoch)) return@withContext
                        val firstNew = playbackManager.appendToContext(
                            fallbackCandidates.map { it.track },
                            fallbackCandidates.map { it.streamUrl },
                            asAutoplay = true,
                        )
                        maybeResumeAfterAutoSkipIdle(PlayerHolder.player, firstNew)
                        appended = true
                        hasLoadedContinuation = true
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-playback",
                            "continuous-play source=fallback tiers=${tiers.joinToString("+")} " +
                                "appended=${fallbackCandidates.size} firstNew=$firstNew " +
                                "localOnly=$localOnly " +
                                "session=${playbackManager.sessionAutoplayEnabled}",
                        )
                    }
                    return@launch
                }
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-playback",
                    "continuous-play exhausted localOnly=$localOnly entries=${entries.size}",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(
                    "ftpmusic-playback",
                    "Continuous play: journal load failed: ${e.message}",
                )
            } finally {
                val canRetry = coroutineContext[Job]?.isCancelled != true
                val retry = continuousPlayRetry.finish(appended, canRetry)
                if (retry) {
                    // CP-14: STATE_ENDED arrived while this load was running and
                    // it produced nothing. Re-run the gate/load once the latch
                    // is clear (Main owns player access). Re-resolve the player
                    // because a Cast/local swap may have happened meanwhile.
                    withContext(Dispatchers.Main) {
                        if (!isActive) return@withContext
                        // The user may have skipped while this load was running;
                        // then the ENDED retry belongs to a track that is no
                        // longer current and must not seed this context.
                        if (lastTrackId != mediaId) return@withContext
                        val currentPlayer = PlayerHolder.player ?: return@withContext
                        maybeLoadContinuousPlay(
                            player = currentPlayer,
                            previousTrackId = null,
                            mediaId = mediaId,
                            forceRetry = true,
                        )
                    }
                }
            }
        }
    }

    /** Bounded main-thread wait for the last-chance persistence on the user
     *  swipe-away path (process may die right after onTaskRemoved). */
    private val lastChancePersistBoundMs = 1500L

    /** Persist current playback state. The snapshot is built synchronously; the
     *  Room write never parks the caller's thread (09-07 freeze: main was
     *  blocked in runBlocking while the system idle-stopped the service). With
     *  [waitBoundedMs] set the write blocks up to that long — used ONLY on
     *  [onTaskRemoved], where the process may be killed immediately after. */
    private fun persistPlaybackState(waitBoundedMs: Long? = null) {
        try {
            val player = PlayerHolder.player
            val sleep = PlayerHolder.sleepTimerEndMs
            val isPlaying = player?.isPlaying ?: false
            val repeatMode = player?.repeatMode ?: 0
            val shuffle = player?.shuffleModeEnabled ?: false
            if (waitBoundedMs != null) {
                runBlocking {
                    withTimeoutOrNull(waitBoundedMs) {
                        persistenceManager.savePlaybackExtras(
                            sleepTimerEndMs = sleep,
                            isPlaying = isPlaying,
                            repeatMode = repeatMode,
                            shuffleEnabled = shuffle,
                        )
                    }
                }
            } else {
                persistenceScope.launch {
                    try {
                        persistenceManager.savePlaybackExtras(
                            sleepTimerEndMs = sleep,
                            isPlaying = isPlaying,
                            repeatMode = repeatMode,
                            shuffleEnabled = shuffle,
                        )
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    /** Guard against duplicate switchToLocalPlayback calls. */
    private var switchingToLocal = false

    /** Position save kicked off on cast disconnect; [switchToLocalPlayback] joins before restore. */
    private var castDisconnectSaveJob: Job? = null

    /**
     * Pre-stop Dual index + approx playhead for Cast→local restore.
     * Captured in [prepareCastDisconnectHandoff] before `Player.stop()`.
     */
    @VisibleForTesting
    internal var castDisconnectSnapshot: CastDisconnectSnapshot? = null

    /** Max retry attempts within the 10s reconnect window. */
    @VisibleForTesting
    internal val maxCastReconnectAttempts = 3

    /** Delay between reconnect retry attempts (10s window / 3 attempts). */
    @VisibleForTesting
    internal val castReconnectDelayMs = 3333L

    /**
     * Attempt to re-select the last Cast device's MediaRouter route after a
     * transient session end. Returns true when a retry was scheduled (caller
     * should NOT fall back to local playback yet). Returns false when attempts
     * are exhausted or no device/route is available — caller falls back.
     *
     * Guarded by [endGen]: if a NEW session started while we retried (user
     * picked another device), the retry must stop immediately.
     */
    @VisibleForTesting
    internal fun attemptCastReconnect(endGen: Int): Boolean {
        if (castReconnectAttempts >= maxCastReconnectAttempts) return false
        val device = castLastDevice ?: return false
        // Phantom-resume guard (Bug D): if the Cast SDK already re-established a
        // session for the SAME device (GMS auto-reconnect racing our teardown —
        // "Ignoring session creation result for unknown request", observed
        // 2026-08-27), the retry is redundant and route.select() would no-op.
        // Let the resumed session's events restore Cast state instead.
        val live = try {
            castCtx?.sessionManager?.currentCastSession
        } catch (_: Exception) {
            null
        }
        if (live?.castDevice?.deviceId == device.deviceId) {
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast] reconnect retry skipped — session already live for ${device.friendlyName}",
            )
            return false
        }
        if (live != null) {
            // Desynced session on ANOTHER device — tear it down first so
            // route.select() below is not treated as a no-op.
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast] reconnect retry: ending desynced session on ${live.castDevice?.friendlyName} before retry",
            )
            endCurrentCastSession()
        }
        castReconnectAttempts++
        android.util.Log.w(
            "ftpmusic-cast",
            "[Cast] reconnect attempt $castReconnectAttempts/$maxCastReconnectAttempts for ${device.friendlyName}",
        )
        handler.postDelayed({
            if (endGen != castDisconnectGen) {
                android.util.Log.w("ftpmusic-cast", "[Cast] reconnect retry cancelled (new session)")
                return@postDelayed
            }
            // Re-select the last device's MediaRouter route. Selecting a route
            // for a device with an active receiver session re-establishes the
            // Cast session (same fast path as manual connect).
            selectCastRoute(device) {
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[Cast] reconnect retry: route not found for ${device.friendlyName}",
                )
                // Try again later within the window, or give up if exhausted.
                if (castReconnectAttempts < maxCastReconnectAttempts) {
                    attemptCastReconnect(endGen)
                }
            }
        }, castReconnectDelayMs)
        return true
    }

    /**
     * Tear down the Cast SDK session + deselect the MediaRouter route WITHOUT
     * clearing app state. Used by the device-switch flow (A→B): the old session
     * must be ended and its route deselected so route.select(B) creates a fresh
     * connection; the new session's onDeviceInfoChanged(remote=true) will set
     * the Cast state. The full manual-disconnect path (state clearing +
     * switchToLocalPlayback) stays in onDisconnectRequested.
     */
    @VisibleForTesting
    internal fun endCurrentCastSession() {
        // Tell the Cast SDK to tear down the session so its SessionManager
        // state is clean. Without this, SessionManager keeps the old session
        // alive internally and subsequent route.select() calls are no-ops,
        // preventing the user from reconnecting to the same device.
        try {
            castCtx?.sessionManager?.endCurrentSession(true)
        } catch (_: Exception) {}
        // Deselect the MediaRouter route so the next route.select() creates a
        // fresh connection. Without this, the route stays "selected" even after
        // the session is torn down, and route.select() is treated as a no-op
        // by the Cast SDK — causing the UI to hang on "Connecting…" indefinitely.
        try {
            val router = MediaRouter.getInstance(this)
            router.selectRoute(router.defaultRoute)
        } catch (_: Exception) {}
    }

    /**
     * Re-seat the primary player + MediaSession to CastPlayer. The single
     * attachment point for a live Cast session (Bug C): called from
     * onSessionStarted, onSessionResumed and onDeviceInfoChanged(remote=true).
     * Idempotent — repeated attachment is harmless.
     */
    private fun attachCastPlayerToSession() {
        castPlayer?.let {
            PlayerHolder.player = it
            seatSessionPlayer(it)
            setListenerPlayer(it)
            playbackProvider.onPlayerSwitched()
        }
    }

    /**
     * Serialized manual connect (Bug B). MediaService owns route selection so
     * the connect is ordered against session teardown:
     *
     * 1. If the Cast SDK SessionManager still owns a session (stale/desynced
     *    phantom after a drop — observed 2026-08-27), end it FIRST and defer
     *    route.select() — otherwise select() is a no-op and the UI hangs on
     *    "Connecting…" forever.
     * 2. A connect timeout fails the attempt (clear UI, end any session) so a
     *    dead route can never leave the picker stuck.
     *
     * Success is signaled by onSessionStarted / onDeviceInfoChanged(remote=true),
     * which call [clearCastConnectAttempt].
     */
    @VisibleForTesting
    internal fun connectToCastDevice(device: CastDevice) {
        if (shouldIgnoreConnectRequest(castConnectInFlight)) {
            // M3 + ADR-0124: abort-then-connect — kill prior SDK handshake, then
            // re-target to the NEWEST device (name, timeout, deferred select).
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast] connect in flight — superseding target to ${device.friendlyName}",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cast",
                "connect supersede deviceId=${device.deviceId}",
            )
            CastButtonState.connectUserAborted = false
            castConnectTargetDeviceId = device.deviceId
            CastButtonState.connectingDeviceName.value = device.friendlyName
            // Invalidate the previous attempt's deferred select + timeout chain.
            val attemptSeq = ++castConnectSeq
            castConnectDeadlineMs = 0L
            // Tear down any session/route started by the superseded attempt.
            endCurrentCastSession()
            startCastConnectTimeout(device.friendlyName)
            handler.postDelayed({
                if (castConnectSeq != attemptSeq || !castConnectInFlight) return@postDelayed
                selectCastRoute(device) {
                    failCastConnect(device.friendlyName, "Device \"${device.friendlyName}\" is no longer available")
                }
            }, 800L)
            return
        }
        CastButtonState.connectUserAborted = false
        castConnectInFlight = true
        castConnectTargetDeviceId = device.deviceId
        val attemptSeq = castConnectSeq
        CastButtonState.connectingDeviceName.value = device.friendlyName
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cast",
            "connect start deviceId=${device.deviceId}",
        )
        val current = try {
            castCtx?.sessionManager?.currentCastSession
        } catch (_: Exception) {
            null
        }
        if (current != null) {
            if (current.castDevice?.deviceId == device.deviceId) {
                // Edge-05: a HEALTHY session on the same device is already the
                // target — never tear down live playback. Only a stale/phantom
                // session (no live media) needs the teardown-reconnect path.
                val healthy = try {
                    current.remoteMediaClient != null && current.remoteMediaClient?.mediaStatus != null
                } catch (_: Exception) {
                    false
                }
                if (healthy) {
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[Cast] already connected to ${device.friendlyName} with a live session — clearing connecting state",
                    )
                    castConnectInFlight = false
                    castSwitchInProgress = false
                    castConnectSeq++
                    castConnectDeadlineMs = 0L
                    CastButtonState.connectingDeviceName.value = null
                    return
                }
                // Same device, stale/phantom session — force a clean teardown so
                // route.select() starts a FRESH connection.
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[Cast] connecting to same device ${device.friendlyName} — ending stale session first",
                )
                castSwitchInProgress = true
                endCurrentCastSession()
            } else {
                // Device switch A→B — end old session + deselect route without
                // clearing app state (the new session restores it).
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[Cast] device switch to ${device.friendlyName} — ending session on ${current.castDevice?.friendlyName} first",
                )
                castSwitchInProgress = true
                sessionWasResumed = CastSessionResumePolicy.onManualDisconnect() // never skip queueLoad on A→B
                CastButtonState.endSessionForSwitch()
            }
            handler.postDelayed({
                // M7/Edge-01: never select a route for a connect that was
                // cancelled, superseded or reset during the teardown wait.
                if (castConnectSeq != attemptSeq || !castConnectInFlight) return@postDelayed
                selectCastRoute(device) {
                    failCastConnect(device.friendlyName, "Device \"${device.friendlyName}\" is no longer available")
                }
            }, 800L)
        } else {
            selectCastRoute(device) {
                failCastConnect(device.friendlyName, "Device \"${device.friendlyName}\" is no longer available")
            }
        }
        startCastConnectTimeout(device.friendlyName)
    }

    /** Find the MediaRouter route for [device] and select it. [onFailure] runs
     *  when no matching route exists or selection throws. */
    private fun selectCastRoute(device: CastDevice, onFailure: (String) -> Unit) {
        try {
            val router = MediaRouter.getInstance(this)
            var found = false
            for (route in router.routes) {
                val castDevice = com.google.android.gms.cast.CastDevice.getFromBundle(route.extras)
                if (castDevice?.deviceId == device.deviceId) {
                    route.select()
                    found = true
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[Cast] route.select() on '${route.name}' for ${device.friendlyName}",
                    )
                    break
                }
            }
            if (!found) onFailure("route_not_found")
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-cast", "[Cast] route.select failed for ${device.friendlyName}: ${e.message}")
            onFailure("exception")
        }
    }

    /** Arm the connect timeout. Fires only when no CONNECTED session exists on
     *  the [targetDeviceId] (M5): an old session surviving a failed switch on
     *  another device must not suppress the timeout. The deadline is captured
     *  per attempt so a stale timeout callback can never fail a newer one; a 1s
     *  grace re-check keeps a slow-but-establishing session from failing
     *  prematurely (Edge-03). */
    private fun startCastConnectTimeout(deviceName: String, targetDeviceId: String? = castConnectTargetDeviceId) {
        val deadline = System.currentTimeMillis() + castConnectTimeoutMs
        castConnectDeadlineMs = deadline
        handler.postDelayed({
            if (castConnectDeadlineMs != deadline) return@postDelayed
            if (!shouldAbortConnectTimeout(
                    hasLiveCastSessionOn(targetDeviceId),
                    isSessionStartingOn(targetDeviceId),
                )
            ) {
                return@postDelayed
            }
            // Grace period: the session may be mid-establishment (slow receiver,
            // proxy start). Re-check once before failing.
            handler.postDelayed({
                if (castConnectDeadlineMs != deadline) return@postDelayed
                castConnectDeadlineMs = 0L
                if (!shouldAbortConnectTimeout(
                        hasLiveCastSessionOn(targetDeviceId),
                        isSessionStartingOn(targetDeviceId),
                    )
                ) {
                    return@postDelayed
                }
                fireConnectTimeout(deviceName)
            }, 1000L)
        }, castConnectTimeoutMs)
    }

    /**
     * Fire the connect-timeout recovery: log the diagnostic (DynamiteModule /
     * DynamiteLoaderV2Impl hint) and surface the actionable message. Extracted
     * from the [startCastConnectTimeout] lambda so the failure path is directly
     * unit-testable. Runs on the main handler; once per failed connect only.
     */
    @VisibleForTesting
    internal fun fireConnectTimeout(deviceName: String) {
        android.util.Log.w(
            "ftpmusic-cast",
            "[Cast] connect timed out for $deviceName — no session events within ${castConnectTimeoutMs}ms. " +
                "Check logcat for DynamiteModule/DynamiteLoaderV2Impl errors (corrupted GMS Cast module) " +
                "or network isolation (phone/device not on the same Wi-Fi).",
        )
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-cast",
            "connect timeout deviceId=$castConnectTargetDeviceId ms=$castConnectTimeoutMs",
        )
        failCastConnect(deviceName, buildCastConnectTimeoutMessage(deviceName))
    }

    /**
     * Fail the active manual connect and recover deterministically (H1):
     * clears all connect state, surfaces [message], and — when nothing is
     * actually casting — tears down to local playback. When a DIFFERENT
     * session survived the failed attempt (GMS endCurrentSession no-op during
     * a switch), that session's cast state is kept: the blue icon stays
     * accurate instead of pointing at a dead session.
     */
    @VisibleForTesting
    internal fun failCastConnect(deviceName: String, message: String) {
        castConnectInFlight = false
        castSwitchInProgress = false
        castConnectDeadlineMs = 0L
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
            "ftpmusic-cast",
            "connect fail deviceId=$castConnectTargetDeviceId",
        )
        castConnectSeq++
        CastButtonState.connectingDeviceName.value = null
        CastButtonState.castErrorMessage.value = message
        val liveDevice = liveCastSessionDeviceId()
        if (liveDevice == null) {
            // Nothing is casting — a failed switch left stale cast state (its
            // onSessionEnded cleanup was skipped by the switch-pending guard).
            // Close it: end any desynced session, force local playback.
            endCurrentCastSession()
            forceLocalPlaybackAfterCastFailure()
        } else {
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast] connect failed but session on $liveDevice survived — keeping cast state",
            )
        }
    }

    /** User cancelled a pending connect (picker Cancel/dismiss). Deterministic
     *  recovery (H2): if the cancelled attempt was tearing down an OLD session
     *  for a switch, that teardown's cleanup was skipped — restore local
     *  playback instead of leaving a stuck cast state. */
    @VisibleForTesting
    internal fun cancelCastConnect() {
        if (!castConnectInFlight && castConnectDeadlineMs == 0L) return
        android.util.Log.d("ftpmusic-cast", "[Cast] connect cancelled by user")
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cast",
            "connect cancelled deviceId=$castConnectTargetDeviceId",
        )
        val wasSwitch = castSwitchInProgress
        // ADR-0124: mark abort BEFORE tearing down so late session callbacks
        // see the flag and refuse to promote casting.
        CastButtonState.connectUserAborted = true
        castConnectInFlight = false
        castSwitchInProgress = false
        castConnectDeadlineMs = 0L
        castConnectSeq++
        CastButtonState.connectingDeviceName.value = null
        // Hard abort: end SDK session + deselect route (not flags-only).
        endCurrentCastSession()
        if (wasSwitch) {
            forceLocalPlaybackAfterCastFailure()
        }
    }

    /** Connect completed or session ended — release the in-flight lock + timeout.
     *  Also clears any stale error dialog (Edge-03): a success after a previous
     *  failure must not leave "Couldn't connect" over a working session.
     *
     *  @param clearUserAbort when false (session-ended after cancel), keep
     *  [CastButtonState.connectUserAborted] so late SDK callbacks still reject.
     *  New [connectToCastDevice] / success paths clear the flag themselves. */
    @VisibleForTesting
    internal fun clearCastConnectAttempt(clearUserAbort: Boolean = true) {
        castConnectInFlight = false
        castSwitchInProgress = false
        castConnectDeadlineMs = 0L
        castConnectSeq++
        if (clearUserAbort) {
            CastButtonState.connectUserAborted = false
        }
        CastButtonState.castErrorMessage.value = null
    }

    /**
     * Deterministic teardown to local playback after a failed cast attempt.
     * Guards on isCasting so a fresh-connect failure (never casting) is a
     * no-op. [switchToLocalPlayback] is idempotent (re-entrancy guard) and
     * re-seats PlayerHolder.player + mediaSession.player to ExoPlayer.
     */
    private fun forceLocalPlaybackAfterCastFailure() {
        if (!PlayerHolder.isCasting) return
        android.util.Log.w("ftpmusic-cast", "[Cast] forcing local playback after failed cast attempt")
        PlayerHolder.isCasting = false
        PlayerHolder.castDeviceName = null
        PlayerHolder.castVolume = 0f
        PlayerHolder.castDeviceVolume = 0.5f
        PlayerHolder.pendingCastVolume = null
        PlayerHolder.pendingCastVolumeTimestamp = 0L
        PlayerHolder.castDeviceMuted = false
        CastButtonState.isCasting.value = false
        CastButtonState.connectedDeviceName.value = null
        // Restore slider intent — never blast to 1.0 after Cast mute.
        exoPlayer?.volume = PlayerHolder.userVolume.coerceIn(0f, 1f)
        switchToLocalPlayback()
        notificationProvider?.notifyChanged()
    }

    private fun switchToLocalPlayback() {
        if (switchingToLocal) return // idempotent guard
        switchingToLocal = true
        val ep = exoPlayer
        if (ep == null) {
            switchingToLocal = false
            return
        }
        // Seat swap stays synchronous on main (Exo/session authority).
        setListenerPlayer(ep)
        clearCastMirror()
        PlayerHolder.player = ep
        seatSessionPlayer(ep)
        playbackProvider.onPlayerSwitched()
        ep.playWhenReady = false
        ep.prepare()
        // Room restore off main (ADR-0066). Join disconnect position save first.
        val saveJob = castDisconnectSaveJob
        castDisconnectSaveJob = null
        scope.launch {
            try {
                saveJob?.join()
                val saved = persistenceManager.restore()
                withContext(Dispatchers.Main) {
                    applySwitchToLocalRestore(ep, saved)
                }
            } catch (e: Exception) {
                android.util.Log.e("ftpmusic-cast", "[switchToLocal] async restore failed: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    // Restore never reached applySwitchToLocalRestore, so DSP
                    // would otherwise stay at the Cast identity gain.
                    reapplyLocalLoudnessAfterCast(ep)
                }
            } finally {
                withContext(Dispatchers.Main) {
                    switchingToLocal = false
                    // Handoff complete — adopt/CP may run again. Keep
                    // disconnectingManually until remote=false cleanup clears it
                    // (or clear here if already false).
                }
            }
        }
    }

    /**
     * Apply DB queue after cast→local seat swap. Runs on Main.
     * Prefers [castDisconnectSnapshot] (pre-stop mapped Dual index) over Room
     * index. Always `playWhenReady = false` — user stopped Cast; do not auto-
     * start on the phone speaker (HITL 2026-12-05).
     */
    @VisibleForTesting
    internal fun applySwitchToLocalRestore(ep: androidx.media3.common.Player, saved: SavedQueueState?) {
        try {
            applySwitchToLocalRestoreInner(ep, saved)
        } finally {
            // While casting, applyPlaybackVolume resets DSP to identity. Seek-only
            // restore does not fire onMediaItemTransition, so re-level here.
            reapplyLocalLoudnessAfterCast(ep)
        }
    }

    private fun applySwitchToLocalRestoreInner(ep: androidx.media3.common.Player, saved: SavedQueueState?) {
        val snap = castDisconnectSnapshot
        castDisconnectSnapshot = null
        if (saved == null && snap == null) {
            logCastRestoreOutcome(
                saved = 0,
                local = ep.mediaItemCount,
                snap = false,
                outcome = "none",
            )
            return
        }
        val savedIndex = saved?.currentIndex
        val savedPos = saved?.positionMs
        android.util.Log.d(
            "ftpmusic-cast",
            "[switchToLocal] saved: tracks=${saved?.tracks?.size} contextSize=${saved?.contextSize} " +
                "currentIndex=$savedIndex pos=$savedPos snap=$snap -> local count=${ep.mediaItemCount}",
        )
        if (saved == null) {
            // Snapshot-only: seek truncated/local Exo if possible.
            val seat = CastDisconnectHandoff.resolveRestoreSeat(
                snap, null, null, ep.mediaItemCount,
            )
            if (seat == null) {
                logCastRestoreOutcome(
                    saved = 0,
                    local = ep.mediaItemCount,
                    snap = true,
                    outcome = "snap-miss",
                )
                return
            }
            ep.seekTo(seat.first, seat.second)
            ep.playWhenReady = false
            logCastRestoreOutcome(
                saved = 0,
                local = ep.mediaItemCount,
                snap = true,
                outcome = "snap-seek",
            )
            return
        }
        val queueTruncated = saved.tracks.size != ep.mediaItemCount
        // Prefer snap for index/pos; Room list still supplies the full Dual tracks.
        val restoreIndex = snap?.dualIndex ?: saved.currentIndex
        val restorePos = snap?.positionMs ?: saved.positionMs
        if (queueTruncated) {
            android.util.Log.w(
                "ftpmusic",
                "[switchToLocal] restoring full queue: saved=${saved.tracks.size} local=${ep.mediaItemCount} " +
                    "idx=$restoreIndex (snap=${snap != null})",
            )
            val restored = playbackManager.restoreQueue(
                saved.tracks,
                saved.urls,
                restoreIndex,
                saved.contextSize,
                saved.isPriorityFlags,
                saved.entryIds,
                saved.nextEntryId,
                restorePos,
                saved.isAutoplayFlags,
                isLateFlags = saved.isLateFlags,
                playWhenReady = false,
            )
            if (restored && saved.isAutoplayFlags?.any { it } == true) {
                hasLoadedContinuation = true
            }
            if (!restored) {
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[switchToLocal] restoreQueue no-op (empty/invalid urls) — seek truncated local",
                )
                if (ep.mediaItemCount > 0) {
                    val seat = CastDisconnectHandoff.resolveRestoreSeat(
                        snap, saved.currentIndex, restorePos, ep.mediaItemCount,
                    )
                    if (seat != null) {
                        ep.seekTo(seat.first, seat.second)
                        ep.playWhenReady = false
                    }
                }
                logCastRestoreOutcome(
                    saved = saved.tracks.size,
                    local = ep.mediaItemCount,
                    snap = snap != null,
                    outcome = "truncated-fallback",
                )
            } else {
                logCastRestoreOutcome(
                    saved = saved.tracks.size,
                    local = ep.mediaItemCount,
                    snap = snap != null,
                    outcome = "restored",
                )
            }
        } else {
            if (restoreIndex !in 0 until ep.mediaItemCount) {
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[switchToLocal] restoreIndex=$restoreIndex out of range (count=${ep.mediaItemCount}) — clamped",
                )
            }
            val seat = CastDisconnectHandoff.resolveRestoreSeat(
                snap, saved.currentIndex, restorePos, ep.mediaItemCount,
            )
            if (seat == null) {
                logCastRestoreOutcome(
                    saved = saved.tracks.size,
                    local = ep.mediaItemCount,
                    snap = snap != null,
                    outcome = "seek-miss",
                )
                return
            }
            ep.seekTo(seat.first, seat.second)
            ep.playWhenReady = false
            if (saved.isAutoplayFlags?.any { it } == true) {
                hasLoadedContinuation = true
            }
            logCastRestoreOutcome(
                saved = saved.tracks.size,
                local = ep.mediaItemCount,
                snap = snap != null,
                outcome = "seek",
            )
        }
    }

    private fun logCastRestoreOutcome(
        saved: Int,
        local: Int,
        snap: Boolean,
        outcome: String,
    ) {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cast",
            "restore outcome saved=$saved local=$local snap=$snap result=$outcome",
        )
    }

    private fun reapplyLocalLoudnessAfterCast(ep: androidx.media3.common.Player) {
        val item = try {
            ep.currentMediaItem
        } catch (_: Exception) {
            null
        }
        ReplayGainUtil.applyPlaybackVolume(
            exo = ep,
            userVolume = PlayerHolder.userVolume,
            item = item,
            levelingOn = PlayerHolder.loudnessLevelingEnabled,
            casting = PlayerHolder.isCasting,
            allowLocalFill = PlayerHolder.loudnessOfflineLufsEnabled,
        )
    }

    /**
     * Arm handoff + capture mapped Dual index / approx playhead **before**
     * `Player.stop()`. Called from [CastButtonState.onDisconnectPrepare].
     */
    @VisibleForTesting
    internal fun prepareCastDisconnectHandoff() {
        captureCastDisconnectSnapshot(armManual = true)
    }

    /**
     * Capture Dual index + approx playhead while MediaQueue / RMC are still live.
     * Map miss → no snapshot (never fall back to CastPlayer window index).
     *
     * @param armManual when true, sets [disconnectingManually] (button path).
     *   Session-drop (`remote=false`) passes false so device-switch cleanup
     *   is not mistaken for a user disconnect.
     */
    @VisibleForTesting
    internal fun captureCastDisconnectSnapshot(armManual: Boolean) {
        if (armManual) disconnectingManually = true
        try {
            val exo = PlayerHolder.exoPlayer
            if (exo == null) {
                logCastHandoffSnap(mapped = false, idx = -1, pos = 0L, itemId = null)
                return
            }
            val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
            val itemId = rmc?.mediaStatus?.currentItemId
            val mapped = itemId?.let { mapReceiverItemToDualIndex(exo, it) }
            if (mapped == null) {
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[switchToLocal] prepare handoff: currentItemId=$itemId not mapped — no snapshot",
                )
                logCastHandoffSnap(mapped = false, idx = -1, pos = 0L, itemId = itemId)
                return
            }
            val pos = rmc?.approximateStreamPosition?.coerceAtLeast(0L) ?: 0L
            castDisconnectSnapshot = CastDisconnectSnapshot(
                dualIndex = mapped,
                positionMs = pos,
                currentItemId = itemId,
            )
            if (castDisconnectSaveJob == null) {
                castDisconnectSaveJob = persistenceScope.launch {
                    try {
                        persistenceManager.savePositionOnly(mapped, pos)
                    } catch (_: Exception) {}
                }
            }
            android.util.Log.i(
                "ftpmusic-cast",
                "[switchToLocal] prepare handoff snap idx=$mapped pos=$pos itemId=$itemId armManual=$armManual",
            )
            logCastHandoffSnap(mapped = true, idx = mapped, pos = pos, itemId = itemId)
        } catch (e: Exception) {
            android.util.Log.w(
                "ftpmusic-cast",
                "[switchToLocal] prepare handoff failed: ${e.message}",
            )
            logCastHandoffSnap(mapped = false, idx = -1, pos = 0L, itemId = null)
        }
    }

    private fun logCastHandoffSnap(
        mapped: Boolean,
        idx: Int,
        pos: Long,
        itemId: Int?,
    ) {
        val map = if (mapped) "mapped" else "miss"
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cast",
            "handoff snap $map idx=$idx pos=$pos itemId=${itemId ?: -1}",
        )
    }

    /**
     * Poller persist target: mapped Dual index while casting; skip on handoff
     * or map miss (never CastPlayer window index).
     */
    @VisibleForTesting
    internal fun castPositionPollPersistTarget(player: Player): Pair<Int, Long>? {
        val handoff = CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)
        if (PlayerHolder.isCasting) {
            val exo = PlayerHolder.exoPlayer ?: return null
            val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
            val itemId = rmc?.mediaStatus?.currentItemId
            val mapped = itemId?.let { mapReceiverItemToDualIndex(exo, it) }
            val approx = rmc?.approximateStreamPosition
            return CastDisconnectHandoff.pollerPersistTarget(
                isCasting = true,
                handoffActive = handoff,
                mappedDualIndex = mapped,
                approxPositionMs = approx,
                localIndex = null,
                localPositionMs = 0L,
            )
        }
        return CastDisconnectHandoff.pollerPersistTarget(
            isCasting = false,
            handoffActive = handoff,
            mappedDualIndex = null,
            approxPositionMs = null,
            localIndex = PlayerHolder.exoPlayer?.currentMediaItemIndex,
            localPositionMs = player.currentPosition,
        )
    }

    @VisibleForTesting
    internal fun isCastHandoffActiveForTest(): Boolean =
        CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)

    @VisibleForTesting
    internal fun setCastHandoffFlagsForTest(switching: Boolean, disconnecting: Boolean) {
        switchingToLocal = switching
        disconnectingManually = disconnecting
    }

    /** Index of the current track IN THE SAVED tracks list. During Cast the
     *  receiver trims played items, so CastPlayer.currentMediaItemIndex is
     *  relative to the receiver's shorter queue — persisting it would restore
     *  the WRONG track on disconnect ("lost the music I was playing"). Map the
     *  receiver's currentItemId to the full local (ExoPlayer) queue instead. */
    @VisibleForTesting
    /**
     * Dual index for Room persistence. While casting, only a mapped Dual index
     * is valid — never substitute CastPlayer's trimmed window index (H1).
     * Map miss returns null so callers skip the write.
     */
    internal fun resolveCurrentIndexForPersistence(player: androidx.media3.common.Player): Int? {
        if (PlayerHolder.isCasting) {
            val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
            val itemId = rmc?.mediaStatus?.currentItemId
            val mapped = itemId?.let { mapReceiverItemToDualIndex(player, it) }
            if (mapped != null) return mapped
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast] currentItemId=$itemId not found in local queue — skip persist index (no window fallback)",
            )
            return null
        }
        return (PlayerHolder.player ?: player).currentMediaItemIndex
    }

    /**
     * Dual index for a live Cast [receiverItemId]: identity match (queueLoad
     * stamped entryId) or customData.entryId after insert-without-itemId.
     */
    @VisibleForTesting
    internal fun mapReceiverItemToDualIndex(player: Player, receiverItemId: Int): Int? =
        resolveLocalIndexFromReceiverId(
            player,
            receiverItemId,
            entryIdHint = resolveCastEntryIdFromReceiverItemId(receiverItemId),
        )

    /** Read Dual entryId from MediaQueue customData for a receiver-assigned itemId. */
    private fun resolveCastEntryIdFromReceiverItemId(receiverItemId: Int): Int? {
        val mq = castMediaQueue ?: return null
        val index = mq.indexOfItemWithId(receiverItemId)
        if (index < 0) return null
        val entryId = mq.getItemAtIndex(index)?.customData?.optInt("entryId", 0) ?: 0
        return entryId.takeIf { it > 0 }
    }

    private fun saveQueueState(src: String = "hot") {
        // Cast→local handoff: avoid persisting TransferCallback's truncated window
        // or a post-stop CastPlayer clock as a full Dual snapshot.
        if (CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)) {
            android.util.Log.d("ftpmusic-cast", "[saveQueueState] skipped src=$src during Cast handoff")
            return
        }
        val player = PlayerHolder.exoPlayer ?: return
        // DualQueue is sole persist SoT (ADR 0067) — Player is projection only.
        // Local and Cast both snapshot Dual so is_priority / is_autoplay / entryIds
        // never length-mismatch a Player-rebuilt track list.
        val (tracks, urls) = playbackManager.buildQueueStateFromDual()
        if (tracks.isEmpty()) return
        val currentIndex = resolveCurrentIndexForPersistence(player) ?: run {
            android.util.Log.d("ftpmusic-cast", "[saveQueueState] skipped src=$src — cast map miss")
            return
        }
        val currentPosition = if (PlayerHolder.isCasting) {
            castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                ?.approximateStreamPosition?.coerceAtLeast(0L)
                ?: 0L
        } else {
            PlayerHolder.player?.currentPosition ?: 0L
        }
        android.util.Log.d(
            "ftpmusic-cast",
            "[saveQueueState] casting=${PlayerHolder.isCasting} tracks=${tracks.size} contextSize=${playbackManager.contextSize} currentIndex=$currentIndex pos=$currentPosition",
        )
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "saveQueueState casting=${PlayerHolder.isCasting} tracks=${tracks.size} contextSize=${playbackManager.contextSize} idx=$currentIndex pos=$currentPosition",
        )
        // F3 / D7: generation captured with the snapshot, before the launch.
        val generation = persistenceManager.nextGeneration()
        scope.launch {
            persistenceManager.save(
                tracks,
                urls,
                currentIndex,
                currentPosition,
                playbackManager.contextSize,
                playbackManager.isPriorityFlags(),
                playbackManager.entryIds(),
                playbackManager.peekNextEntryId(),
                playbackManager.isAutoplayFlags(),
                playbackManager.isLateFlags(),
                generation = generation,
                src = src,
            )
            // savePlayQueue: debounce by 1.5s — cancels previous pending call, fires after idle window.
            // saveQueueStateSync() (onDestroy/onTaskRemoved) bypasses this for guaranteed last-chance persistence.
            saveQueueDebounceJob?.cancel()
            saveQueueDebounceJob = launch {
                delay(1500L)
                try {
                    val ids = tracks.joinToString(",") { it.id }
                    val auth = SubsonicAuthHelper().buildAuthParams(
                        SubsonicCredentials.username,
                        SubsonicCredentials.password,
                    )
                    scrobbleService.savePlayQueue(
                        auth,
                        ids,
                        tracks.getOrNull(currentIndex)?.id,
                        currentPosition,
                    )
                    if (PlayerHolder.queueSaveFailed) {
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-playback",
                            "queueSaveFailed=false",
                        )
                    }
                    PlayerHolder.queueSaveFailed = false
                } catch (_: Exception) {
                    PlayerHolder.queueSaveFailed = true
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playback",
                        "queueSaveFailed=true",
                    )
                }
            }
        }
    }

    /** Last-chance queue persistence for teardown paths. The snapshot is built
     *  synchronously here; the Room write drains async on [persistenceScope]
     *  (with [waitBoundedMs] it blocks up to that long — used ONLY on
     *  [onTaskRemoved], where the process may die right after). The server-side
     *  savePlayQueue flush is always fire-and-forget on ScrobbleService's own
     *  IO scope so no network call can ever run on the main thread here
     *  (an unreachable server would otherwise ANR the teardown). */
    private fun saveQueueStateSync(waitBoundedMs: Long? = null) {
        if (CastDisconnectHandoff.isHandoffActive(switchingToLocal, disconnectingManually)) {
            android.util.Log.d("ftpmusic-cast", "[saveQueueStateSync] skipped during Cast handoff")
            return
        }
        val player = PlayerHolder.exoPlayer ?: return
        // DualQueue sole persist SoT (ADR 0067) — local and Cast.
        val (tracks, urls) = playbackManager.buildQueueStateFromDual()
        if (tracks.isEmpty()) return
        // Full queue loaded — currentMediaItemIndex IS the correct index locally,
        // but during Cast map the receiver's itemId to the full queue (see
        // resolveCurrentIndexForPersistence). Map miss → skip (no window index).
        val currentIndex = resolveCurrentIndexForPersistence(player) ?: run {
            android.util.Log.d("ftpmusic-cast", "[saveQueueStateSync] skipped — cast map miss")
            return
        }
        val currentPosition = if (PlayerHolder.isCasting) {
            castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                ?.approximateStreamPosition?.coerceAtLeast(0L)
                ?: 0L
        } else {
            PlayerHolder.player?.currentPosition ?: 0L
        }
        android.util.Log.d(
            "ftpmusic-cast",
            "[saveQueueStateSync] casting=${PlayerHolder.isCasting} tracks=${tracks.size} contextSize=${playbackManager.contextSize} currentIndex=$currentIndex pos=$currentPosition",
        )
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "saveQueueStateSync casting=${PlayerHolder.isCasting} tracks=${tracks.size} contextSize=${playbackManager.contextSize} idx=$currentIndex pos=$currentPosition",
        )
        // F3 / D7: teardown snapshot is the newest generation.
        val generation = persistenceManager.nextGeneration()
        try {
            if (waitBoundedMs != null) {
                runBlocking {
                    withTimeoutOrNull(waitBoundedMs) {
                        persistenceManager.save(
                            tracks,
                            urls,
                            currentIndex,
                            currentPosition,
                            playbackManager.contextSize,
                            playbackManager.isPriorityFlags(),
                            playbackManager.entryIds(),
                            playbackManager.peekNextEntryId(),
                            playbackManager.isAutoplayFlags(),
                            playbackManager.isLateFlags(),
                            generation = generation,
                            src = "teardown",
                        )
                    }
                }
            } else {
                persistenceScope.launch {
                    try {
                        persistenceManager.save(
                            tracks,
                            urls,
                            currentIndex,
                            currentPosition,
                            playbackManager.contextSize,
                            playbackManager.isPriorityFlags(),
                            playbackManager.entryIds(),
                            playbackManager.peekNextEntryId(),
                            playbackManager.isAutoplayFlags(),
                            playbackManager.isLateFlags(),
                            generation = generation,
                            src = "teardown",
                        )
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
        // Server flush — fire-and-forget on ScrobbleService's own scope; the
        // local queue is already safe, and saveQueueState retries the flush
        // on the next queue change.
        try {
            val ids = tracks.joinToString(",") { it.id }
            val auth = SubsonicAuthHelper().buildAuthParams(
                SubsonicCredentials.username,
                SubsonicCredentials.password,
            )
            scrobbleService.savePlayQueue(
                auth,
                ids,
                tracks.getOrNull(currentIndex)?.id,
                currentPosition,
            )
        } catch (_: Exception) {}
    }

    private fun requestAudioFocus() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setOnAudioFocusChangeListener { focusChange ->
                    when (focusChange) {
                        AudioManager.AUDIOFOCUS_LOSS -> PlayerHolder.player?.pause()
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> PlayerHolder.player?.pause()
                        AudioManager.AUDIOFOCUS_GAIN -> PlayerHolder.player?.play()
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { /* lower volume */ }
                    }
                }
                .build()
            audioFocusRequest?.let { audioManager.requestAudioFocus(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                { /* deprecated listener */ },
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
    }

    private fun abandonAudioFocus() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }

    /** Rebuild a MediaItem with a fallback mimeType if none is set. */
    @VisibleForTesting
    internal fun ensureMimeType(item: MediaItem): MediaItem {
        val uri = item.localConfiguration?.uri?.toString() ?: return item
        val mimeType = when {
            uri.contains(".mp3", ignoreCase = true) || uri.contains("format=mp3") -> "audio/mpeg"
            uri.contains(".ogg", ignoreCase = true) || uri.contains("format=ogg") -> "audio/ogg"
            uri.contains(".opus", ignoreCase = true) || uri.contains("format=opus") -> "audio/ogg;codecs=opus"
            uri.contains(".flac", ignoreCase = true) || uri.contains("format=flac") -> "audio/flac"
            uri.contains(".aac", ignoreCase = true) || uri.contains("format=aac") -> "audio/aac"
            uri.contains(".m4a", ignoreCase = true) || uri.contains("format=m4a") -> "audio/mp4"
            uri.contains(".wav", ignoreCase = true) || uri.contains("format=wav") -> "audio/wav"
            else -> "audio/mpeg" // safe default
        }
        return MediaItem.Builder()
            .setMediaId(item.mediaId)
            .setUri(item.localConfiguration?.uri ?: Uri.EMPTY)
            .setMimeType(mimeType)
            .setMediaMetadata(item.mediaMetadata)
            .build()
    }

    // ── savePlayQueue debounce ────────────────────────────────────────────
    private var saveQueueDebounceJob: Job? = null

    /** True if the receiver already has items queued (reconnect, not fresh). */
    private fun isReconnectingToExistingSession(): Boolean {
        val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient ?: return false
        val hasQueue = rmc.getMediaQueue()?.itemCount?.let { it > 0 } ?: false
        if (!hasQueue) return false
        android.util.Log.d(
            "ftpmusic-cast",
            "[Cast] isReconnectingToExistingSession: hasQueue=true wasResumed=$sessionWasResumed",
        )
        return sessionWasResumed
    }

    /**
     * Skip receiver queueLoad only for same-device sleep resume when Exo already
     * mirrors DualQueue. Device switches and truncated Exo always reload.
     */
    @VisibleForTesting
    internal fun shouldSkipReceiverQueueLoad(): Boolean {
        if (!isReconnectingToExistingSession()) return false
        val exo = PlayerHolder.exoPlayer?.mediaItemCount ?: 0
        val dual = playbackManager.dualQueueSize
        val match = dual > 0 && exo == dual
        android.util.Log.d(
            "ftpmusic-cast",
            "[Cast] shouldSkipReceiverQueueLoad exo=$exo dual=$dual dualCtx=${playbackManager.contextSize} dualPri=${playbackManager.priorityQueueSize} skip=$match",
        )
        return match
    }

    /** Record Cast deviceId; clear sessionWasResumed when the physical device changes. */
    @VisibleForTesting
    internal fun noteCastDeviceForQueuePolicy(deviceId: String?) {
        if (deviceId == null) return
        sessionWasResumed = CastSessionResumePolicy.onDeviceIdChanged(
            previousId = castSessionDeviceId,
            newId = deviceId,
            current = sessionWasResumed,
        )
        if (castSessionDeviceId != null && castSessionDeviceId != deviceId) {
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast] deviceId change $castSessionDeviceId → $deviceId — force queue reload",
            )
        }
        castSessionDeviceId = deviceId
    }

    /**
     * Rebuild Exo from DualQueue when CastTransferFilter (or a switch gap) left
     * a truncated/stale Exo mirror. No-op when sizes already match or Dual empty.
     */
    @VisibleForTesting
    internal fun ensureExoMatchesDual() {
        val exo = PlayerHolder.exoPlayer ?: return
        val dualSize = playbackManager.dualQueueSize
        val exoCount = exo.mediaItemCount
        val deviceId = castSessionDeviceId ?: castLastDevice?.deviceId
        if (dualSize <= 0) {
            android.util.Log.d(
                "ftpmusic-cast",
                "[ensureExoMatchesDual] dual empty — skip (exo=$exoCount deviceId=$deviceId)",
            )
            return
        }
        if (exoCount == dualSize) return
        android.util.Log.w(
            "ftpmusic-cast",
            "[ensureExoMatchesDual] exo=$exoCount dual=$dualSize (ctx=${playbackManager.contextSize} pri=${playbackManager.priorityQueueSize}) deviceId=$deviceId — rebuilding Exo from DualQueue",
        )
        playbackManager.syncDualQueueToPlayer()
    }

    private var sessionWasResumed: Boolean = false

    /** ID of the track for which we issued a sender-driven advance jump. */
    private var lastAdvanceItemId: String? = null

    /** Maximum remaining time (ms) at which the timer path fires the advance jump.
     *  Path 1 (onStatusUpdated IDLE+FINISHED) cuts no tail; this timer path cuts
     *  at most this much when the event is missed or delayed. */
    @VisibleForTesting
    internal val advanceLeadMs: Long = 800L

    /**
     * Computes the receiver queue operation for preloading the item at [nextIdx]:
     * the existing itemId to remove, and the itemId to insert BEFORE (or
     * INVALID_ITEM_ID to append). Pure logic, unit-tested.
     */
    @VisibleForTesting
    internal fun computePreloadQueueOps(itemIds: List<Int>, nextIdx: Int): Pair<Int, Int>? {
        if (nextIdx < 0 || nextIdx >= itemIds.size) return null
        val existingId = itemIds[nextIdx]
        val insertBeforeId = itemIds.getOrNull(nextIdx + 1) ?: MediaQueueItem.INVALID_ITEM_ID
        return existingId to insertBeforeId
    }

    /**
     * Reconnect resilience decision: does the receiver's current item differ from
     * the local ExoPlayer index? Returns the receiver's current index if a sync
     * is needed, null otherwise. Pure logic, unit-tested.
     *
     * @param remoteCurrentId the receiver's currentItemId (from mediaStatus)
     * @param remoteIds       receiver queue itemIds in order (from getItemIds)
     * @param localIdx        local ExoPlayer currentMediaItemIndex
     */
    @VisibleForTesting
    internal fun computeReconnectSync(remoteCurrentId: Int, remoteIds: List<Int>, localIdx: Int): Int? {
        val remoteIdx = remoteIds.indexOf(remoteCurrentId)
        if (remoteIdx < 0) return null
        return if (remoteIdx != localIdx) remoteIdx else null
    }

    /**
     * True when the Cast SDK holds a session that is actually CONNECTED with a
     * live media client. A non-null `currentCastSession` is NOT enough: the GMS
     * SessionManager can retain a stale/phantom session object mid-teardown
     * (observed 2026-08-27 — "Ignoring session creation result for unknown
     * request"), which would wrongly suppress the empty-timeline detach guard
     * (Edge-08). Requiring `remoteMediaClient != null` additionally excludes a
     * connected-but-idle session with no receiver media (L10).
     */
    private fun hasLiveCastSession(): Boolean = try {
        val s = castCtx?.sessionManager?.currentCastSession
        s?.isConnected == true && s.remoteMediaClient != null
    } catch (_: Exception) {
        false
    }

    /** deviceId of the currently CONNECTED session, or null when none. */
    private fun liveCastSessionDeviceId(): String? = try {
        castCtx?.sessionManager?.currentCastSession
            ?.takeIf { it.isConnected }
            ?.castDevice?.deviceId
    } catch (_: Exception) {
        null
    }

    /** True when a CONNECTED session exists on [targetDeviceId] (M5: the
     *  connect timeout aborts only when the TARGET session never became live —
     *  a surviving session on another device must not suppress it). */
    private fun hasLiveCastSessionOn(targetDeviceId: String?): Boolean =
        targetDeviceId != null && liveCastSessionDeviceId() == targetDeviceId

    /** Bug-A decision: must the MediaSession be detached from CastPlayer NOW?
     * True when the MediaSession is attached to CastPlayer whose timeline is
     * EMPTY while no Cast session exists — RemoteCastPlayer flushes an empty
     * timeline during teardown and MediaSessionImpl's PlayerWrapper crashes
     * with checkState(currentIndex < windowCount) (media3 1.10.1; process
     * deaths 2026-08-24/08-27). Pure logic, unit-tested.
     */
    @VisibleForTesting
    internal fun shouldDetachEmptyTimeline(
        attachedPlayer: Player?,
        castPlayer: Player?,
        castItemCount: Int,
        hasLiveSession: Boolean,
    ): Boolean = attachedPlayer === castPlayer && castPlayer != null && castItemCount == 0 && !hasLiveSession

    /**
     * Bug-B decision: should a manual connect request be ignored because one
     * is already in flight? Serializes double-taps so two teardowns can't
     * race. Pure logic, unit-tested.
     */
    @VisibleForTesting
    internal fun shouldIgnoreConnectRequest(inFlight: Boolean): Boolean = inFlight

    /**
     * Bug-B decision: should the connect timeout abort the attempt? Only when
     * no session became real within the window — a live session means the
     * connect succeeded and the deadline was cleared by the success path.
     * Also abort (do not fail) while the target is mid onSessionStarting.
     * Pure logic, unit-tested.
     */
    @VisibleForTesting
    internal fun shouldAbortConnectTimeout(
        hasLiveSession: Boolean,
        sessionStartingForTarget: Boolean = false,
    ): Boolean = !hasLiveSession && !sessionStartingForTarget

    /** Transient Cast session-end codes that warrant reconnect retry. */
    @VisibleForTesting
    internal fun isTransientCastEndError(error: Int): Boolean =
        error == CAST_END_TIMEOUT || error == CAST_END_APP_NOT_RUNNING

    private fun isSessionStartingOn(targetDeviceId: String?): Boolean =
        targetDeviceId != null && castSessionStartingDeviceId == targetDeviceId

    /**
     * Diagnostic index for transition logs. While casting, prefer the local
     * ExoPlayer index for [mediaId] so CastPlayer window indices do not look
     * like wild jumps in shared diagnostics. When [entryId] is set, match that
     * first so duplicate mediaIds (Play Next of a prior track) resolve correctly.
     */
    @VisibleForTesting
    internal fun transitionLogIndex(
        player: Player?,
        mediaId: String?,
        entryId: Int = 0,
    ): Int? {
        if (mediaId.isNullOrBlank()) return null
        if (PlayerHolder.isCasting) {
            val exo = PlayerHolder.exoPlayer
            if (exo != null && exo.mediaItemCount > 0) {
                if (entryId > 0) {
                    val byEntry = (0 until exo.mediaItemCount).firstOrNull { i ->
                        exo.getMediaItemAt(i).queueEntryId() == entryId
                    }
                    if (byEntry != null) return byEntry
                }
                val local = (0 until exo.mediaItemCount).firstOrNull { i ->
                    exo.getMediaItemAt(i).mediaId == mediaId
                }
                if (local != null) return local
            }
        }
        return player?.currentMediaItemIndex
    }

    /** ID of the last track we preloaded via queueInsert — prevents duplicates. */
    private var lastPreloadedItemId: String? = null

    /**
     * Sender-driven auto-advance via the FAST jump path. Two triggers:
     *
     * Path 1 (event, zero tail cut): onStatusUpdated fires with PLAYER_STATE_IDLE
     *   + IDLE_REASON_FINISHED when the DMR completes the current track. The jump
     *   is issued at the exact natural end — nothing lost.
     *
     * Path 2 (timer, <= 800ms tail cut): the position poller fires when
     *   positionMs + advanceLeadMs >= durationMs (within 800ms of the computed
     *   end). Covers missed/delayed events or slightly-off metadata.
     *
     * Why jump at all: queueLoad preloadTime is a best-effort hint the DMR
     * "will try to honor but not guarantee" — empirically NOT honored on this
     * receiver (server shows next-track fetch only at track end), causing the
     * 5–20s cold-start gap. queueJumpToItem is the same command path as a manual
     * user skip (observed fast) and loads immediately.
     *
     * Guard: only jump when the NEXT item is a different track (not last), and
     * only once per track (lastAdvanceItemId) so both paths can't double-fire.
     * Falls back to the receiver's own autoplay if the jump can't be issued
     * (no rmc, no next item).
     */
    internal fun preloadNextIfNeeded(positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) return
        if (positionMs + advanceLeadMs < durationMs) return
        jumpToNextTrack()
    }

    /**
     * Issue queueJumpToItem to the next queue item via the receiver's itemIds.
     * Shared by the event path (onStatusUpdated) and the timer path
     * (preloadNextIfNeeded). No-op when there is no next item, no session, or
     * the jump was already issued for this track.
     */
    internal fun jumpToNextTrack() {
        val exo = PlayerHolder.exoPlayer ?: return
        val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient ?: return
        // Resolve the CURRENT track from the receiver's itemId — the receiver is
        // ground truth (ADR-0011). Never derive nextIdx from
        // PlayerHolder.player.currentMediaItemIndex during cast: that's the
        // CastPlayer index, which is relative to the receiver's TRIMMED queue
        // (and can be stale/empty when the timeline tracker is desynced), while
        // the local ExoPlayer holds the FULL queue — indexing one with the
        // other jumped the receiver to the WRONG track (phone UI jump + abrupt
        // receiver stop, observed 2026-08-23 on the Soundbar).
        val currentItemId = rmc.mediaStatus?.currentItemId ?: return
        val localIdx = mapReceiverItemToDualIndex(exo, currentItemId) ?: return
        val nextIdx = localIdx + 1
        if (nextIdx >= exo.mediaItemCount) return
        val nextItem = exo.getMediaItemAt(nextIdx) ?: return
        val nextId = nextItem.mediaId ?: return
        if (nextId == lastAdvanceItemId) {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-cast",
                "castAdvance skip=already next=$nextId",
            )
            return
        }

        android.util.Log.d("ftpmusic-cast", "[Cast] advance jump: next=$nextId at index $nextIdx")
        try {
            val nextEntryId = nextItem.queueEntryId()
            val targetItemId = resolveCastReceiverItemId(nextEntryId)
                ?: run {
                    val itemIds = rmc.getMediaQueue()?.getItemIds()?.toList() ?: return
                    when {
                        nextEntryId > 0 && itemIds.contains(nextEntryId) -> nextEntryId
                        else -> itemIds.firstOrNull { it == nextId.hashCode() }
                    }
                } ?: return
            rmc.queueJumpToItem(targetItemId, null)
            // Latch only after a jump is actually issued — a miss must retry.
            lastAdvanceItemId = nextId
            lastPreloadedItemId = nextId
            val preloadedId = rmc.mediaStatus?.preloadedItemId
            android.util.Log.d(
                "ftpmusic-cast",
                "[Cast] advance jump issued: jumpTo=$targetItemId preloadedItemId=$preloadedId",
            )
        } catch (e: Exception) {
            android.util.Log.w("ftpmusic-cast", "[Cast] advance jump failed: ${e.message}")
        }
    }

    /**
     * Load the full ExoPlayer queue to the Cast receiver. Prefers media3's
     * `CastPlayer.setMediaItems` — RemoteCastPlayer converts via
     * [SubsonicMediaItemConverter] (identical receiver items: customData
     * trackId + entryId, preloadTime 45s, itemId = queueEntryId, autoplay) AND
     * populates `CastTimelineTracker`'s contentId→MediaItem map (a missing map
     * resolves the current item to `MediaItem.EMPTY` — blank Now Playing — or
     * an empty timeline: the cast-state-death failure).
     *
     * setMediaItems is only used while `RemoteCastPlayer.isCastSessionAvailable()`
     * — CastPlayerImpl forwards player commands to the LOCAL ExoPlayer until
     * session availability flips (device-switch window, early onSessionStarted).
     * A load routed locally never reaches the receiver. In that window we fall
     * back to the session-direct raw `rmc.queueLoad`, which is immune to the
     * CastPlayer state machine.
     */
    @VisibleForTesting
    internal fun loadFullQueueToReceiver(rmc: RemoteMediaClient) {
        val exoBefore = PlayerHolder.exoPlayer ?: return
        // Snapshot BEFORE ensureExoMatchesDual: a truncated Exo rebuild
        // (ADR-0038 / CastTransferFilter) can seat Exo at CastPlayer position 0.
        val snapIdx = exoBefore.currentMediaItemIndex
        val snapPos = exoBefore.currentPosition.coerceAtLeast(0L)
        val snapPlayWhenReady = exoBefore.playWhenReady
        val shouldPlay = if (partyHostCommander.isPartyActive()) {
            partyHostCommander.sessionIsPlaying() == true
        } else {
            snapPlayWhenReady || PlayerHolder.player?.playWhenReady == true
        }

        ensureExoMatchesDual()
        val exo = PlayerHolder.exoPlayer ?: return
        val allItems = (0 until exo.mediaItemCount).mapNotNull { exo.getMediaItemAt(it) }
        if (allItems.isEmpty()) return
        // Reconnect: mapped receiver currentItemId → ADR-0011 receiver SoT.
        // Fresh connect: use pre-rebuild Exo snap — never PlayerHolder.player
        // after the local→remote delegate switch (reports 0).
        val mappedIdx = rmc.mediaStatus?.currentItemId
            ?.let { mapReceiverItemToDualIndex(exo, it) }
        val startIdx = mappedIdx
            ?: snapIdx.coerceIn(0, allItems.lastIndex)
        val position = if (mappedIdx != null) {
            rmc.approximateStreamPosition.coerceAtLeast(0L)
        } else {
            snapPos
        }
        lastPreloadedItemId = null // Reset for new queue
        lastAdvanceItemId = null // Reset for new queue
        val cp = castPlayer
        if (remoteCastPlayer?.isCastSessionAvailable() == true && cp != null) {
            android.util.Log.d(
                "ftpmusic-cast",
                "[Cast] loadFullQueueToReceiver: ${allItems.size} items via CastPlayer.setMediaItems, startIdx=$startIdx, position=$position play=$shouldPlay",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-cast",
                "loadFullQueue count=${allItems.size} startIdx=$startIdx pos=$position via=CastPlayer",
            )
            cp.setMediaItems(allItems, startIdx, position)
            maybePlayAfterCastLoad(rmc, viaCastPlayer = true, snapWantedPlay = shouldPlay)
        } else {
            // CastPlayer not yet remote (or unavailable) — session-direct load.
            android.util.Log.d(
                "ftpmusic-cast",
                "[Cast] loadFullQueueToReceiver: ${allItems.size} items via raw queueLoad (CastPlayer not remote), startIdx=$startIdx, position=$position play=$shouldPlay",
            )
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-cast",
                "loadFullQueue count=${allItems.size} startIdx=$startIdx pos=$position via=queueLoad",
            )
            val converter = SubsonicMediaItemConverter(castPreferences, secureStorage)
            val queueItems = allItems.map { converter.toMediaQueueItem(it) }.toTypedArray()
            val pending = rmc.queueLoad(
                queueItems,
                startIdx,
                MediaStatus.REPEAT_MODE_REPEAT_OFF,
                position,
                null,
            )
            if (shouldPlay) {
                // Never castPlayer.play() here — session unavailable forwards to local Exo.
                pending.setResultCallback { result ->
                    if (!result.status.isSuccess) return@setResultCallback
                    maybePlayAfterCastLoad(rmc, viaCastPlayer = false, snapWantedPlay = true)
                }
            }
        }
    }

    /**
     * Resume after an accepted Cast queue load. Re-checks party/session and
     * skips when the receiver already started (item autoplay) so PLAY is not
     * issued in the same turn as LOAD on the previous item.
     */
    private fun maybePlayAfterCastLoad(
        rmc: RemoteMediaClient,
        viaCastPlayer: Boolean,
        snapWantedPlay: Boolean,
    ) {
        if (!PlayerHolder.isCasting) return
        val wantPlay = if (partyHostCommander.isPartyActive()) {
            partyHostCommander.sessionIsPlaying() == true
        } else {
            snapWantedPlay
        }
        if (!wantPlay) return
        val state = rmc.mediaStatus?.playerState
        if (state == MediaStatus.PLAYER_STATE_PLAYING ||
            state == MediaStatus.PLAYER_STATE_BUFFERING
        ) {
            return
        }
        if (viaCastPlayer) {
            if (remoteCastPlayer?.isCastSessionAvailable() != true) return
            val cp = castPlayer ?: return
            cp.prepare()
            cp.play()
        } else {
            rmc.play(null)
        }
    }

    /** Last track seen by the receiver-state mirror — drives the once-per-
     *  transition metric log (the mirror polls every 200ms; we only log on
     *  actual receiver transitions). */
    @Volatile
    internal var lastMirrorTrackId: String? = null

    /**
     * Receiver-state mirror: synthesize a [PlaybackState] from the Cast
     * receiver's mediaStatus (currentItemId → local queue index via
     * queueEntryId), receiver position
     * (approximateStreamPosition) and playerState. Returns null when no
     * session/status/current item is resolvable — the position poller then
     * falls back to the player path. This keeps UI/notification live even when
     * media3's CastPlayer timeline is empty/stale (raw-SDK queue loads,
     * session churn, reconnect-to-playing-receiver).
     */
    @VisibleForTesting
    internal fun buildCastSnapshot(): PlaybackState? {
        val exo = PlayerHolder.exoPlayer ?: return null
        val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient ?: return null
        val status = rmc.mediaStatus ?: return null
        val currentItemId = status.currentItemId ?: return null
        val localIdx = mapReceiverItemToDualIndex(exo, currentItemId) ?: return null
        val item = exo.getMediaItemAt(localIdx) ?: return null
        val nextItem = if (localIdx + 1 < exo.mediaItemCount) exo.getMediaItemAt(localIdx + 1) else null
        val receiverPlaying = status.playerState == MediaStatus.PLAYER_STATE_PLAYING ||
            status.playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
            status.playerState == MediaStatus.PLAYER_STATE_LOADING
        val state = PlaybackState.fromCastState(
            item = item,
            nextItem = nextItem,
            prevState = playbackProvider.playbackState.value,
            isPlaying = receiverPlaying,
            positionMs = rmc.approximateStreamPosition,
            index = localIdx,
            queueSize = exo.mediaItemCount,
        )
        // Receiver-transition metric: log once per track change, not per poll.
        // This line is the primary diagnostic for cast-state-death regressions.
        if (state.currentTrackId != lastMirrorTrackId) {
            lastMirrorTrackId = state.currentTrackId
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast mirror] receiver transition → ${state.title} @ local idx $localIdx (pos=${rmc.approximateStreamPosition}ms, playerState=${status.playerState}, queue=${exo.mediaItemCount})",
            )
        }
        return state
    }

    /**
     * Single-listener discipline: [playerListener] lives on EXACTLY ONE player.
     * Removes it from both known players, then attaches to the active one.
     * Prevents duplicate scrobbles/notifications after cast→local switches
     * (the old listenerOnExoPlayer flag was a stale ledger — it only gated
     * addListener and never removed from the inactive player).
     */
    private fun setListenerPlayer(target: Player?) {
        exoPlayer?.removeListener(playerListener)
        castPlayer?.removeListener(playerListener)
        target?.addListener(playerListener)
    }

    /**
     * True when a deferred cast-setup attempt is still valid: the session
     * generation is unchanged AND we are still casting. Guards the retry loop
     * against session churn — a stale attempt could otherwise register
     * callbacks on the NEW session (duplicate queueLoads = audible restart),
     * re-wire the mirror after cleanup cleared it, or run after onDestroy.
     */
    @VisibleForTesting
    internal fun shouldAttemptCastSetup(gen: Int): Boolean = gen == castDisconnectGen && PlayerHolder.isCasting

    /** Bounded retry for the remote-session setup when `remoteMediaClient` is
     *  momentarily unavailable during session churn (EDGE-01/02). */
    @VisibleForTesting
    internal fun setupRemoteCastSessionWithRetry() {
        // Seed the device volume from the Cast session before onDeviceVolumeChanged fires
        PlayerHolder.seedFromSessionVolume(castCtx?.sessionManager?.currentCastSession?.volume)
        playbackProvider.republishAfterCastVolumeSeed()
        startCastHeartbeat()
        var attempts = 0
        val gen = castDisconnectGen
        fun attempt() {
            // Abort when the session churned or cleanup ran while we waited.
            if (!shouldAttemptCastSetup(gen)) {
                android.util.Log.d(
                    "ftpmusic-cast",
                    "[Cast] deferred setup aborted (session generation changed or not casting)",
                )
                return
            }
            val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
            if (rmc != null) {
                setupRemoteCastSession(rmc)
                if (attempts > 0) {
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[Cast] remote session setup completed on retry (attempt ${attempts + 1}/$MAX_CAST_SETUP_RETRIES)",
                    )
                }
            } else if (attempts < MAX_CAST_SETUP_RETRIES) {
                attempts++
                android.util.Log.w(
                    "ftpmusic-cast",
                    "[Cast] remoteMediaClient not ready (attempt $attempts/$MAX_CAST_SETUP_RETRIES) — retrying in 500ms",
                )
                handler.postDelayed({ attempt() }, 500L)
            } else {
                android.util.Log.e(
                    "ftpmusic-cast",
                    "[Cast] remoteMediaClient never became ready after $MAX_CAST_SETUP_RETRIES retries — mirror stays wired, poller falls back to player path",
                )
                // Defensive (E7): keep the receiver-state mirror wired even when
                // retries are exhausted. buildCastSnapshot() self-nulls when the
                // receiver is unavailable, so the poller degrades gracefully
                // instead of drifting on a stale/empty CastPlayer timeline while
                // the receiver keeps playing.
                wireCastStateMirror()
            }
        }
        attempt()
    }

    /** Wire the receiver-state mirror closure into the (singleton) provider.
     *  Called from onSessionStarted, onSessionResumed, and the remote-setup
     *  path — a resume after cleanup must re-wire it or the UI can blank
     *  again while isCasting=true (FIND-04). */
    @VisibleForTesting
    internal fun wireCastStateMirror() {
        playbackProvider.castStateSource = { buildCastSnapshot() }
    }

    /** Full mirror teardown: drop the closure (release the service reference
     *  held by the @Singleton provider) and reset the transition marker so a
     *  reconnect logs a real transition. Called on disconnect cleanup,
     *  switchToLocalPlayback, and onDestroy. */
    @VisibleForTesting
    internal fun clearCastMirror() {
        lastMirrorTrackId = null
        playbackProvider.castStateSource = null
        stopCastHeartbeat()
    }

    /**
     * ADR-0123: while a Cast session is live, periodically call
     * [RemoteMediaClient.requestStatus] to verify the media channel.
     * Soft-fails into [CastButtonState.connectionWeak]; hard end remains
     * SessionManagerListener. Not a non-GMS ICMP/mDNS probe.
     */
    @VisibleForTesting
    internal fun startCastHeartbeat() {
        stopCastHeartbeat()
        CastButtonState.connectionWeak.value = false
        castHeartbeatMissCount = 0
        castHeartbeatAwaitingResult = false
        val runnable = object : Runnable {
            override fun run() {
                tickCastHeartbeat()
                castHeartbeatHandler.postDelayed(this, castHeartbeatIntervalMs)
            }
        }
        castHeartbeatRunnable = runnable
        castHeartbeatHandler.postDelayed(runnable, castHeartbeatIntervalMs)
    }

    @VisibleForTesting
    internal fun stopCastHeartbeat() {
        castHeartbeatRunnable?.let { castHeartbeatHandler.removeCallbacks(it) }
        castHeartbeatRunnable = null
        castHeartbeatAwaitingResult = false
        castHeartbeatMissCount = 0
        CastButtonState.connectionWeak.value = false
    }

    @VisibleForTesting
    internal fun tickCastHeartbeat() {
        if (!PlayerHolder.isCasting) {
            stopCastHeartbeat()
            return
        }
        val rmc = try {
            castCtx?.sessionManager?.currentCastSession
                ?.takeIf { it.isConnected }
                ?.remoteMediaClient
        } catch (_: Exception) {
            null
        }
        if (rmc == null) {
            onCastHeartbeatMiss("no live remoteMediaClient")
            return
        }
        if (castHeartbeatAwaitingResult) {
            onCastHeartbeatMiss("requestStatus timeout")
            return
        }
        castHeartbeatAwaitingResult = true
        val timeout = Runnable {
            if (castHeartbeatAwaitingResult) {
                castHeartbeatAwaitingResult = false
                onCastHeartbeatMiss("requestStatus timeout")
            }
        }
        castHeartbeatHandler.postDelayed(timeout, castHeartbeatTimeoutMs)
        try {
            rmc.requestStatus().setResultCallback { result ->
                castHeartbeatHandler.removeCallbacks(timeout)
                castHeartbeatAwaitingResult = false
                if (result.status.isSuccess) {
                    castHeartbeatMissCount = 0
                    if (CastButtonState.connectionWeak.value) {
                        CastButtonState.connectionWeak.value = false
                        android.util.Log.d("ftpmusic-cast", "[Cast heartbeat] recovered")
                    }
                } else {
                    onCastHeartbeatMiss("requestStatus status=${result.status.statusCode}")
                }
            }
        } catch (e: Exception) {
            castHeartbeatHandler.removeCallbacks(timeout)
            castHeartbeatAwaitingResult = false
            onCastHeartbeatMiss("requestStatus throw: ${e.message}")
        }
    }

    private fun onCastHeartbeatMiss(reason: String) {
        castHeartbeatMissCount++
        android.util.Log.w(
            "ftpmusic-cast",
            "[Cast heartbeat] miss #$castHeartbeatMissCount: $reason",
        )
        if (castHeartbeatMissCount >= castHeartbeatWeakThreshold) {
            CastButtonState.connectionWeak.value = true
        }
    }

    /**
     * Synchronously re-seat the media session's player to ExoPlayer BEFORE the
     * CastPlayer can flush a shrinking/empty timeline during session teardown.
     *
     * MediaSessionImpl's PlayerWrapper crashes with
     * `checkState(currentIndex < windowCount)` when RemoteCastPlayer's timeline
     * shrinks (receiver trim / session end) while the session still holds the
     * old current index — process death observed 2026-08-21 (fixed upstream in
     * media3 1.11; this guards teardown regardless of version). A successful
     * reconnect re-seats back to CastPlayer via onDeviceInfoChanged(remote=true).
     */
    @VisibleForTesting
    internal fun detachCastSessionFromMediaSession() {
        val ep = exoPlayer ?: return
        setListenerPlayer(ep)
        seatSessionPlayer(ep)
        playbackProvider.onPlayerSwitched()
        clearCastMirror()
    }

    /** Register receiver callbacks, load the queue, and wire the state mirror
     *  for a live remote session. Callers: onDeviceInfoChanged(remote=true)
     *  (via [setupRemoteCastSessionWithRetry]). */
    private fun setupRemoteCastSession(rmc: RemoteMediaClient) {
        // Unregister any previous callbacks before registering new ones
        mediaQueueCallback?.let { cb ->
            try {
                castMediaQueue?.unregisterCallback(cb)
            } catch (_: Exception) {}
        }
        rmcCallback?.let { oldCb ->
            try {
                rmc.unregisterCallback(oldCb)
            } catch (_: Exception) {}
        }
        // Only load the full queue if this is a new Cast session,
        // NOT a reconnect after sleep (receiver already has the queue).
        // Cast SDK queue survives on the receiver independently of the sender.
        android.util.Log.d(
            "ftpmusic-cast",
            "[Cast connect] deviceId=$castSessionDeviceId exo=${exoPlayer?.mediaItemCount} dualCtx=${playbackManager.contextSize} dualPri=${playbackManager.priorityQueueSize} dual=${playbackManager.dualQueueSize} reconnect=${isReconnectingToExistingSession()} skipLoad=${shouldSkipReceiverQueueLoad()}",
        )
        // Do NOT ensureExoMatchesDual before a fresh queueLoad — that rebuild uses
        // CastPlayer.currentPosition (0 after seat) and poisons the snap inside
        // loadFullQueueToReceiver. loadFullQueueToReceiver snapshots Exo first.
        if (!shouldSkipReceiverQueueLoad()) {
            val loadGen = castDisconnectGen
            handler.postDelayed({
                if (!shouldAttemptCastSetup(loadGen)) return@postDelayed
                loadFullQueueToReceiver(rmc)
            }, 500L)
        } else {
            // Reconnect: keep Dual Exo mirror without queueLoad (receiver already
            // has the queue). syncDualQueueToPlayer uses approx stream position.
            ensureExoMatchesDual()
            android.util.Log.d("ftpmusic-cast", "[Cast] Reconnecting to existing session — skipping queueLoad")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d("ftpmusic-cast", "skip queueLoad reconnect")
        }
        // Register MediaQueue.Callback for queue change tracking
        val mq = rmc.getMediaQueue() ?: run {
            android.util.Log.w("ftpmusic-cast", "[Cast] setup: receiver MediaQueue is null — skipping queue callbacks")
            return
        }
        castMediaQueue = mq
        val cb = object : MediaQueue.Callback() {
            override fun itemsUpdatedAtIndexes(indexes: IntArray) {
                val remoteIds = mq.getItemIds().toList()
                val localCount = PlayerHolder.exoPlayer?.mediaItemCount ?: 0
                if (remoteIds.size != localCount && remoteIds.isNotEmpty()) {
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[Cast] remote queue size (${remoteIds.size}) != local ($localCount)",
                    )
                    // Phone queue is authoritative — never replace it with
                    // the receiver's (subset) queue. Sync position only.
                    syncReceiverPosition(rmc)
                }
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
        mediaQueueCallback = cb
        // Register RemoteMediaClient.Callback for queue status.
        // NOTE: onStatusUpdated (track-finished event) is intentionally
        // NOT overridden — after a reconnect the receiver may replay a
        // stale IDLE_REASON_FINISHED from before the disconnect, causing
        // an unwanted jump. The timer path (preloadNextIfNeeded, 200ms
        // cadence, 800ms lead) handles transitions reliably; the
        // reconnect sync below realigns local state instead.
        rmcCallback = object : RemoteMediaClient.Callback() {
            override fun onQueueStatusUpdated() {
                val currentItemId = rmc.mediaStatus?.currentItemId ?: return
                android.util.Log.d("ftpmusic-cast", "[Cast] onQueueStatusUpdated: currentItemId=$currentItemId")
                val preloadedId = rmc.mediaStatus?.preloadedItemId
                if (preloadedId != null && preloadedId != MediaQueueItem.INVALID_ITEM_ID) {
                    android.util.Log.d("ftpmusic-cast", "[Cast] receiver preloaded item $preloadedId")
                }
                val remoteIds = rmc.mediaQueue?.getItemIds()?.toList() ?: return
                val exoCount = PlayerHolder.exoPlayer?.mediaItemCount ?: 0
                val dualCount = playbackManager.dualQueueSize
                when (castRemoteSizeAction(remoteIds.size, exoCount, dualCount)) {
                    CastRemoteSizeAction.ReloadReceiver -> {
                        android.util.Log.w(
                            "ftpmusic-cast",
                            "[Cast] remote queue larger than Dual — reload " +
                                "(remote=${remoteIds.size} exo=$exoCount dual=$dualCount)",
                        )
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                            "ftpmusic-cast",
                            "remote queue larger than Dual — reload",
                        )
                        loadFullQueueToReceiver(rmc)
                    }
                    CastRemoteSizeAction.SyncExoOnly -> {
                        // Party Play Next / Add already grew Dual + receiver;
                        // Exo lagged. Sync Exo only — never full Cast reload
                        // (that hiccups the current track).
                        android.util.Log.d(
                            "ftpmusic-cast",
                            "[Cast] remote>exo but Dual ok — sync Exo " +
                                "(remote=${remoteIds.size} exo=$exoCount dual=$dualCount)",
                        )
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-cast",
                            "remote>exo Dual ok — sync Exo only",
                        )
                        ensureExoMatchesDual()
                    }
                    CastRemoteSizeAction.None -> {
                        if (remoteIds.size < exoCount && remoteIds.isNotEmpty()) {
                            // Receiver trims played items — its queue is naturally
                            // smaller. The PHONE queue is authoritative; never
                            // replace it with the receiver's (subset) queue. Just sync
                            // the current position so the timer path computes
                            // nextIdx from the correct local track.
                            syncReceiverPosition(rmc)
                        }
                    }
                }
                val loadingId = rmc.mediaStatus?.loadingItemId
                if (loadingId != MediaStatus.IDLE_REASON_NONE) {
                    android.util.Log.d("ftpmusic-cast", "[Cast] receiver loading item $loadingId")
                }
            }
        }
        rmc.registerCallback(rmcCallback!!)
        // Reconnect resilience: 500ms after session establishment (or
        // resume), the receiver is the ground truth. If it advanced to a
        // different track while we were disconnected, realign the local
        // ExoPlayer queue to the receiver's current item + position so
        // the timer path (preloadNextIfNeeded) computes nextIdx from the
        // CORRECT current track. Without this, a stale local index made
        // the jump fire at the wrong queue position after reconnect.
        handler.postDelayed({
            if (!PlayerHolder.isCasting) return@postDelayed
            val srmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient ?: return@postDelayed
            val status = srmc.mediaStatus ?: return@postDelayed
            val remoteCurrentId = status.currentItemId ?: return@postDelayed
            val remoteIds = srmc.mediaQueue?.getItemIds()?.toList() ?: return@postDelayed
            val localIdx = PlayerHolder.exoPlayer?.currentMediaItemIndex ?: return@postDelayed
            val remoteIdx = computeReconnectSync(remoteCurrentId, remoteIds, localIdx) ?: return@postDelayed
            android.util.Log.w(
                "ftpmusic-cast",
                "[Cast] reconnect sync: remoteIdx=$remoteIdx != localIdx=$localIdx, syncing position to receiver",
            )
            syncReceiverPosition(srmc)
        }, 500L)
        // Wire the receiver-state mirror: the poller reads this every 200ms
        // while casting, so UI/notification stay live even if media3's
        // CastPlayer timeline is empty or events are missed.
        wireCastStateMirror()
    }

    private fun createCustomActionPendingIntent(action: String): PendingIntent {
        val requestCode = action.hashCode()
        return PendingIntent.getBroadcast(
            this,
            requestCode,
            Intent(MediaActionReceiver.ACTION).apply {
                putExtra(MediaActionReceiver.EXTRA_CUSTOM_ACTION, action)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Collect reaction snapshots → PlaybackState extras + session buttons + notif. */
    private fun wireReactionSurfaceUpdates() {
        scope.launch {
            reactionController.reactions.collect { snap ->
                if (snap == null) return@collect
                // ADR-0121: ignore late snaps for a track the player already left.
                val currentId = mediaSession.player.currentMediaItem?.mediaId
                    ?: playbackProvider.playbackState.value.currentTrackId
                if (snap.trackId != currentId) return@collect
                val cur = playbackProvider.playbackState.value
                playbackProvider.updateExtraState(
                    isStarred = snap.isStarred,
                    sleepTimerEndMs = cur.sleepTimerEndMs,
                    downloadedTrackIds = cur.downloadedTrackIds,
                    isDisliked = snap.isDisliked,
                    trackRating = snap.trackRating,
                )
                withContext(Dispatchers.Main.immediate) {
                    if (snap.trackId == mediaSession.player.currentMediaItem?.mediaId) {
                        mediaSessionCallback.refreshReactionSurfaces(mediaSession, snap)
                    }
                    notificationProvider?.notifyChanged()
                }
            }
        }
    }

    /**
     * ADR-0138: refresh Auto browse Queue (+ band folders + root) when Dual mutates.
     * Debounce bursts from Play Next / Add / skip.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun wireAutoQueueBrowseUpdates() {
        scope.launch {
            QueueRevisionTracker.revision
                .debounce(150L)
                .collect {
                    withContext(Dispatchers.Main.immediate) {
                        notifyAutoQueueBrowseChildren()
                    }
                }
        }
    }

    /** Party Auto browse: refresh root + Party folder when host state changes. */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun wireAutoPartyBrowseUpdates() {
        scope.launch {
            partySessionController.state
                .debounce(100L)
                .collect {
                    withContext(Dispatchers.Main.immediate) {
                        notifyAutoPartyBrowseChildren()
                    }
                }
        }
    }

    /** ADR-0138: refresh Queue browse after Dual edits or playhead advance. */
    private fun notifyAutoQueueBrowseChildren() {
        try {
            mediaSession.notifyChildrenChanged(AutoBrowseIds.ROOT, Int.MAX_VALUE, null)
            mediaSession.notifyChildrenChanged(AutoBrowseIds.QUEUE, Int.MAX_VALUE, null)
            mediaSession.notifyChildrenChanged(AutoBrowseIds.QUEUE_PRIORITY, Int.MAX_VALUE, null)
            mediaSession.notifyChildrenChanged(AutoBrowseIds.QUEUE_CONTEXT, Int.MAX_VALUE, null)
            mediaSession.notifyChildrenChanged(AutoBrowseIds.QUEUE_AUTOPLAY, Int.MAX_VALUE, null)
            mediaSession.notifyChildrenChanged(AutoBrowseIds.QUEUE_LATE, Int.MAX_VALUE, null)
        } catch (e: Exception) {
            android.util.Log.w(
                "ftpmusic",
                "[MediaService] Auto queue notifyChildrenChanged failed: ${e.message}",
            )
        }
    }

    private fun notifyAutoPartyBrowseChildren() {
        try {
            mediaSession.notifyChildrenChanged(AutoBrowseIds.ROOT, Int.MAX_VALUE, null)
            mediaSession.notifyChildrenChanged(AutoBrowseIds.PARTY, Int.MAX_VALUE, null)
        } catch (e: Exception) {
            android.util.Log.w(
                "ftpmusic",
                "[MediaService] Auto party notifyChildrenChanged failed: ${e.message}",
            )
        }
    }

    private fun handleReactionCustomAction(action: String) {
        val current = mediaSession.player.currentMediaItem
        val trackId = current?.mediaId
            ?: playbackProvider.playbackState.value.currentTrackId
            ?: return
        // ADR-0132: gate shade/QS reactions the same as MediaSessionCallback.
        if (AutoBrowseIds.isRadioMediaId(trackId) ||
            current?.mediaMetadata?.extras?.getString("type") == "radio"
        ) {
            return
        }
        scope.launch {
            try {
                // Emit via controller only — wireReactionSurfaceUpdates owns refresh.
                when (action) {
                    MediaSessionReactionCommands.ACTION_LIKE ->
                        reactionController.toggleLike(trackId)

                    MediaSessionReactionCommands.ACTION_DISLIKE ->
                        reactionController.toggleDislike(trackId)

                    else -> return@launch
                }
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic", "[MediaService] reaction action failed: ${e.message}")
            }
        }
    }

    /**
     * Previous past sticky CT corpses after process death: warm the process
     * registry from Room (bounded), then walk on the main thread. Shared by
     * in-app SKIP_PREV and notification [StickyPreviousBridge].
     */
    private fun requestStickyPrevious(player: Player) {
        val from = player.currentMediaItemIndex
        noteTransportAction("SKIP_PREV", from, via = "sticky")
        val priorIds = priorMediaIds(from) { i ->
            runCatching { player.getMediaItemAt(i).mediaId }.getOrNull()
        }
        scope.launch {
            withTimeoutOrNull(STICKY_PREV_WARM_TIMEOUT_MS) {
                warmStickyCtRegistry(priorIds) { id -> downloadManager.isStickyCt(id) }
            }
            withContext(Dispatchers.Main.immediate) {
                seekToPreviousPlayable(player)
            }
        }
    }

    /** ADR-0060 breadcrumb + intent tag for the next SEEK discontinuity. */
    private fun noteTransportAction(action: String, fromIdx: Int, via: String) {
        PlayerHolder.lastTransportAction = action
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-playback",
            "transport action=$action fromIdx=$fromIdx via=$via",
        )
    }

    /**
     * Arm the sleep timer at [endMs] (epoch ms). Service-owned enforcement:
     * cancels any prior job, then pauses playback and clears the persisted
     * end timestamp when the deadline hits. An already-expired deadline is
     * treated as a cancel (clears stale state).
     */
    @VisibleForTesting
    internal fun armSleepTimer(endMs: Long) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        if (endMs <= System.currentTimeMillis()) {
            PlayerHolder.sleepTimerEndMs = 0L
            persistPlaybackState()
            return
        }
        PlayerHolder.sleepTimerEndMs = endMs
        sleepTimerJob = scope.launch {
            val remaining = endMs - System.currentTimeMillis()
            if (remaining > 0) delay(remaining)
            // Pause local player (CastPlayer.pause() pauses the receiver too).
            try {
                PlayerHolder.player?.pause()
            } catch (_: Exception) {}
            PlayerHolder.sleepTimerEndMs = 0L
            persistPlaybackState()
            sleepTimerJob = null
        }
    }

    /** Cancel any armed sleep timer and clear its persisted state. */
    @VisibleForTesting
    internal fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        PlayerHolder.sleepTimerEndMs = 0L
        persistPlaybackState()
    }

    /**
     * Focus loss and headset unplug pause Exo only. While a party is live that
     * leaves the session `playing`, and the heartbeat resumes the speaker.
     * Duck never arrives here — Exo lowers gain without changing playWhenReady.
     */
    @VisibleForTesting
    internal fun onPartyExternalPause(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) return
        if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS &&
            reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
        ) {
            return
        }
        if (!::partyHostCommander.isInitialized || !partyHostCommander.isPartyActive()) return
        val pos = PlayerHolder.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val via = if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
            "noisy"
        } else {
            "focus"
        }
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-party",
            "control op=pause via=$via pos=$pos",
        )
        partyHostCommander.pause(pos)
    }

    /**
     * Session player is a [PartySessionTransportPlayer] over the raw Exo/Cast
     * player so a Media3 scrub can CAS. [PlayerHolder] stays the raw player so
     * party apply can seek without a second CAS. Unwrap before identity checks
     * against [castPlayer] (empty-timeline detach).
     */
    @VisibleForTesting
    internal fun seatSessionPlayer(raw: Player) {
        if (!::mediaSession.isInitialized) return
        val delegate = unwrapSessionPlayer(raw) ?: return
        mediaSession.player = if (::partyHostCommander.isInitialized) {
            PartySessionTransportPlayer(delegate, partyHostCommander)
        } else {
            delegate
        }
    }

    @VisibleForTesting
    internal fun unwrapSessionPlayer(player: Player?): Player? =
        (player as? PartySessionTransportPlayer)?.delegate ?: player

    /**
     * Routes UI playback controls to the active player. Extracted from the
     * setControlCallback closure so it is directly unit-testable.
     *
     * PLAY_PAUSE never switches the session player mid-cast: swapping
     * mediaSession.player to ExoPlayer while the receiver plays detaches the
     * session from the cast route (two audio sources, diverged state). An idle
     * cast player with 0 items instead re-loads the queue THROUGH CastPlayer
     * (populates media3's timeline tracker) so state recovers in place.
     */
    @VisibleForTesting
    internal fun handlePlaybackControl(control: PlaybackControl) {
        val player = PlayerHolder.player ?: return
        // Party live: CAS + host-immediate apply (C6b). Volume also CAS-mirrors (C9).
        if (partyHostCommander.isPartyActive()) {
            when (control) {
                PlaybackControl.PLAY_PAUSE -> {
                    // Local: the icon is Exo isPlaying, so a silent session must play.
                    // Cast: session first — a lagging Cast player must not flip the receiver.
                    val sessionPlaying = partyHostCommander.sessionIsPlaying()
                    val shouldPause = shouldPausePartyPlayPause(
                        casting = PlayerHolder.isCasting,
                        sessionPlaying = sessionPlaying,
                        playerIsPlaying = player.isPlaying,
                    )
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "control op=${if (shouldPause) "pause" else "play"} via=np " +
                            "sessionPlaying=$sessionPlaying playerPlaying=${player.isPlaying}",
                    )
                    if (shouldPause) {
                        partyHostCommander.pause(player.currentPosition.coerceAtLeast(0L))
                    } else {
                        A2dpSpeakerHold.clear()
                        partyHostCommander.play()
                    }
                    return
                }
                PlaybackControl.SKIP_NEXT -> {
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "control op=skip via=np",
                    )
                    partyHostCommander.skip()
                    return
                }
                PlaybackControl.SKIP_PREV -> {
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "control op=previous via=np",
                    )
                    partyHostCommander.previous()
                    return
                }
                is PlaybackControl.SEEK_TO -> {
                    val duration = player.duration.takeIf { it > 0 } ?: return
                    val pos = (control.fraction.coerceIn(0f, 1f) * duration).toLong()
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "control op=seek via=np pos=$pos",
                    )
                    partyHostCommander.seek(pos)
                    return
                }
                is PlaybackControl.SET_VOLUME -> {
                    // Fall through to local apply, then CAS so SPA Now mirrors app.
                    // (Handled after local SET_VOLUME block via partyVolumeCas.)
                }
                else -> {
                    // sleep / speed / repeat stay local
                }
            }
        }
        when (control) {
            PlaybackControl.PLAY_PAUSE -> {
                if (!player.isPlaying) A2dpSpeakerHold.clear()
                android.util.Log.d(
                    "ftpmusic",
                    "[PLAY_PAUSE] player=${player::class.simpleName} isPlaying=${player.isPlaying} state=${player.playbackState} casting=${PlayerHolder.isCasting}",
                )
                // N1-C: a burst paused on the failed run. Resuming must move past
                // it — never retry the item that just failed 8+ times.
                if (burstPaused) {
                    val fromIdx = player.currentMediaItemIndex
                    playerErrorCount = 0
                    sourceErrorCircuit = sourceErrorCircuit.onSuccessfulPlay()
                    missingAlbumRun.clear()
                    autoSkipBurst.clear()
                    burstPaused = false
                    PlayerHolder.playbackErrorAutoSkipInFlight = false
                    // After REMOVE_TERMINAL the current item is already the survivor —
                    // only seek forward when still parked on a sticky id.
                    val count = player.mediaItemCount
                    val mediaIdAt = { i: Int ->
                        runCatching { player.getMediaItemAt(i).mediaId }.getOrNull()
                    }
                    val isSticky = { id: String -> StickyUnplayableRegistry.contains(id) }
                    val resumeIdx = findNextPlayableIndex(fromIdx, count, mediaIdAt, isSticky)
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-playback",
                        "autoSkip action=BURST_RESUME fromIdx=$fromIdx " +
                            "resumeIdx=${resumeIdx ?: "end"}",
                    )
                    when {
                        resumeIdx == null -> {
                            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                                "ftpmusic-playback",
                                "autoSkip action=BURST_RESUME_END fromIdx=$fromIdx",
                            )
                            player.stop()
                        }
                        resumeIdx != fromIdx -> {
                            player.seekTo(resumeIdx, 0L)
                            resumeAfterSkip(player)
                        }
                        else -> resumeAfterSkip(player)
                    }
                    return
                }
                if (player.playbackState == Player.STATE_IDLE) {
                    if (PlayerHolder.isCasting && player.mediaItemCount == 0) {
                        val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                        if (rmc != null) {
                            android.util.Log.w(
                                "ftpmusic-cast",
                                "[PLAY_PAUSE] CastPlayer idle with 0 items — reloading queue through CastPlayer",
                            )
                            loadFullQueueToReceiver(rmc)
                        } else {
                            // Session in the reconnect retry window (isCasting
                            // stale-true, rmc null): re-attempt the remote setup
                            // so the queue load fires when the session returns —
                            // the old ExoPlayer-swap self-heal is gone by design.
                            android.util.Log.w(
                                "ftpmusic-cast",
                                "[PLAY_PAUSE] cast idle with 0 items and no session — re-attempting remote setup",
                            )
                            setupRemoteCastSessionWithRetry()
                        }
                    }
                    player.prepare()
                    player.play()
                } else if (player.isPlaying) {
                    player.pause()
                } else {
                    player.play()
                }
            }

            PlaybackControl.SKIP_NEXT -> {
                val fromIdx = player.currentMediaItemIndex
                if (PlayerHolder.isCasting) {
                    noteTransportAction("SKIP_NEXT", fromIdx, via = "cast")
                    try {
                        castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                            ?.queueNext(null)
                    } catch (_: Exception) {
                        player.seekToNextMediaItem()
                    }
                } else {
                    noteTransportAction("SKIP_NEXT", fromIdx, via = "control")
                    player.seekToNextMediaItem()
                }
            }

            PlaybackControl.SKIP_PREV -> {
                val fromIdx = player.currentMediaItemIndex
                if (PlayerHolder.isCasting) {
                    noteTransportAction("SKIP_PREV", fromIdx, via = "cast")
                    try {
                        castCtx?.sessionManager?.currentCastSession?.remoteMediaClient
                            ?.queuePrev(null)
                    } catch (_: Exception) {
                        seekToPreviousPlayable(player)
                    }
                } else {
                    // requestStickyPrevious logs transport via=sticky
                    requestStickyPrevious(player)
                }
            }

            is PlaybackControl.SEEK_TO -> {
                // N1: an explicit in-app seek is user intent and clears the run
                // before the coalescer (a dropped/coalesced seek still counts).
                resetPlaybackErrorTrackers(src = "user-seek")
                noteTransportAction("SEEK_TO", player.currentMediaItemIndex, via = "control")
                // Serialize seeks: coalesce rapid fast-forwards so a stale
                // fraction can't land in the wrong track after a seek-triggered
                // transition. No clamping — end-of-track skip is intentional.
                val target = seekCoalescer.request(control.fraction) ?: return
                performSeek(player, target)
            }

            PlaybackControl.REPEAT_TOGGLE -> {
                val next = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                player.repeatMode = next
            }

            PlaybackControl.SHUFFLE_TOGGLE -> {
                val enabled = !player.shuffleModeEnabled
                player.shuffleModeEnabled = enabled
            }

            PlaybackControl.SPEED_TOGGLE -> {
                val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                val current = player.playbackParameters.speed
                val nextIndex = (speeds.indexOfFirst { it == current } + 1) % speeds.size
                val next = speeds[nextIndex]
                player.playbackParameters = PlaybackParameters(next)
            }

            is PlaybackControl.SET_VOLUME -> {
                if (PlayerHolder.isCasting) {
                    // Track the value we're sending so fromPlayer() shows it while
                    // the device confirms asynchronously (ramps can take 2+ seconds).
                    // Timestamp drives the 3s expiry in MediaSessionPlaybackProvider's
                    // position poller: if no confirmation arrives (network drop),
                    // pending reverts to the last confirmed castVolume.
                    PlayerHolder.pendingCastVolume = control.volume
                    PlayerHolder.pendingCastVolumeTimestamp = System.currentTimeMillis()
                    // Only dispatch to Cast SDK if an active CastSession exists.
                    // During session transitions (device switch, reconnect),
                    // currentCastSession may be null — skip the dispatch
                    // rather than letting the SDK throw.
                    val castSession = try {
                        com.google.android.gms.cast.framework.CastContext.getSharedInstance(this)
                            .sessionManager.currentCastSession
                    } catch (_: Exception) {
                        null
                    }
                    if (castSession != null) {
                        try {
                            castSession.volume = control.volume.toDouble()
                        } catch (_: Exception) {}
                    }
                } else {
                    PlayerHolder.userVolume = control.volume
                    ReplayGainUtil.applyPlaybackVolume(
                        exo = exoPlayer,
                        userVolume = control.volume,
                        item = player.currentMediaItem,
                        levelingOn = PlayerHolder.loudnessLevelingEnabled,
                        casting = false,
                        allowLocalFill = PlayerHolder.loudnessOfflineLufsEnabled,
                    )
                }
                // C9: mirror host gain into session so SPA Now slider tracks the app.
                if (partyHostCommander.isPartyActive()) {
                    partyHostCommander.setVolume(control.volume)
                }
            }

            is PlaybackControl.SLEEP_TIMER_ARM -> armSleepTimer(control.endMs)

            PlaybackControl.SLEEP_TIMER_CANCEL -> cancelSleepTimer()
        }
    }

    /**
     * Sync the local ExoPlayer's CURRENT POSITION from the Cast receiver —
     * WITHOUT touching the local queue items. The phone queue is authoritative
     * and must never be replaced by the receiver's (smaller, post-advance)
     * queue. Maps the receiver's currentItemId to the local index via the
     * queueEntryId mapping used in SubsonicMediaItemConverter, then seeks
     * ExoPlayer to that index +
     * the receiver's approximate stream position.
     */
    @VisibleForTesting
    internal fun syncReceiverPosition(rmc: RemoteMediaClient) {
        val ep = PlayerHolder.exoPlayer ?: return
        val currentItemId = rmc.mediaStatus?.currentItemId ?: return
        val localIdx = mapReceiverItemToDualIndex(ep, currentItemId) ?: return
        val positionMs = rmc.approximateStreamPosition
        android.util.Log.d(
            "ftpmusic-cast",
            "[Cast] syncReceiverPosition: localIdx=$localIdx pos=$positionMs (queue untouched)",
        )
        ep.seekTo(localIdx, positionMs)
    }

    /**
     * @deprecated Replaces the local queue with the receiver's (subset) queue.
     * The phone queue is authoritative; use [syncReceiverPosition] instead.
     * Kept only for reference/rollback.
     */
    @Deprecated("Phone queue is authoritative — use syncReceiverPosition")
    private fun syncRemoteQueueToLocal(rmc: RemoteMediaClient) {
        val mq = castMediaQueue ?: return
        val ep = PlayerHolder.exoPlayer ?: return
        val converter = SubsonicMediaItemConverter(castPreferences, secureStorage)
        val itemIds = mq.getItemIds() ?: return
        if (itemIds.isEmpty()) return

        val localItems = itemIds.toList().mapNotNull { id ->
            val queueItem = mq.getItemAtIndex(id) ?: return@mapNotNull null
            val mediaItem = converter.toMediaItem(queueItem)
            // Defensive: skip items with no URI — their localConfiguration is null,
            // which would NPE in DefaultMediaSourceFactory if set on ExoPlayer.
            if (mediaItem.localConfiguration?.uri == null) return@mapNotNull null
            mediaItem
        }
        if (localItems.isEmpty()) return

        val currentItemId = rmc.mediaStatus?.currentItemId ?: return
        val currentIdx = itemIds.indexOf(currentItemId).coerceAtLeast(0)
        val positionMs = rmc.approximateStreamPosition

        ep.setMediaItems(localItems, currentIdx, positionMs)
        android.util.Log.d("ftpmusic-cast", "[Cast] syncRemoteQueueToLocal: ${localItems.size} items, idx=$currentIdx")
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cast",
            "syncRemoteQueueToLocal count=${localItems.size} idx=$currentIdx",
        )
    }

    /**
     * Push local queue changes to the Cast receiver during Cast.
     * Called by PlaybackManager via castQueueListener callback.
     */
    @VisibleForTesting
    internal fun syncLocalToRemote(action: CastQueueAction) {
        val rmc = castCtx?.sessionManager?.currentCastSession?.remoteMediaClient ?: return
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cast",
            "syncLocalToRemote action=${castQueueActionDiag(action)}",
        )
        if (action is CastQueueAction.ClearAndPlay && action.mediaItems.isNotEmpty()) {
            lastPreloadedItemId = null
            lastAdvanceItemId = null
            // Invalidate any deferred loadFullQueueToReceiver (500ms) so it
            // cannot overwrite this ClearAndPlay seating.
            castDisconnectGen++
        }
        val converter = SubsonicMediaItemConverter(castPreferences, secureStorage)
        val revision = playbackManager.getLastQueueSnapshot()?.revision ?: 0L
        // CP-7: prune+append must share one optimistic revision — chain remove
        // then insert and emit a single final castAck. Running both through the
        // generic executor would overwrite `pending` and commit on the first ack.
        if (action is CastQueueAction.RemoveThenAddAll) {
            syncRemoveThenAddAll(rmc, converter, revision, action)
            return
        }
        var pending: com.google.android.gms.common.api.PendingResult<*>? = null
        var skipAck = action is CastQueueAction.JumpTo
        var playerReplaceSuccess = false
        CastQueueCommandExecutor(
            toQueueItem = converter::toMediaQueueItem,
            toInsertQueueItem = converter::toMediaQueueItemForInsert,
        ).execute(
            action,
            object : CastQueueReceiver {
                override val itemIds: Set<Int>
                    get() = castMediaQueue?.getItemIds()?.toSet().orEmpty()

                override fun receiverItemId(entryId: Int): Int? =
                    resolveCastReceiverItemId(entryId)

                override fun insert(item: MediaQueueItem, beforeItemId: Int) {
                    pending = rmc.queueInsertItems(arrayOf(item), beforeItemId, null)
                }

                override fun insertAll(items: Array<MediaQueueItem>, beforeItemId: Int) {
                    if (items.isEmpty()) return
                    pending = rmc.queueInsertItems(items, beforeItemId, null)
                }

                override fun remove(itemId: Int) {
                    pending = rmc.queueRemoveItems(intArrayOf(itemId), null)
                }

                override fun removeAll(itemIds: IntArray) {
                    if (itemIds.isEmpty()) return
                    pending = rmc.queueRemoveItems(itemIds, null)
                }

                override fun move(itemId: Int, beforeItemId: Int) {
                    pending = rmc.queueReorderItems(intArrayOf(itemId), beforeItemId, null)
                }

                override fun jumpTo(itemId: Int, positionMs: Long) {
                    rmc.queueJumpToItem(itemId, positionMs.coerceAtLeast(0L), null)
                    skipAck = true
                }

                override fun replaceThroughPlayer(
                    items: List<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long,
                ): Boolean {
                    val cp = castPlayer
                    if (remoteCastPlayer?.isCastSessionAvailable() != true || cp == null) return false
                    android.util.Log.d(
                        "ftpmusic-cast",
                        "[Cast] ClearAndPlay: ${items.size} items via CastPlayer.setMediaItems, startIdx=$startIndex, pos=$startPositionMs",
                    )
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-cast",
                        "syncLocalToRemote ClearAndPlay count=${items.size} startIdx=$startIndex pos=$startPositionMs",
                    )
                    cp.setMediaItems(items, startIndex, startPositionMs)
                    playerReplaceSuccess = true
                    return true
                }

                override fun load(items: List<MediaQueueItem>, startIndex: Int, startPositionMs: Long) {
                    pending = rmc.queueLoad(
                        items.toTypedArray(),
                        startIndex,
                        MediaStatus.REPEAT_MODE_REPEAT_OFF,
                        startPositionMs,
                        null,
                    )
                }
            },
        )
        if (skipAck) return
        val captured = pending
        if (captured != null) {
            captured.setResultCallback { result ->
                val ok = result.status.isSuccess
                if (!ok) {
                    android.util.Log.w(
                        "ftpmusic-cast",
                        "[Cast] syncLocalToRemote fail action=${castQueueActionDiag(action)} " +
                            "status=${result.status.statusCode} ${result.status.statusMessage}",
                    )
                }
                ackCastCommand(revision, ok)
            }
        } else if (playerReplaceSuccess || action is CastQueueAction.ClearAndPlay) {
            ackCastCommand(revision, true)
        } else {
            // Missing remote item: local already mutated; commit.
            ackCastCommand(revision, true)
        }
    }

    /**
     * Dual queueEntryId → live Cast MediaQueue itemId. Prefers identity match
     * (queueLoad stamped entryId). Falls back to customData.entryId for items
     * inserted without a sender-assigned itemId.
     */
    private fun resolveCastReceiverItemId(entryId: Int): Int? {
        val mq = castMediaQueue ?: return null
        val ids = mq.getItemIds()?.toList().orEmpty()
        if (entryId in ids) return entryId
        for (i in 0 until mq.itemCount) {
            val item = mq.getItemAtIndex(i) ?: continue
            val cd = item.customData ?: continue
            if (cd.optInt("entryId", 0) == entryId) return item.itemId
        }
        return null
    }

    /**
     * CP-7 Cast prune+append: one optimistic revision across remove→insert.
     * Remove failure rolls back without inserting. Empty remove (receiver
     * already trimmed) still holds the snapshot until the insert acks.
     * Insert failure after a successful remove must NOT roll the phone back
     * (receiver already pruned) — reload Dual onto the receiver and commit.
     */
    private fun syncRemoveThenAddAll(
        rmc: RemoteMediaClient,
        converter: SubsonicMediaItemConverter,
        revision: Long,
        action: CastQueueAction.RemoveThenAddAll,
    ) {
        val resolved = action.entryIds.mapNotNull { resolveCastReceiverItemId(it) }.toIntArray()
        fun insertThenAck(removeAlreadyApplied: Boolean) {
            if (action.mediaItems.isEmpty()) {
                ackCastCommand(revision, true)
                return
            }
            val beforeId = action.beforeEntryId?.let { resolveCastReceiverItemId(it) }
                ?: MediaQueueItem.INVALID_ITEM_ID
            val items = action.mediaItems.map(converter::toMediaQueueItemForInsert).toTypedArray()
            val insertPending = rmc.queueInsertItems(items, beforeId, null)
            insertPending.setResultCallback { result ->
                if (result.status.isSuccess) {
                    ackCastCommand(revision, true)
                    return@setResultCallback
                }
                if (removeAlreadyApplied) {
                    // Phone Dual/Exo already hold the intended post-prune+append
                    // queue. Rolling back would put oversized autoplay rows back
                    // on the phone while the receiver stays pruned — worse
                    // divergence. Best-effort queueLoad, then always commit.
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                        "ftpmusic-cast",
                        "RemoveThenAddAll insert failed after remove — " +
                            "healing receiver from Dual revision=$revision",
                    )
                    healReceiverFromDualAfterPartialPrune(rmc, converter) { healOk ->
                        if (!healOk) {
                            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                                "ftpmusic-cast",
                                "RemoveThenAddAll heal incomplete — " +
                                    "committing phone post-prune state revision=$revision",
                            )
                        }
                        ackCastCommand(revision, true)
                    }
                } else {
                    ackCastCommand(revision, false)
                }
            }
        }
        if (resolved.isEmpty()) {
            insertThenAck(removeAlreadyApplied = false)
            return
        }
        val removePending = rmc.queueRemoveItems(resolved, null)
        removePending.setResultCallback { removeResult ->
            if (!removeResult.status.isSuccess) {
                ackCastCommand(revision, false)
                return@setResultCallback
            }
            insertThenAck(removeAlreadyApplied = true)
        }
    }

    private fun ackCastCommand(revision: Long, success: Boolean) {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-cast",
            "castAck revision=$revision success=$success",
        )
        playbackManager.onCastCommandAck(revision, success)
    }

    /**
     * Session-direct [RemoteMediaClient.queueLoad] of the Dual/Exo queue so the
     * heal reports a PendingResult. Prefer this over CastPlayer.setMediaItems
     * when recovering from a partial RemoveThenAddAll.
     */
    private fun healReceiverFromDualAfterPartialPrune(
        rmc: RemoteMediaClient,
        converter: SubsonicMediaItemConverter,
        onDone: (Boolean) -> Unit,
    ) {
        ensureExoMatchesDual()
        val exo = PlayerHolder.exoPlayer
        if (exo == null || exo.mediaItemCount == 0) {
            onDone(false)
            return
        }
        val allItems = (0 until exo.mediaItemCount).mapNotNull { exo.getMediaItemAt(it) }
        if (allItems.isEmpty()) {
            onDone(false)
            return
        }
        val mappedIdx = rmc.mediaStatus?.currentItemId
            ?.let { mapReceiverItemToDualIndex(exo, it) }
        val startIdx = mappedIdx
            ?: exo.currentMediaItemIndex.coerceIn(0, allItems.lastIndex)
        // Same clock as loadFullQueueToReceiver: approx stream position when the
        // receiver playhead maps; never CastPlayer.currentPosition (0 after seat).
        val position = if (mappedIdx != null) {
            rmc.approximateStreamPosition.coerceAtLeast(0L)
        } else {
            PlayerHolder.exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        }
        lastPreloadedItemId = null
        lastAdvanceItemId = null
        val queueItems = allItems.map { converter.toMediaQueueItem(it) }.toTypedArray()
        val healPending = rmc.queueLoad(
            queueItems,
            startIdx,
            MediaStatus.REPEAT_MODE_REPEAT_OFF,
            position,
            null,
        )
        healPending.setResultCallback { result ->
            onDone(result.status.isSuccess)
        }
    }
}

/**
 * MediaSession player while a party is live. Absolute scrubs CAS through the
 * host commander and do not move the delegate; apply remains the writer.
 * Media3's command callback cannot see the target position — returning
 * SKIPPED there would drop the scrub — so the position is taken here.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PartySessionTransportPlayer(
    internal val delegate: Player,
    private val commander: com.lucasdss.ftpmusic.app.party.PartyHostCommander,
) : ForwardingPlayer(delegate) {

    override fun seekTo(positionMs: Long) {
        if (!partyInItemSeek(positionMs)) super.seekTo(positionMs)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (!commander.isPartyActive()) {
            super.seekTo(mediaItemIndex, positionMs)
            return
        }
        if (mediaItemIndex == currentMediaItemIndex) {
            if (partyInItemSeek(positionMs)) return
            super.seekTo(mediaItemIndex, positionMs)
            return
        }
        // Cross-item: CAS playEntry so listen-along follows; do not move the
        // Exo/Cast delegate ahead of the session.
        if (mediaItemIndex !in 0 until mediaItemCount) {
            super.seekTo(mediaItemIndex, positionMs)
            return
        }
        val dualIds = (0 until mediaItemCount).map { getMediaItemAt(it).mediaId }
        val entryId = commander.entryIdAtDualIndex(dualIds, mediaItemIndex)
        if (entryId.isNullOrBlank()) {
            super.seekTo(mediaItemIndex, positionMs)
            return
        }
        commander.playEntry(entryId, positionMs.coerceAtLeast(0L))
    }

    override fun seekToDefaultPosition() {
        if (!partyInItemSeek(0L)) super.seekToDefaultPosition()
    }

    override fun seekBack() {
        val target = (currentPosition - seekBackIncrement).coerceAtLeast(0L)
        if (!partyInItemSeek(target)) super.seekBack()
    }

    override fun seekForward() {
        val trackDuration = duration
        val raw = currentPosition + seekForwardIncrement
        val target = if (trackDuration > 0L) raw.coerceAtMost(trackDuration) else raw
        if (!partyInItemSeek(target)) super.seekForward()
    }

    /**
     * @return true when the party path consumed the seek (CAS, or a no-op when
     * duration is unknown — same gate as Now Playing SEEK_TO).
     */
    private fun partyInItemSeek(positionMs: Long): Boolean {
        if (!commander.isPartyActive()) return false
        val trackDuration = duration
        if (trackDuration <= 0L) return true
        commander.seek(positionMs.coerceIn(0L, trackDuration))
        return true
    }
}
