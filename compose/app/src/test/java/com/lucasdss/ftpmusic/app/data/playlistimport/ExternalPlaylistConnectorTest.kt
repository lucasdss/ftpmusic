package com.lucasdss.ftpmusic.app.data.playlistimport

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ExternalPlaylistConnectorTest {

    @Test
    fun `spotify unconfigured throws`() = runTest {
        val c = SpotifyPlaylistConnector { null }
        assertFalse(c.isConfigured())
        try {
            c.fetchPlaylist("pl")
            fail("expected not configured")
        } catch (_: ExternalPlaylistNotConfiguredException) {
        }
    }

    @Test
    fun `spotify configured returns empty list until API wired`() = runTest {
        val c = SpotifyPlaylistConnector { "token" }
        assertTrue(c.isConfigured())
        assertTrue(c.fetchPlaylist("pl").isEmpty())
    }

    @Test
    fun `apple unconfigured throws`() = runTest {
        val c = AppleMusicPlaylistConnector { null }
        assertFalse(c.isConfigured())
        try {
            c.fetchPlaylist("pl")
            fail("expected not configured")
        } catch (_: ExternalPlaylistNotConfiguredException) {
        }
    }

    @Test
    fun `ytm always unsupported`() = runTest {
        val c = YoutubeMusicPlaylistConnector()
        assertFalse(c.isConfigured())
        try {
            c.fetchPlaylist("pl")
            fail("expected unsupported")
        } catch (_: ExternalPlaylistUnsupportedException) {
        }
    }
}
