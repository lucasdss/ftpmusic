package com.lucasdss.ftpmusic.app.data.cover

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CoverStylePackPreferenceTest {

    private lateinit var catalog: DefaultCollectionCoverCatalog
    private lateinit var storage: SecureStorage

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        catalog = DefaultCollectionCoverCatalog(context)
        storage = mockk(relaxed = true)
    }

    @Test
    fun `blank storage normalizes to classic`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns null
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertEquals("classic", pref.current())
        verify { storage.put(SecureStorage.KEY_COVER_STYLE_PACK, "classic") }
    }

    @Test
    fun `saved anime is preserved`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "anime"
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertEquals("anime", pref.current())
    }

    @Test
    fun `unknown id falls back to classic`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "not-a-pack"
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertEquals("classic", pref.current())
    }

    @Test
    fun `set futuristic updates state`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "classic"
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertTrue(pref.set("futuristic"))
        assertEquals("futuristic", pref.current())
        verify { storage.put(SecureStorage.KEY_COVER_STYLE_PACK, "futuristic") }
    }

    @Test
    fun `whitespace id normalizes to classic`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "   "
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertEquals("classic", pref.current())
        assertEquals("classic", pref.normalize("  "))
    }

    @Test
    fun `set returns false when put fails and leaves state unchanged`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "classic"
        every { storage.put(SecureStorage.KEY_COVER_STYLE_PACK, "futuristic") } returns false
        val pref = CoverStylePackPreference(storage, catalog)
        assertEquals("classic", pref.current())
        assertTrue(!pref.set("futuristic"))
        assertEquals("classic", pref.current())
    }

    @Test
    fun `set unknown id normalizes to classic and writes`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "anime"
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertTrue(pref.set("not-a-pack"))
        assertEquals("classic", pref.current())
        verify { storage.put(SecureStorage.KEY_COVER_STYLE_PACK, "classic") }
    }

    @Test
    fun `set whitespace normalizes to classic`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "anime"
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertTrue(pref.set("  "))
        assertEquals("classic", pref.current())
    }

    @Test
    fun `set same id skips put and still succeeds`() {
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "futuristic"
        every { storage.put(any(), any()) } returns true
        val pref = CoverStylePackPreference(storage, catalog)
        assertEquals("futuristic", pref.current())
        io.mockk.clearMocks(storage, answers = false, recordedCalls = true)
        every { storage.get(SecureStorage.KEY_COVER_STYLE_PACK) } returns "futuristic"
        assertTrue(pref.set("futuristic"))
        assertEquals("futuristic", pref.current())
        verify(exactly = 0) { storage.put(any(), any()) }
    }
}
