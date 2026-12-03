package com.lucasdss.ftpmusic.app.ui.player

import com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** ADR-0183: seek style resolution and key parsing. */
class PlayerSeekBarTest {

    @Test
    fun `waveform with empty peaks falls back to gradient`() {
        assertEquals(
            PlayerSeekStyle.GradientLinear,
            resolveEffectiveSeekStyle(PlayerSeekStyle.Waveform, emptyList()),
        )
    }

    @Test
    fun `waveform with peaks stays waveform`() {
        assertEquals(
            PlayerSeekStyle.Waveform,
            resolveEffectiveSeekStyle(PlayerSeekStyle.Waveform, listOf(0.2f, 0.8f)),
        )
    }

    @Test
    fun `non-waveform styles ignore peak emptiness`() {
        assertEquals(
            PlayerSeekStyle.AppleCapsule,
            resolveEffectiveSeekStyle(PlayerSeekStyle.AppleCapsule, emptyList()),
        )
        assertEquals(
            PlayerSeekStyle.CapsuleThin,
            resolveEffectiveSeekStyle(PlayerSeekStyle.CapsuleThin, emptyList()),
        )
        assertEquals(
            PlayerSeekStyle.GradientLinear,
            resolveEffectiveSeekStyle(PlayerSeekStyle.GradientLinear, emptyList()),
        )
    }

    @Test
    fun `PlayerSeekStyle fromKey defaults unknown to Waveform`() {
        assertEquals(PlayerSeekStyle.Waveform, PlayerSeekStyle.fromKey(null))
        assertEquals(PlayerSeekStyle.Waveform, PlayerSeekStyle.fromKey("nope"))
        assertEquals(PlayerSeekStyle.AppleCapsule, PlayerSeekStyle.fromKey("apple_capsule"))
        assertEquals(PlayerSeekStyle.GradientLinear, PlayerSeekStyle.fromKey("gradient_linear"))
    }
}
