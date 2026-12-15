package com.lucasdss.ftpmusic.app.data.db

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the backup/restore footgun: [AppDatabase.VERSION] must stay in sync
 * with `@Database(version = …)` / exported Room schema JSON.
 */
class AppDatabaseVersionSyncTest {
    @Test
    fun `VERSION matches highest exported Room schema`() {
        val schemasDir = resolveSchemasDir()
        assertTrue("Missing schemas dir: $schemasDir", schemasDir.isDirectory)
        val versions = schemasDir.listFiles()
            ?.mapNotNull { file ->
                file.name.removeSuffix(".json").toIntOrNull()?.takeIf { file.isFile }
            }
            .orEmpty()
        assertTrue("No schema JSON under $schemasDir", versions.isNotEmpty())
        val highest = versions.maxOrNull()!!
        assertEquals(
            "Bump AppDatabase.VERSION when raising @Database(version). Highest schema is $highest.json",
            highest,
            AppDatabase.VERSION,
        )
    }

    private fun resolveSchemasDir(): File {
        val relative = "schemas/com.lucasdss.ftpmusic.app.data.db.AppDatabase"
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(6) {
            val candidate = File(dir, relative)
            if (candidate.isDirectory) return candidate
            val viaApp = File(dir, "app/$relative")
            if (viaApp.isDirectory) return viaApp
            dir = dir?.parentFile
        }
        return File(relative)
    }
}
