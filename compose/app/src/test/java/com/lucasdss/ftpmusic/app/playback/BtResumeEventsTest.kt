package com.lucasdss.ftpmusic.app.playback

import android.content.Context
import com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BtResumeEventsTest {

    @Before
    fun setUp() {
        BtResumeEvents.resetForTests()
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        BtResumeEvents.resetForTests()
        DiagnosticLog.clear()
    }

    @Test
    fun `record keeps last CAP events`() {
        repeat(BtResumeEvents.CAP + 5) { i ->
            BtResumeEvents.record("reason_$i")
        }
        assertEquals(BtResumeEvents.CAP, BtResumeEvents.size())
        val recent = BtResumeEvents.recent()
        assertTrue(recent.first().contains("reason_5"))
        assertTrue(recent.last().contains("reason_${BtResumeEvents.CAP + 4}"))
    }

    @Test
    fun `snapshotSection empty`() {
        assertTrue(BtResumeEvents.snapshotSection().contains("btResumeEvents=(empty)"))
    }

    @Test
    fun `DiagnosticLog snapshot includes btResumeEvents`() {
        BtResumeEvents.record("allow", "mode=any sdk=36")
        BtResumeEvents.record("Started", "sdk=36")
        val ctx = mockk<Context>(relaxed = true)
        val snap = DiagnosticLog.snapshot(ctx, offline = false, reachable = true)
        assertTrue(snap.contains("btResumeEvents=2"))
        assertTrue(snap.contains("allow"))
        assertTrue(snap.contains("Started"))
    }

    @Test
    fun `bind hydrates and persist writes ring`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_BT_RESUME_EVENTS) } returns
            "2026-01-01T00:00:00Z | allow | mode=any\n2026-01-01T00:00:01Z | Started"
        every { storage.get(SecureStorage.KEY_BT_RESUME_ENABLED) } returns "false"
        every { storage.get(SecureStorage.KEY_BT_RESUME_MODE) } returns "any"
        every { storage.get(SecureStorage.KEY_BT_DEVICE_MACS) } returns null
        every { storage.get(SecureStorage.KEY_BT_IGNORE_REMOTE_STOP) } returns null
        every { storage.get(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN) } returns "false"
        every { storage.get(SecureStorage.KEY_CAR_BT_RESUME_ENABLED) } returns null
        every { storage.get(SecureStorage.KEY_CAR_BT_DEVICE_MACS) } returns null

        BtResumeEvents.bind(storage)
        assertEquals(2, BtResumeEvents.size())
        assertTrue(BtResumeEvents.recent().any { it.contains("allow") })

        BtResumeEvents.record("skip", "enabled=false")
        verify(atLeast = 1) {
            storage.put(
                SecureStorage.KEY_BT_RESUME_EVENTS,
                match { it.contains("skip") && it.contains("allow") },
            )
        }

        val section = BtResumeEvents.snapshotSection(storage)
        assertTrue(section.contains("btResume enabled=false mode=any"))
        assertTrue(section.contains("tipShown=false"))
        assertTrue(section.contains("btResumeEvents=3"))
    }
}
