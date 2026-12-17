package com.lucasdss.ftpmusic.app.data.cover

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemedCoverArtPreferenceTest {

    @Test
    fun `default is off when unset`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_THEMED_COVER_ART) } returns null
        val pref = ThemedCoverArtPreference(storage)
        assertFalse(pref.current())
    }

    @Test
    fun `reads saved true`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_THEMED_COVER_ART) } returns "true"
        val pref = ThemedCoverArtPreference(storage)
        assertTrue(pref.current())
    }

    @Test
    fun `set persists and updates flow`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_THEMED_COVER_ART) } returns null
        every { storage.put(SecureStorage.KEY_THEMED_COVER_ART, "true") } returns true
        val pref = ThemedCoverArtPreference(storage)
        assertTrue(pref.set(true))
        assertTrue(pref.current())
        verify { storage.put(SecureStorage.KEY_THEMED_COVER_ART, "true") }
    }

    @Test
    fun `set fails closed when put returns false`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_THEMED_COVER_ART) } returns null
        every { storage.put(SecureStorage.KEY_THEMED_COVER_ART, "true") } returns false
        val pref = ThemedCoverArtPreference(storage)
        assertFalse(pref.set(true))
        assertFalse(pref.current())
    }

    @Test
    fun `same value skips put when already stored`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_THEMED_COVER_ART) } returns "false"
        val pref = ThemedCoverArtPreference(storage)
        assertTrue(pref.set(false))
        verify(exactly = 0) { storage.put(any(), any()) }
        assertEquals(false, pref.current())
    }

    @Test
    fun `enabled StateFlow mirrors current`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_THEMED_COVER_ART) } returns null
        every { storage.put(SecureStorage.KEY_THEMED_COVER_ART, "true") } returns true
        val pref = ThemedCoverArtPreference(storage)
        assertFalse(pref.enabled.value)
        assertTrue(pref.set(true))
        assertTrue(pref.enabled.value)
    }

    @Test
    fun `garbage stored value defaults off`() {
        val storage = mockk<SecureStorage>(relaxed = true)
        every { storage.get(SecureStorage.KEY_THEMED_COVER_ART) } returns "yes"
        val pref = ThemedCoverArtPreference(storage)
        assertFalse(pref.current())
    }
}
