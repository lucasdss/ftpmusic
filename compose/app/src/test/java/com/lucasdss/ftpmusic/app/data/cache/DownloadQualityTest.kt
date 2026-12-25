package com.lucasdss.ftpmusic.app.data.cache

import com.lucasdss.ftpmusic.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQualityTest {

    @Test fun `key round-trips through fromKeyOrNull`() {
        for (q in DownloadQuality.entries) {
            assertEquals(q, DownloadQuality.fromKeyOrNull(q.key))
            assertEquals(q, DownloadQuality.fromKey(q.key))
        }
    }

    @Test fun `null blank and unknown keys fall back to Original`() {
        assertEquals(DownloadQuality.ORIGINAL, DownloadQuality.DEFAULT)
        assertEquals(DownloadQuality.ORIGINAL, DownloadQuality.fromKey(null))
        assertEquals(DownloadQuality.ORIGINAL, DownloadQuality.fromKey(""))
        assertEquals(DownloadQuality.ORIGINAL, DownloadQuality.fromKey("bogus"))
        assertEquals(DownloadQuality.ORIGINAL, DownloadQuality.fromKey("HIGH"))
        assertEquals(DownloadQuality.ORIGINAL, DownloadQuality.fromKey(" lossless "))
        assertNull(DownloadQuality.fromKeyOrNull(null))
        assertNull(DownloadQuality.fromKeyOrNull("bogus"))
    }

    @Test fun `rank ordering is strict Original gt High gt Standard gt Saver`() {
        assertEquals(4, DownloadQuality.ORIGINAL.rank)
        assertEquals(3, DownloadQuality.HIGH.rank)
        assertEquals(2, DownloadQuality.STANDARD.rank)
        assertEquals(1, DownloadQuality.SAVER.rank)
        assertTrue(
            DownloadQuality.ORIGINAL.rank > DownloadQuality.HIGH.rank &&
                DownloadQuality.HIGH.rank > DownloadQuality.STANDARD.rank &&
                DownloadQuality.STANDARD.rank > DownloadQuality.SAVER.rank,
        )
    }

    @Test fun `maxBitRate mapping`() {
        assertNull(DownloadQuality.ORIGINAL.maxBitRate)
        assertEquals(320, DownloadQuality.HIGH.maxBitRate)
        assertEquals(160, DownloadQuality.STANDARD.maxBitRate)
        assertEquals(96, DownloadQuality.SAVER.maxBitRate)
        assertEquals("high", DownloadQuality.HIGH.key)
    }

    @Test fun `every level has distinct labels and hints`() {
        assertEquals(4, DownloadQuality.entries.map { it.labelRes }.toSet().size)
        assertEquals(4, DownloadQuality.entries.map { it.hintRes }.toSet().size)
        for (q in DownloadQuality.entries) {
            assertNotNull(q.labelRes)
            assertNotNull(q.hintRes)
        }
        assertEquals(R.string.settings_download_quality_original, DownloadQuality.ORIGINAL.labelRes)
        assertEquals(R.string.settings_download_quality_saver_hint, DownloadQuality.SAVER.hintRes)
    }
}
