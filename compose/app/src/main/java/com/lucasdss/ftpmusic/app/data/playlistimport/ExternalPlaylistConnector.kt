package com.lucasdss.ftpmusic.app.data.playlistimport

/**
 * OAuth / API connectors for external playlist import (ADR-0171 phase 4).
 * All connectors emit [ImportTrackRef] into the same matcher + pending pipeline
 * as file/paste ingest. YouTube Music has no supported connector — export file only.
 */
interface ExternalPlaylistConnector {
    val sourceHint: ImportTrackRef.SourceHint
    val displayName: String

    /** True when app/user credentials are present and the connector can fetch. */
    fun isConfigured(): Boolean

    /**
     * Fetch a remote playlist as normalized rows.
     * @throws ExternalPlaylistNotConfiguredException when [isConfigured] is false
     * @throws ExternalPlaylistUnsupportedException for sources that stay file-only
     */
    suspend fun fetchPlaylist(remotePlaylistId: String): List<ImportTrackRef>
}

class ExternalPlaylistNotConfiguredException(
    source: String,
    message: String = "$source connector is not configured (add API credentials)",
) : IllegalStateException(message)

class ExternalPlaylistUnsupportedException(
    source: String,
    message: String = "$source playlist API is unsupported; use CSV / text / M3U export",
) : UnsupportedOperationException(message)

/**
 * Spotify Web API connector seam. Requires client id/secret + user OAuth token
 * (not shipped in OSS defaults). When unconfigured, [fetchPlaylist] throws.
 */
class SpotifyPlaylistConnector(
    private val accessTokenProvider: () -> String? = { null },
) : ExternalPlaylistConnector {
    override val sourceHint = ImportTrackRef.SourceHint.SPOTIFY
    override val displayName = "Spotify"

    override fun isConfigured(): Boolean = !accessTokenProvider().isNullOrBlank()

    override suspend fun fetchPlaylist(remotePlaylistId: String): List<ImportTrackRef> {
        if (!isConfigured()) {
            throw ExternalPlaylistNotConfiguredException("Spotify")
        }
        // Wire Spotify Web API GET /playlists/{id}/tracks → ImportTrackRef when
        // credentials exist. Empty until that integration lands.
        return emptyList()
    }
}

/**
 * Apple MusicKit connector seam. Requires developer token + Music User Token.
 */
class AppleMusicPlaylistConnector(
    private val musicUserTokenProvider: () -> String? = { null },
) : ExternalPlaylistConnector {
    override val sourceHint = ImportTrackRef.SourceHint.APPLE
    override val displayName = "Apple Music"

    override fun isConfigured(): Boolean = !musicUserTokenProvider().isNullOrBlank()

    override suspend fun fetchPlaylist(remotePlaylistId: String): List<ImportTrackRef> {
        if (!isConfigured()) {
            throw ExternalPlaylistNotConfiguredException("Apple Music")
        }
        return emptyList()
    }
}

/** YouTube Music: no official playlist API — always file/paste. */
class YoutubeMusicPlaylistConnector : ExternalPlaylistConnector {
    override val sourceHint = ImportTrackRef.SourceHint.YTM
    override val displayName = "YouTube Music"

    override fun isConfigured(): Boolean = false

    override suspend fun fetchPlaylist(remotePlaylistId: String): List<ImportTrackRef> {
        throw ExternalPlaylistUnsupportedException("YouTube Music")
    }
}
