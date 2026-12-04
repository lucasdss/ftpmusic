package com.lucasdss.ftpmusic.app.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHapticsPolicyTest {
    @Test
    fun `enabled follows the appearance toggle only`() {
        assertTrue(PlayerHapticsPolicy.enabled(true))
        assertFalse(PlayerHapticsPolicy.enabled(false))
    }

    @Test
    fun `minute crossing fires selection`() {
        val kind = PlayerHapticsPolicy.minuteCrossingKind(0.1f, 0.5f, 180_000L)
        assertEquals(PlayerHapticsPolicy.Kind.Selection, kind)
    }

    @Test
    fun `same minute no tick`() {
        assertNull(PlayerHapticsPolicy.minuteCrossingKind(0.1f, 0.2f, 180_000L))
    }

    @Test
    fun `multi minute jump fires one selection`() {
        assertEquals(
            PlayerHapticsPolicy.Kind.Selection,
            PlayerHapticsPolicy.minuteCrossingKind(0f, 1f, 180_000L),
        )
    }

    @Test
    fun `sixty second track ticks only on the exact minute`() {
        assertNull(PlayerHapticsPolicy.minuteCrossingKind(0.9f, 0.999f, 60_000L))
    }

    @Test
    fun `sixty second track end crosses a minute`() {
        assertEquals(
            PlayerHapticsPolicy.Kind.Selection,
            PlayerHapticsPolicy.minuteCrossingKind(0.9f, 1f, 60_000L),
        )
    }

    @Test
    fun `short track halfway fires selection`() {
        assertEquals(
            PlayerHapticsPolicy.Kind.Selection,
            PlayerHapticsPolicy.minuteCrossingKind(0.4f, 0.6f, 45_000L),
        )
    }

    @Test
    fun `short track below halfway is silent`() {
        assertNull(PlayerHapticsPolicy.minuteCrossingKind(0.1f, 0.4f, 45_000L))
    }

    @Test
    fun `short track full drag fires one selection`() {
        assertEquals(
            PlayerHapticsPolicy.Kind.Selection,
            PlayerHapticsPolicy.dragKind(0f, 1f, 45_000L),
        )
    }

    @Test
    fun `non positive duration has no tick`() {
        assertNull(PlayerHapticsPolicy.minuteCrossingKind(0f, 1f, 0L))
        assertNull(PlayerHapticsPolicy.minuteCrossingKind(0f, 1f, -1L))
        assertNull(PlayerHapticsPolicy.dragKind(0f, 1f, 0L))
    }

    @Test
    fun `boundary heavy at ends`() {
        assertEquals(PlayerHapticsPolicy.Kind.ImpactHeavy, PlayerHapticsPolicy.boundaryKind(0f))
        assertEquals(PlayerHapticsPolicy.Kind.ImpactHeavy, PlayerHapticsPolicy.boundaryKind(0.001f))
        assertEquals(PlayerHapticsPolicy.Kind.ImpactHeavy, PlayerHapticsPolicy.boundaryKind(0.999f))
        assertEquals(PlayerHapticsPolicy.Kind.ImpactHeavy, PlayerHapticsPolicy.boundaryKind(1f))
    }

    @Test
    fun `boundary just outside the zone is null`() {
        assertNull(PlayerHapticsPolicy.boundaryKind(0.002f))
        assertNull(PlayerHapticsPolicy.boundaryKind(0.998f))
        assertNull(PlayerHapticsPolicy.boundaryKind(0.5f))
    }

    @Test
    fun `boundary coerces out of range fractions`() {
        assertEquals(PlayerHapticsPolicy.Kind.ImpactHeavy, PlayerHapticsPolicy.boundaryKind(-0.1f))
        assertEquals(PlayerHapticsPolicy.Kind.ImpactHeavy, PlayerHapticsPolicy.boundaryKind(1.5f))
    }

    @Test
    fun `staying inside the zone does not re-enter`() {
        assertNull(PlayerHapticsPolicy.boundaryEntryKind(0f, 0.0005f))
    }

    @Test
    fun `tap that starts in the zone is not an entry`() {
        assertNull(PlayerHapticsPolicy.boundaryEntryKind(0.9995f, 1f))
    }

    @Test
    fun `end zone suppresses the tick on the same event`() {
        assertEquals(
            PlayerHapticsPolicy.Kind.ImpactHeavy,
            PlayerHapticsPolicy.dragKind(0.1f, 1f, 180_000L),
        )
    }

    @Test
    fun `shouldFire false when kind null`() {
        assertFalse(PlayerHapticsPolicy.shouldFire(true, null))
    }

    @Test
    fun `shouldFire false when toggle off`() {
        assertFalse(
            PlayerHapticsPolicy.shouldFire(false, PlayerHapticsPolicy.Kind.Selection),
        )
    }

    @Test
    fun `impact light and impact heavy do not share a haptic type`() {
        assertNotEquals(
            PlayerHapticsPolicy.effect(PlayerHapticsPolicy.Kind.ImpactLight),
            PlayerHapticsPolicy.effect(PlayerHapticsPolicy.Kind.ImpactHeavy),
        )
    }

    @Test
    fun `selection confirm and threshold map to distinct types`() {
        assertEquals(
            PlayerHapticsPolicy.Effect.SegmentFrequentTick,
            PlayerHapticsPolicy.effect(PlayerHapticsPolicy.Kind.Selection),
        )
        assertEquals(
            PlayerHapticsPolicy.Effect.Confirm,
            PlayerHapticsPolicy.effect(PlayerHapticsPolicy.playPauseKind()),
        )
        assertEquals(
            PlayerHapticsPolicy.Effect.GestureThresholdActivate,
            PlayerHapticsPolicy.effect(PlayerHapticsPolicy.Kind.ImpactHeavy),
        )
    }
}
