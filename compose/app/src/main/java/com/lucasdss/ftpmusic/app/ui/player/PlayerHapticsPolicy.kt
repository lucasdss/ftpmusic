package com.lucasdss.ftpmusic.app.ui.player

/**
 * Pure haptic decision policy for player scrub and transport.
 * The UI performs [effect] with ViewCompat — no VIBRATE permission, and no
 * second mute for reduce-motion or the system touch-feedback switch.
 */
object PlayerHapticsPolicy {
    enum class Kind { Selection, ImpactLight, ImpactHeavy }

    /** Platform effect. Light and heavy stay distinct. */
    enum class Effect { SegmentFrequentTick, Confirm, GestureThresholdActivate }

    fun enabled(appearanceEnabled: Boolean): Boolean = appearanceEnabled

    /**
     * One selection tick per pointer event.
     * Tracks of at least one minute tick when the integer minute changes.
     * Shorter tracks tick when the playhead crosses halfway.
     */
    fun minuteCrossingKind(prevFraction: Float, nextFraction: Float, durationMs: Long): Kind? {
        if (durationMs <= 0L) return null
        val prev = prevFraction.coerceIn(0f, 1f)
        val next = nextFraction.coerceIn(0f, 1f)
        if (durationMs < 60_000L) {
            val prevHalf = prev >= 0.5f
            val nextHalf = next >= 0.5f
            return if (prevHalf != nextHalf) Kind.Selection else null
        }
        val prevMin = ((prev * durationMs) / 60_000L).toInt()
        val nextMin = ((next * durationMs) / 60_000L).toInt()
        return if (nextMin != prevMin) Kind.Selection else null
    }

    /** Heavy impact while the fraction is in the start or end zone. */
    fun boundaryKind(fraction: Float): Kind? {
        val f = fraction.coerceIn(0f, 1f)
        return if (f <= 0.001f || f >= 0.999f) Kind.ImpactHeavy else null
    }

    /** Heavy impact only on the event that enters the zone from outside it. */
    fun boundaryEntryKind(prevFraction: Float, nextFraction: Float): Kind? {
        val entered = boundaryKind(prevFraction) == null && boundaryKind(nextFraction) != null
        return if (entered) Kind.ImpactHeavy else null
    }

    /**
     * One signal for a scrub move. Entering the end zone wins over a tick
     * on the same event.
     */
    fun dragKind(prevFraction: Float, nextFraction: Float, durationMs: Long): Kind? {
        if (durationMs <= 0L) return null
        return boundaryEntryKind(prevFraction, nextFraction)
            ?: minuteCrossingKind(prevFraction, nextFraction, durationMs)
    }

    fun playPauseKind(): Kind = Kind.ImpactLight

    fun effect(kind: Kind): Effect = when (kind) {
        Kind.Selection -> Effect.SegmentFrequentTick
        Kind.ImpactLight -> Effect.Confirm
        Kind.ImpactHeavy -> Effect.GestureThresholdActivate
    }

    fun shouldFire(appearanceEnabled: Boolean, kind: Kind?): Boolean =
        kind != null && enabled(appearanceEnabled)
}
