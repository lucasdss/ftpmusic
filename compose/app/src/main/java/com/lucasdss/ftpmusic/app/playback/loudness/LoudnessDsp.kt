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

    /** True while local leveling is on and not casting. */
    @Volatile
    private var chainArmed: Boolean = false

    fun currentRgLinear(): Float = rgLinear

    /**
     * Arm the PCM chain for the leveling session. Per-track gain changes then
     * update processor state without flipping [isActive] and seeking.
     */
    fun setChainArmed(armed: Boolean) {
        val becameArmed = armed && !chainArmed
        chainArmed = armed
        push()
        if (becameArmed) {
            requestPipelineFlush?.invoke()
        }
    }

    fun attach(
        gain: LoudnessGainAudioProcessor,
        limiter: SoftLimiterAudioProcessor,
    ) {
        gainProcessor = gain
        limiterProcessor = limiter
        push()
    }

    /**
     * Apply ReplayGain linear multiplier. Flush only when a processor becomes
     * newly active and the leveling chain is not already holding it in the sink.
     */
    fun setRgLinear(mult: Float) {
        val next = if (mult.isFinite() && mult > 0f) mult else 1f
        val gainWasActive = chainArmed || abs(rgLinear - 1f) > GAIN_EPS
        val limiterWas = limiterProcessor?.isEnabled() == true ||
            chainArmed ||
            EqualizerController.enabled
        rgLinear = next
        push()
        val gainNowActive = chainArmed || abs(rgLinear - 1f) > GAIN_EPS
        val needLimit = rgLinear > 1f + GAIN_EPS || EqualizerController.enabled
        val limiterNow = chainArmed || needLimit
        if ((!gainWasActive && gainNowActive) || (!limiterWas && limiterNow)) {
            requestPipelineFlush?.invoke()
        }
    }

    /**
     * Re-evaluate limiter when EQ enable flips. Flush is owned by
     * [EqualizerController.setEnabled] because EQ isActive can change while
     * gain/limiter activity stays the same.
     */
    fun onEqualizerEnabledChanged() {
        push()
    }

    private fun push() {
        gainProcessor?.setChainArmed(chainArmed)
        gainProcessor?.setGainLinear(rgLinear)
        // Arm soft limiter for boosts or EQ; attenuation alone does not need it.
        val needLimit = rgLinear > 1f + GAIN_EPS || EqualizerController.enabled
        limiterProcessor?.setEnabled(needLimit)
        limiterProcessor?.setChainArmed(chainArmed || EqualizerController.enabled)
    }

    @VisibleForTesting
    fun resetForTests() {
        gainProcessor = null
        limiterProcessor = null
        requestPipelineFlush = null
        rgLinear = 1f
        chainArmed = false
    }
}
