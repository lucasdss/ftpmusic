package com.lucasdss.ftpmusic.app.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupManifestTest {

    @Test
    fun `json round trip preserves download ids`() {
        val original = BackupManifest(
            schemaVersion = 1,
            appVersion = "2.3.1",
            roomDbVersion = 73,
            createdAt = 1_700_000_000_000L,
            includeSecrets = true,
            downloadedTrackIds = listOf("t1", "t2"),
        )
        val parsed = BackupManifest.fromJson(original.toJson().toString())
        assertEquals(original, parsed)
    }

    @Test
    fun `refuse newer room db version`() {
        val manifest = BackupManifest(
            schemaVersion = 1,
            appVersion = "9.0.0",
            roomDbVersion = 99,
            createdAt = 0L,
            includeSecrets = false,
            downloadedTrackIds = emptyList(),
        )
        val result = validateManifestForRestore(manifest, currentRoomVersion = 73)
        assertTrue(result is BackupValidation.Failed)
        assertTrue((result as BackupValidation.Failed).reason.contains("newer"))
    }

    @Test
    fun `accept older or equal room db version`() {
        val manifest = BackupManifest(
            schemaVersion = 1,
            appVersion = "2.0.0",
            roomDbVersion = 70,
            createdAt = 0L,
            includeSecrets = false,
            downloadedTrackIds = listOf("a"),
        )
        val result = validateManifestForRestore(manifest, currentRoomVersion = 73)
        assertTrue(result is BackupValidation.Ok)
    }

    @Test
    fun `refuse unsupported schema`() {
        val manifest = BackupManifest(
            schemaVersion = 99,
            appVersion = "x",
            roomDbVersion = 73,
            createdAt = 0L,
            includeSecrets = false,
            downloadedTrackIds = emptyList(),
        )
        val result = validateManifestForRestore(manifest, currentRoomVersion = 73)
        assertTrue(result is BackupValidation.Failed)
    }
}
