package com.lucasdss.ftpmusic.app.playback.loudness

import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController
import kotlin.math.abs

/**
 * Owns the ReplayGain gain + soft-limiter processors on the local Exo sink.
 * ExoPlayer.volume stays at user intent (0..1); [setRgLinear] applies RG in PCM.
 */
@UnstableApi
object LoudnessDsp {
    private const val GAIN_EPS = 0.001f

    @Volatile
    var gainProcessor: LoudnessGainAudioProcessor? = null
        private set

    @Volatile
    var limiterProcessor: SoftLimiterAudioProcessor? = null
        private set

    /** Shared with EQ: Media3 only re-reads isActive on sink flush. */
    @Volatile
    var requestPipelineFlush: (() -> Unit)? = null

    @Volatile
    private var rgLinear: Float = 1f

    fun currentRgLinear(): Float = rgLinear

    fun attach(
        gain: LoudnessGainAudioProcessor,
        limiter: SoftLimiterAudioProcessor,
    ) {
        gainProcessor = gain
        limiterProcessor = limiter
        push(flushIfNeeded = false)
    }

    /**
     * Apply ReplayGain linear multiplier. When gain or limiter activity changes,
     * request a single pipeline flush so Media3 picks up [isActive].
     */
    fun setRgLinear(mult: Float) {
        val next = if (mult.isFinite() && mult > 0f) mult else 1f
        rgLinear = next
        push(flushIfNeeded = true)
    }

    /**
     * Re-evaluate limiter when EQ enable flips. Flush is owned by
     * [EqualizerController.setEnabled] because EQ isActive can change while
     * gain/limiter activity stays the same.
     */
    fun onEqualizerEnabledChanged() {
        push(flushIfNeeded = false)
    }

    private fun push(flushIfNeeded: Boolean) {
        val gainWasActive = gainProcessor?.let {
            abs(it.currentGainLinear() - 1f) > GAIN_EPS
        } == true
        val limiterWas = limiterProcessor?.isEnabled() == true

        gainProcessor?.setGainLinear(rgLinear)
        // Arm soft limiter for boosts or EQ; attenuation alone does not need it.
        val needLimit = rgLinear > 1f + GAIN_EPS || EqualizerController.enabled
        limiterProcessor?.setEnabled(needLimit)

        if (!flushIfNeeded) return
        val gainNowActive = abs(rgLinear - 1f) > GAIN_EPS
        val limiterNow = needLimit
        if (gainWasActive != gainNowActive || limiterWas != limiterNow) {
            requestPipelineFlush?.invoke()
        }
    }

    @VisibleForTesting
    fun resetForTests() {
        gainProcessor = null
        limiterProcessor = null
        requestPipelineFlush = null
        rgLinear = 1f
    }
}
