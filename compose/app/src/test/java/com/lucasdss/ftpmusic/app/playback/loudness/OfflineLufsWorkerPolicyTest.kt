package com.lucasdss.ftpmusic.app.playback.loudness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Documents the WorkManager continuation policy without spinning Robolectric WM.
 * Continuation requires rows leaving the workset (fill or 0 dB sentinel) and a
 * full batch — not only successful LUFS fills.
 */
class OfflineLufsWorkerPolicyTest {
    @Test
    fun `reenqueue when retired rows and full batch`() {
        fun shouldContinue(
            ok: Int,
            failed: Int,
            batchSize: Int,
            batchCap: Int = 8,
            enabled: Boolean = true,
        ): Boolean {
            val retired = ok + failed
            return enabled && retired > 0 && batchSize >= batchCap
        }

        assertFalse(shouldContinue(ok = 0, failed = 0, batchSize = 8))
        assertTrue(shouldContinue(ok = 0, failed = 8, batchSize = 8))
        assertFalse(shouldContinue(ok = 3, failed = 0, batchSize = 3))
        assertTrue(shouldContinue(ok = 2, failed = 0, batchSize = 8))
        assertTrue(shouldContinue(ok = 1, failed = 7, batchSize = 8))
        assertFalse(shouldContinue(ok = 8, failed = 0, batchSize = 8, enabled = false))
    }

    @Test
    fun `continuation must REPLACE not KEEP while unique work still running`() {
        // Documents OfflineLufsScheduler.enqueue(replaceExisting=true) contract:
        // KEEP while RUNNING is a silent no-op → scan stuck after first batch.
        fun policyForContinuation(fromWorker: Boolean): String =
            if (fromWorker) "REPLACE" else "KEEP"
        assertEquals("REPLACE", policyForContinuation(fromWorker = true))
        assertEquals("KEEP", policyForContinuation(fromWorker = false))
    }
}
