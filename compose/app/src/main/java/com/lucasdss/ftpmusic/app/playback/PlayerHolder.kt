package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds a reference to the ExoPlayer so UI-layer code (QueueManager,
 * PlaybackManager) can control playback without passing the Player
 * through every method call.
 *
 * Set by MediaService.onCreate(). Cleared in onDestroy().
 */
object PlayerHolder {
    @Volatile var player: Player? = null

    /** ExoPlayer reference — used for full queue access during Cast */
    @Volatile var exoPlayer: Player? = null

    @Volatile
    var isCasting: Boolean = false

    /** User / party volume 0..1 (slider). Combined with [rgMultiplier] for local Exo. */
    @Volatile
    var userVolume: Float = 1f

    /** Last ReplayGain linear multiplier (1f when off / untagged / casting). */
    @Volatile
    var rgMultiplier: Float = 1f

    /**
     * Loudness leveling preference mirror (Settings). Default [LoudnessMode.OFF]
     * until library tag coverage rises. Legacy boolean callers use
     * [loudnessLevelingEnabled].
     */
    @Volatile
    var loudnessMode: LoudnessMode = LoudnessMode.OFF

    /** True when mode is not [LoudnessMode.OFF]. */
    var loudnessLevelingEnabled: Boolean
        get() = loudnessMode != LoudnessMode.OFF
        set(value) {
            if (value) {
                if (loudnessMode == LoudnessMode.OFF) loudnessMode = LoudnessMode.AUTOMATIC
            } else {
                loudnessMode = LoudnessMode.OFF
            }
        }

    /** When true, apply RG only if the current item has local/cached audio. */
    @Volatile
    var loudnessCachedOnly: Boolean = false

    /** Opt-in: use Room local LUFS fill when OpenSubsonic tags are missing. */
    @Volatile
    var loudnessOfflineLufsEnabled: Boolean = false

    /**
     * Target LUFS for RG remap (−18 RG 2.0 or −23 EBU). Tags and offline LUFS
     * fill stay relative to −18; apply path remaps (no re-scan on target change).
     */
    @Volatile
    var loudnessTargetLufs: Float = LoudnessReference.RG18.lufs

    /**
     * True while the active queue context is an album (journal type `album`).
     * Drives [LoudnessMode.AUTOMATIC] track vs album selection.
     */
    @Volatile
    var loudnessAlbumContext: Boolean = false

    @Volatile
    var castDeviceName: String? = null

    /**
     * Last player error for issue tray / legacy NP sticky (ADR-0094/0095/0120).
     * Sticky across auto-skip until dismiss, expiry, or successful READY after sticky window.
     */
    @Volatile
    var lastPlaybackError: String? = null

    private val _playbackErrorFlow = MutableStateFlow<String?>(null)

    /** Observable mirror of [lastPlaybackError] for [com.lucasdss.ftpmusic.app.ui.issues.AppIssueAggregator]. */
    val playbackErrorFlow: StateFlow<String?> = _playbackErrorFlow.asStateFlow()

    /** Wall-clock ms until which [lastPlaybackError] must not auto-clear (ADR-0095). */
    @Volatile
    var playbackErrorStickyUntilMs: Long = 0L

    /** True while MediaService is mid auto-skip recovery (suppress clear-on-transition). */
    @Volatile
    var playbackErrorAutoSkipInFlight: Boolean = false

    /**
     * True while MediaService is flushing the audio sink with seekTo(current).
     * That SEEK must not reset the auto-skip error circuit as a user seek.
     */
    @Volatile
    var pipelineFlushSeekInFlight: Boolean = false

    /**
     * Last transport that requested a seek (SKIP_PREV/NEXT, SEEK_TO, media button).
     * Consumed once by MediaService onPositionDiscontinuity for Share attribution.
     */
    @Volatile
    var lastTransportAction: String? = null

    /**
     * Optional scheduler for sticky auto-clear (wired by MediaService to main Handler).
     * Unit tests may inject a no-op or immediate runner.
     */
    @Volatile
    var stickyClearScheduler: ((delayMs: Long, action: () -> Unit) -> Unit)? = null

    /** Invoked after sticky error is cleared (expiry or dismiss) so providers can republish. */
    @Volatile
    var onPlaybackErrorCleared: (() -> Unit)? = null

    private var stickyClearGeneration: Int = 0

    fun setPlaybackError(message: String?, stickyMs: Long = PLAYBACK_ERROR_STICKY_MS) {
        stickyClearGeneration++
        val generation = stickyClearGeneration
        lastPlaybackError = message
        _playbackErrorFlow.value = message?.takeIf { it.isNotBlank() }
        playbackErrorStickyUntilMs =
            if (message.isNullOrBlank()) 0L else System.currentTimeMillis() + stickyMs
        if (!message.isNullOrBlank() && stickyMs > 0L) {
            stickyClearScheduler?.invoke(stickyMs) {
                if (generation == stickyClearGeneration) {
                    if (clearPlaybackErrorIfSettled()) {
                        onPlaybackErrorCleared?.invoke()
                    }
                }
            }
        }
    }

    fun dismissPlaybackError() {
        stickyClearGeneration++
        lastPlaybackError = null
        _playbackErrorFlow.value = null
        playbackErrorStickyUntilMs = 0L
        playbackErrorAutoSkipInFlight = false
        onPlaybackErrorCleared?.invoke()
    }

    /** Clear only when sticky window elapsed and not mid auto-skip. */
    fun clearPlaybackErrorIfSettled(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastPlaybackError == null) return false
        if (playbackErrorAutoSkipInFlight) return false
        if (nowMs < playbackErrorStickyUntilMs) return false
        lastPlaybackError = null
        _playbackErrorFlow.value = null
        playbackErrorStickyUntilMs = 0L
        return true
    }

    const val PLAYBACK_ERROR_STICKY_MS = 8_000L

    @Volatile
    var castVolume: Float = 0f

    /** Last known Cast device volume read from CastSession (0.0–1.0). */
    @Volatile
    var castDeviceVolume: Float = 0.5f

    /** Last device volume sent via Cast SDK — not yet confirmed. */
    @Volatile
    var pendingCastVolume: Float? = null

    /** Timestamp (ms) when pendingCastVolume was last written. Used by the
     *  position poller to expire stale pending values (3s) when the Cast
     *  device never confirms (network drop, receiver off). */
    @Volatile
    var pendingCastVolumeTimestamp: Long = 0L

    /** Whether the Cast receiver device is muted. Updated from onDeviceVolumeChanged. */
    @Volatile
    var castDeviceMuted: Boolean = false

    /** Seed both confirmed-volume fields from a CastSession.volume (0.0–1.0).
     *  Ignores null / negative (session not ready). */
    fun seedFromSessionVolume(vol: Double?) {
        if (vol != null && vol >= 0.0) {
            castVolume = vol.toFloat()
            castDeviceVolume = vol.toFloat()
        }
    }

    /** Sleep timer end timestamp (ms). Persisted across process death via queue_state.
     *  Set by PlaybackViewModel.startSleepTimer(), read by MediaService for persistence. */
    @Volatile
    var sleepTimerEndMs: Long = 0L

    /** True when the last savePlayQueue API call failed (server unreachable, etc.).
     *  Reset to false on next successful save. Used by PlaybackState.isQueueSynced. */
    @Volatile
    var queueSaveFailed: Boolean = false
}
