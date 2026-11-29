package com.lucasdss.ftpmusic.app.party

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyActiveFenceTest {
    @Test
    fun nativeBlockedWhenActiveUnlessNodeApplying() {
        val fence = PartyActiveFence()
        assertTrue(fence.allowNativeMutation())
        fence.setActive(true)
        assertFalse(fence.allowNativeMutation())
        val result = fence.runAsNode {
            assertTrue(fence.allowNativeMutation())
            42
        }
        assertEqualsLike(42, result)
        assertFalse(fence.allowNativeMutation())
        fence.setActive(false)
        assertTrue(fence.allowNativeMutation())
    }

    private fun assertEqualsLike(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
