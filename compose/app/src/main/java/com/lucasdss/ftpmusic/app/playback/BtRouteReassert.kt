package com.lucasdss.ftpmusic.app.playback

import android.os.Build
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog

/**
 * Resume-independent A2DP route reassert for head-unit AVRCP latch desync.
 *
 * When BT auto-resume is off (or otherwise policy-skipped), Path B never runs
 * `autoplay_rebind`. Some HUs latch PAUSED after a brief `isPlaying=false` flicker
 * while Exo keeps playing. Reasserting [androidx.media3.common.Player.play] only
 * when already audibly playing republishes PLAYING without starting playback for
 * a user who intentionally paused.
 */
object BtRouteReassert {
    /** Debounce key shared with [BtConnectionReceiver.debounceMap]. */
    const val DEBOUNCE_KEY = "route_rebind"

    enum class Outcome {
        SKIP_CASTING,
        SKIP_NOT_PLAYING,
        SKIP_NO_PLAYER,
        SKIP_DEBOUNCED,
        REBOUND,
    }

    /**
     * Pure decision + side effect. [play] is invoked only for [Outcome.REBOUND].
     */
    fun reassertIfPlaying(
        casting: Boolean,
        isPlaying: Boolean,
        playWhenReady: Boolean,
        hasPlayer: Boolean,
        nowMs: Long,
        lastAcceptedAtMsByKey: MutableMap<String, Long>,
        play: () -> Unit,
        sdkInt: Int = Build.VERSION.SDK_INT,
        source: String = BtConnectionReceiver.SOURCE_WARM,
        a2dpOut: Boolean? = null,
        debounceMs: Long = BtResumePolicy.DEBOUNCE_MS,
    ): Outcome {
        val sourceTag = "source=$source"
        val a2dpTag = a2dpOut?.let { " a2dpOut=$it" }.orEmpty()
        if (casting) {
            DiagnosticLog.d(
                "ftpmusic-bt",
                "route_rebind skip casting=true sdk=$sdkInt $sourceTag",
            )
            BtResumeEvents.record("route_skip_casting", "sdk=$sdkInt $sourceTag")
            return Outcome.SKIP_CASTING
        }
        if (!hasPlayer) {
            DiagnosticLog.d(
                "ftpmusic-bt",
                "route_rebind skip no_player sdk=$sdkInt $sourceTag",
            )
            BtResumeEvents.record("route_skip_no_player", "sdk=$sdkInt $sourceTag")
            return Outcome.SKIP_NO_PLAYER
        }
        if (!isPlaying) {
            DiagnosticLog.d(
                "ftpmusic-bt",
                "route_rebind skip isPlaying=false playWhenReady=$playWhenReady " +
                    "sdk=$sdkInt $sourceTag$a2dpTag",
            )
            BtResumeEvents.record(
                "route_skip_paused",
                "sdk=$sdkInt isPlaying=false playWhenReady=$playWhenReady $sourceTag",
            )
            return Outcome.SKIP_NOT_PLAYING
        }
        if (!BtResumePolicy.acceptDebounced(
                key = DEBOUNCE_KEY,
                nowMs = nowMs,
                lastAcceptedAtMsByMac = lastAcceptedAtMsByKey,
                debounceMs = debounceMs,
            )
        ) {
            DiagnosticLog.d(
                "ftpmusic-bt",
                "route_rebind debounced sdk=$sdkInt $sourceTag",
            )
            BtResumeEvents.record("route_rebind_debounced", "sdk=$sdkInt $sourceTag")
            return Outcome.SKIP_DEBOUNCED
        }
        play()
        DiagnosticLog.d(
            "ftpmusic-bt",
            "result=route_rebind sdk=$sdkInt isPlaying=true playWhenReady=$playWhenReady " +
                "$sourceTag$a2dpTag",
        )
        BtResumeEvents.record(
            "route_rebind",
            "sdk=$sdkInt isPlaying=true playWhenReady=$playWhenReady $sourceTag",
        )
        return Outcome.REBOUND
    }

    /** Live [PlayerHolder] probe used by [BtConnectionReceiver.dispatchBtConnect]. */
    fun reassertFromPlayerHolder(
        nowMs: Long = System.currentTimeMillis(),
        lastAcceptedAtMsByKey: MutableMap<String, Long> = BtConnectionReceiver.debounceMap,
        sdkInt: Int = Build.VERSION.SDK_INT,
        source: String = BtConnectionReceiver.SOURCE_WARM,
        a2dpOut: Boolean? = null,
    ): Outcome {
        val player = PlayerHolder.player
        return reassertIfPlaying(
            casting = PlayerHolder.isCasting,
            isPlaying = player?.isPlaying == true,
            playWhenReady = player?.playWhenReady == true,
            hasPlayer = player != null,
            nowMs = nowMs,
            lastAcceptedAtMsByKey = lastAcceptedAtMsByKey,
            play = { player?.play() },
            sdkInt = sdkInt,
            source = source,
            a2dpOut = a2dpOut,
        )
    }
}
