package com.lucasdss.ftpmusic.app.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Now Playing / mini chrome preferences (ADR-0183).
 * Seek style applies to NP interactive scrub and mini display-only strip.
 * Mini never seeks (ADR-0070).
 */
enum class PlayerSeekStyle(val key: String) {
    Waveform("waveform"),
    GradientLinear("gradient_linear"),
    CapsuleThin("capsule_thin"),
    AppleCapsule("apple_capsule"),
    ;

    companion object {
        fun fromKey(raw: String?): PlayerSeekStyle =
            entries.firstOrNull { it.key == raw } ?: Waveform
    }
}

data class PlayerChromePrefs(
    val seekStyle: PlayerSeekStyle = PlayerSeekStyle.Waveform,
    val showSleepTimer: Boolean = true,
    val showLyricsChip: Boolean = true,
    val showReactionsAndRating: Boolean = true,
) {
    companion object {
        val DEFAULT = PlayerChromePrefs()
    }
}

val LocalPlayerChromePrefs = staticCompositionLocalOf { PlayerChromePrefs.DEFAULT }
