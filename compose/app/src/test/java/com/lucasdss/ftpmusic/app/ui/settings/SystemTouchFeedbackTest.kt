package com.lucasdss.ftpmusic.app.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTouchFeedbackTest {
    @Test
    fun `explain only when turning player haptics on and system key is off`() {
        assertTrue(SystemTouchFeedback.shouldExplainOnEnable(turningOn = true, stored = 0))
        assertFalse(SystemTouchFeedback.shouldExplainOnEnable(turningOn = false, stored = 0))
        assertFalse(SystemTouchFeedback.shouldExplainOnEnable(turningOn = true, stored = 1))
        assertFalse(SystemTouchFeedback.shouldExplainOnEnable(turningOn = true, stored = null))
    }

    @Test
    fun `subtitle note only while the player toggle is on and the system key is off`() {
        assertTrue(SystemTouchFeedback.systemOffWhileEnabled(playerEnabled = true, stored = 0))
        assertFalse(SystemTouchFeedback.systemOffWhileEnabled(playerEnabled = false, stored = 0))
        assertFalse(SystemTouchFeedback.systemOffWhileEnabled(playerEnabled = true, stored = 1))
        assertFalse(SystemTouchFeedback.systemOffWhileEnabled(playerEnabled = true, stored = null))
    }
}
