package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BtAutoplayTipTest {

    private lateinit var storage: SecureStorage

    @Before
    fun setUp() {
        BtResumeEvents.resetForTests()
        BtAutoplayTip.resetPendingForTests()
        storage = mockk(relaxed = true)
        every { storage.get(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN) } returns null
        every { storage.get(SecureStorage.KEY_BT_RESUME_ENABLED) } returns "false"
        every { storage.get(SecureStorage.KEY_CAR_BT_RESUME_ENABLED) } returns null
    }

    @After
    fun tearDown() {
        BtAutoplayTip.resetPendingForTests()
        BtResumeEvents.resetForTests()
    }

    @Test
    fun `maybeOffer when autoplay off and tip unseen`() {
        assertTrue(BtAutoplayTip.maybeOffer(storage, "setup"))
        assertTrue(BtAutoplayTip.pending.value)
        assertTrue(BtResumeEvents.recent().any { it.contains("tip_pending") })
        // Second offer while pending is a no-op.
        assertFalse(BtAutoplayTip.maybeOffer(storage, "a2dp_cold"))
    }

    @Test
    fun `maybeOffer skips when tip already shown`() {
        every { storage.get(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN) } returns "true"
        assertFalse(BtAutoplayTip.maybeOffer(storage, "setup"))
        assertFalse(BtAutoplayTip.pending.value)
    }

    @Test
    fun `maybeOffer skips when autoplay already enabled`() {
        every { storage.get(SecureStorage.KEY_BT_RESUME_ENABLED) } returns "true"
        assertFalse(BtAutoplayTip.maybeOffer(storage, "setup"))
        assertFalse(BtAutoplayTip.pending.value)
    }

    @Test
    fun `markShown clears pending and persists flag`() {
        assertTrue(BtAutoplayTip.maybeOffer(storage, "setup"))
        BtAutoplayTip.markShown(storage)
        assertFalse(BtAutoplayTip.pending.value)
        verify { storage.put(SecureStorage.KEY_BT_AUTOPLAY_TIP_SHOWN, "true") }
    }
}
