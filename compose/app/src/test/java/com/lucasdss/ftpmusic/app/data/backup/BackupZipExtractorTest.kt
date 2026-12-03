package com.lucasdss.ftpmusic.app.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupZipExtractorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `extracts normal entries under staging`() {
        val zipBytes = buildZip(
            "manifest.json" to """{"schemaVersion":1}""".toByteArray(),
            "collection_covers/a.png" to byteArrayOf(1, 2, 3),
        )
        val staging = tmp.newFolder("safe")
        val result = BackupZipExtractor.extract(ByteArrayInputStream(zipBytes), staging)
        assertTrue(result is BackupZipExtractor.Result.Ok)
        val root = (result as BackupZipExtractor.Result.Ok).root
        assertTrue(File(root, "manifest.json").isFile)
        assertTrue(File(root, "collection_covers/a.png").isFile)
    }

    @Test
    fun `rejects zip-slip parent path`() {
        val zipBytes = buildZip("../evil.txt" to "pwned".toByteArray())
        val staging = tmp.newFolder("stage")
        val result = BackupZipExtractor.extract(ByteArrayInputStream(zipBytes), staging)
        assertTrue(result is BackupZipExtractor.Result.Failed)
        assertTrue((result as BackupZipExtractor.Result.Failed).message.contains("Unsafe"))
    }

    @Test
    fun `rejects absolute-style escape after trim`() {
        // Leading slash is trimmed; nested ".." still rejected.
        val zipBytes = buildZip("/foo/../../outside.txt" to "x".toByteArray())
        val staging = tmp.newFolder("stage2")
        val result = BackupZipExtractor.extract(ByteArrayInputStream(zipBytes), staging)
        assertTrue(result is BackupZipExtractor.Result.Failed)
    }

    @Test
    fun `rejects oversized uncompressed payload`() {
        val zipBytes = buildZip("big.bin" to ByteArray(64) { 1 })
        val staging = tmp.newFolder("stage3")
        val result = BackupZipExtractor.extract(
            ByteArrayInputStream(zipBytes),
            staging,
            maxTotalUncompressedBytes = 32L,
        )
        assertTrue(result is BackupZipExtractor.Result.Failed)
        assertTrue(
            (result as BackupZipExtractor.Result.Failed).message.contains("size limit"),
        )
        assertEquals(512L * 1024L * 1024L, BackupZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES)
    }

    private fun buildZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
