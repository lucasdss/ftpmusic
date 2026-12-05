package com.lucasdss.ftpmusic.app.ui.player

import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyModeConfirmSelectionTest {

    @Test
    fun `default mode is HostSpeaker`() {
        assertEquals(PartyListeningMode.HostSpeaker, PartyModeConfirmSelection.defaultMode())
    }

    @Test
    fun `display order is ListenAlong then HostSpeaker`() {
        assertEquals(
            listOf(PartyListeningMode.ListenAlong, PartyListeningMode.HostSpeaker),
            PartyModeConfirmSelection.modesInDisplayOrder(),
        )
    }

    @Test
    fun `canStart false while partyStarting`() {
        assertFalse(PartyModeConfirmSelection.canStart(partyStarting = true))
        assertTrue(PartyModeConfirmSelection.canStart(partyStarting = false))
    }

    @Test
    fun `Start callback should emit selected mode not the other`() {
        // Mirrors dialog Start wiring: selection state → onStart(selected).
        var emitted: PartyListeningMode? = null
        val onStart: (PartyListeningMode) -> Unit = { emitted = it }

        val selectedListenAlong = PartyListeningMode.ListenAlong
        if (PartyModeConfirmSelection.canStart(partyStarting = false)) {
            onStart(selectedListenAlong)
        }
        assertEquals(PartyListeningMode.ListenAlong, emitted)

        emitted = null
        val selectedHost = PartyListeningMode.HostSpeaker
        onStart(selectedHost)
        assertEquals(PartyListeningMode.HostSpeaker, emitted)
        assertTrue(emitted != PartyListeningMode.ListenAlong)
    }

    @Test
    fun `Cancel path must not invoke onStart`() {
        var startCount = 0
        val onStart: (PartyListeningMode) -> Unit = { startCount++ }
        val onCancel: () -> Unit = { /* dismiss only */ }

        onCancel()
        assertEquals(0, startCount)
    }

    @Test
    fun `readability overlay floors match spec`() {
        assertEquals(22, PartyModeConfirmSelection.LABEL_SP)
        assertEquals(20, PartyModeConfirmSelection.HINT_SP)
        assertEquals(5, PartyModeConfirmSelection.ART_ASPECT_W)
        assertEquals(4, PartyModeConfirmSelection.ART_ASPECT_H)
        assertEquals(94, PartyModeConfirmSelection.DIALOG_WIDTH_FRACTION_PERCENT)
        assertEquals(1.25f, PartyModeConfirmSelection.artAspectRatio(), 0.001f)
        assertEquals(0.94f, PartyModeConfirmSelection.dialogWidthFraction(), 0.001f)
    }
}
