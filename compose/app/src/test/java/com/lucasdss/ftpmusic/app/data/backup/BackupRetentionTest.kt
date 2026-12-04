package com.lucasdss.ftpmusic.app.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupRetentionTest {
    @Test
    fun `manual date name is not a generation`() {
        assertNull(BackupRetention.epochOf("ftpmusic-backup-20261204.zip"))
    }

    @Test
    fun `keeps the newest epoch even when it is older than the window`() {
        val names = listOf(
            "ftpmusic-backup-1000000000000.zip",
            "ftpmusic-backup-1000000001000.zip",
            "notes.zip",
        )
        val drop = BackupRetention.namesToDelete(
            names = names,
            nowMs = 1000000001000 + 40L * BackupRetention.DAY_MS,
            days = 14,
        )
        assertEquals(listOf("ftpmusic-backup-1000000000000.zip"), drop)
    }

    @Test
    fun `does not delete the file just written`() {
        val names = listOf(
            "ftpmusic-backup-2000000000000.zip",
            "ftpmusic-backup-1000000000000.zip",
        )
        val drop = BackupRetention.namesToDelete(
            names = names,
            nowMs = 1000000000000 + 40L * BackupRetention.DAY_MS,
            days = 14,
            protectEpoch = 1000000000000,
        )
        assertEquals(emptyList<String>(), drop)
    }

    @Test
    fun `days clamp`() {
        assertEquals(1, BackupRetention.clampDays(0))
        assertEquals(90, BackupRetention.clampDays(400))
        assertEquals(14, BackupRetention.clampDays(14))
    }
}
