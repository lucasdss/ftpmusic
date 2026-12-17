package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuousPlayLoaderTest {

    private fun entity(id: String, downloaded: Boolean = false, cachedPath: String? = null) = TrackEntity(
        id = id,
        albumId = "al",
        artistId = "ar",
        title = "T$id",
        artist = "A",
        isDownloaded = downloaded,
        cachedFilePath = cachedPath,
    )

    @Test
    fun `exclusion helper matches track album and artist ledgers`() {
        assertTrue(ContinuousPlayLoader.isExcluded("t", null, null, excludedTrackIds = setOf("t")))
        assertTrue(ContinuousPlayLoader.isExcluded("t", "al", null, excludedAlbumIds = setOf("al")))
        assertTrue(ContinuousPlayLoader.isExcluded("t", null, "ar", excludedArtistIds = setOf("ar")))
        assertFalse(ContinuousPlayLoader.isExcluded("t", "al", "ar"))
        // Null ids must not match an empty ledger or throw.
        assertFalse(ContinuousPlayLoader.isExcluded("t", null, null))
    }

    @Test
    fun `similar songs without ids drop a disliked artist name`() {
        assertTrue(
            ContinuousPlayLoader.isSimilarExcluded(
                trackId = "new",
                albumId = null,
                artistId = null,
                artistName = "Ada",
                knownInRoom = false,
                inCurrentQueue = false,
                dislikedArtistNames = setOf("ada"),
            ),
        )
        assertTrue(
            ContinuousPlayLoader.isSimilarExcluded(
                trackId = "new",
                albumId = null,
                artistId = null,
                artistName = "Ada",
                knownInRoom = true,
                inCurrentQueue = false,
                dislikedArtistNames = setOf("Ada"),
            ),
        )
        assertTrue(
            ContinuousPlayLoader.isSimilarExcluded(
                trackId = "queued",
                albumId = null,
                artistId = null,
                artistName = "Other",
                knownInRoom = false,
                inCurrentQueue = true,
            ),
        )
        assertFalse(
            ContinuousPlayLoader.isSimilarExcluded(
                trackId = "new",
                albumId = null,
                artistId = "ar",
                artistName = "Ada",
                knownInRoom = false,
                inCurrentQueue = false,
                dislikedArtistNames = setOf("Ada"),
            ),
        )
    }

    @Test
    fun `resolve copies replaygain and local audio`() {
        val row = entity("g").copy(
            rgTrackGain = -3f,
            rgAlbumGain = -5f,
            rgLocalGain = -1f,
            cachedFilePath = "/cache/g",
        )
        val result = ContinuousPlayLoader.resolve(
            selectedIds = listOf("g"),
            localOnly = false,
            loadTrack = { row },
            buildStreamUrl = { "http://x/$it" },
        )
        val track = result.single().track
        assertEquals(-3f, track.rgTrackGain)
        assertEquals(-5f, track.rgAlbumGain)
        assertEquals(-1f, track.rgLocalGain)
        assertTrue(track.hasLocalAudio)
    }

    @Test
    fun `resolve excludes disliked tracks albums and artists`() {
        val db = mapOf(
            "track" to entity("track").copy(isDisliked = true),
            "album" to entity("album").copy(albumId = "bad-album"),
            "artist" to entity("artist").copy(artistId = "bad-artist"),
            "ok" to entity("ok"),
        )
        val result = ContinuousPlayLoader.resolve(
            selectedIds = listOf("track", "album", "artist", "ok"),
            localOnly = false,
            loadTrack = { db[it] },
            buildStreamUrl = { "http://x/$it" },
            excludedAlbumIds = setOf("bad-album"),
            excludedArtistIds = setOf("bad-artist"),
        )
        assertEquals(listOf("ok"), result.map { it.track.id })
    }

    @Test
    fun `resolve excludes explicit track id even when row is not marked disliked`() {
        val result = ContinuousPlayLoader.resolve(
            selectedIds = listOf("a", "b"),
            localOnly = false,
            loadTrack = { entity(it) },
            buildStreamUrl = { "http://x/$it" },
            excludedTrackIds = setOf("a"),
        )
        assertEquals(listOf("b"), result.map { it.track.id })
    }

    @Test
    fun `resolve skips missing DB rows`() {
        val result = ContinuousPlayLoader.resolve(
            selectedIds = listOf("a", "b"),
            localOnly = false,
            loadTrack = { id -> if (id == "a") entity("a") else null },
            buildStreamUrl = { "http://x/$it" },
        )
        assertEquals(1, result.size)
        assertEquals("a", result[0].track.id)
    }

    @Test
    fun `localOnly keeps rows with cache path only`() {
        val db = mapOf(
            "d" to entity("d", downloaded = true, cachedPath = "/pin/d"),
            "healed" to entity("healed", downloaded = true), // stale heal — skip
            "c" to entity("c", cachedPath = "/cache/c"),
            "n" to entity("n"),
        )
        val result = ContinuousPlayLoader.resolve(
            selectedIds = listOf("d", "healed", "c", "n"),
            localOnly = true,
            loadTrack = { db[it] },
            buildStreamUrl = { "http://x/$it" },
        )
        assertEquals(listOf("d", "c"), result.map { it.track.id })
    }

    @Test
    fun `online keeps metadata-only rows`() {
        val result = ContinuousPlayLoader.resolve(
            selectedIds = listOf("n"),
            localOnly = false,
            loadTrack = { entity("n") },
            buildStreamUrl = { "http://x/$it" },
        )
        assertEquals(1, result.size)
    }

    @Test
    fun `empty selection returns empty`() {
        assertTrue(
            ContinuousPlayLoader.resolve(
                selectedIds = emptyList(),
                localOnly = false,
                loadTrack = { entity(it) },
                buildStreamUrl = { it },
            ).isEmpty(),
        )
    }

    @Test
    fun `isPlayableOffline requires cache path`() {
        // ADR-0095: is_downloaded alone (healed stale) is NOT offline-playable
        assertFalse(ContinuousPlayLoader.isPlayableOffline(entity("a", downloaded = true)))
        assertTrue(ContinuousPlayLoader.isPlayableOffline(entity("b", cachedPath = "/x")))
        assertTrue(
            ContinuousPlayLoader.isPlayableOffline(
                entity("d", downloaded = true, cachedPath = "/pin"),
            ),
        )
        assertFalse(ContinuousPlayLoader.isPlayableOffline(entity("c")))
    }
}
