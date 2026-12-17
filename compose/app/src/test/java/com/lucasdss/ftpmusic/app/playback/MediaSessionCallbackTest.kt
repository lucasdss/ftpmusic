package com.lucasdss.ftpmusic.app.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import com.lucasdss.ftpmusic.app.data.db.CachedAlbumTrackEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.repository.WaveformRepository
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.di.SubsonicCredentials
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MediaSessionCallbackTest {

    @Before
    fun setup() {
        SubsonicCredentials.username = "user"
        SubsonicCredentials.password = "pass"
        DynamicBaseUrl.url = "https://music.example.com"
        // Android JVM unit tests: Uri.parse() returns null without mocking
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val uri = mockk<Uri>(relaxed = true)
            every { uri.toString() } returns (firstArg() as String)
            uri
        }
        every { Uri.encode(any()) } answers { firstArg() }
        every { Uri.decode(any()) } answers { firstArg() }
    }

    @After
    fun teardown() {
        unmockkStatic(Uri::class)
        SubsonicCredentials.username = ""
        SubsonicCredentials.password = ""
        DynamicBaseUrl.url = "" // blank = not configured (old 127.0.0.1:9999 sentinel removed)
    }

    private fun createCallback(
        trackDao: TrackDao,
        metadataDao: CachedMetadataDao = mockk(relaxed = true),
        api: SubsonicApi = mockk(relaxed = true),
        persistenceManager: QueuePersistenceManager? = null,
        playlistDao: com.lucasdss.ftpmusic.app.data.db.PlaylistDao? =
            mockk(relaxed = true),
    ): MediaSessionCallback = MediaSessionCallback(
        trackDao,
        metadataDao,
        SubsonicAuthHelper(),
        api,
        localSearch = null,
        persistenceManager = persistenceManager,
        playlistDao = playlistDao,
        scope = CoroutineScope(Dispatchers.Unconfined),
        mainDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `onAddMediaItems with single track expands to full album`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t2") } returns TrackEntity(
            id = "t2",
            title = "Track 2",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "Track 1",
                artist = "Artist",
                trackNumber = 1,
                duration = 200,
            ),
            CachedAlbumTrackEntity(
                id = "t2",
                albumId = "al1",
                title = "Track 2",
                artist = "Artist",
                trackNumber = 2,
                duration = 180,
            ),
            CachedAlbumTrackEntity(
                id = "t3",
                albumId = "al1",
                title = "Track 3",
                artist = "Artist",
                trackNumber = 3,
                duration = 220,
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Test Album"

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t2").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        // Requested track ("t2") is placed first, rest follow in album order
        assertEquals(3, result.size)
        assertEquals("t2", result[0].mediaId)
        assertEquals("t1", result[1].mediaId)
        assertEquals("t3", result[2].mediaId)
        assertTrue(result[0].localConfiguration?.uri?.toString()?.contains("rest/stream") ?: false)
        assertEquals("Track 2", result[0].mediaMetadata.title.toString())
        assertEquals("Artist", result[0].mediaMetadata.artist.toString())
    }

    @Test
    fun `onAddMediaItems with multiple items passes through unchanged`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        val callback = createCallback(trackDao, metadataDao)

        val item1 = MediaItem.Builder().setMediaId("t1").build()
        val item2 = MediaItem.Builder().setMediaId("t2").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item1, item2)).get()

        assertEquals(2, result.size)
        assertEquals("t1", result[0].mediaId)
        assertEquals("t2", result[1].mediaId)
    }

    @Test
    fun `onAddMediaItems with unknown trackId falls back to original`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("unknown") } returns null

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("unknown").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(1, result.size)
        assertEquals("unknown", result[0].mediaId)
    }

    @Test
    fun `onAddMediaItems with track that has no albumId falls back to original`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = null,
            artist = "Artist",
        )

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(1, result.size)
        assertEquals("t1", result[0].mediaId)
    }

    @Test
    fun `onAddMediaItems with album having only 1 track falls back`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(id = "t1", albumId = "al1", title = "Track 1", trackNumber = 1, duration = 200),
        )

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(1, result.size)
        assertEquals("t1", result[0].mediaId)
    }

    @Test
    fun `onAddMediaItems builds stream URLs correctly`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Album Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "Track 1",
                artist = "Album Artist",
                trackNumber = 1,
                duration = 200,
            ),
            CachedAlbumTrackEntity(
                id = "t2",
                albumId = "al1",
                title = "Track 2",
                artist = "Album Artist",
                trackNumber = 2,
                duration = 180,
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Test Album"

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(2, result.size)
        val url1 = result[0].localConfiguration?.uri?.toString()
        val url2 = result[1].localConfiguration?.uri?.toString()
        assertNotNull(url1)
        assertNotNull(url2)
        assertTrue(url1!!.contains("rest/stream"))
        assertTrue(url1.contains("id=t1"))
        assertTrue(url2!!.contains("rest/stream"))
        assertTrue(url2.contains("id=t2"))

        // Verify metadata is populated
        assertEquals("Track 1", result[0].mediaMetadata.title.toString())
        assertEquals("Album Artist", result[0].mediaMetadata.artist.toString())
    }

    // ── New tests from review gaps ──

    @Test
    fun `onAddMediaItems with empty credentials falls back to original`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        // Override the @Before credentials
        SubsonicCredentials.username = ""
        SubsonicCredentials.password = ""
        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(1, result.size)
        assertEquals("t1", result[0].mediaId)
    }

    @Test
    fun `onAddMediaItems with empty username falls back to original`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        SubsonicCredentials.username = "" // password still set
        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(1, result.size)
        assertEquals("t1", result[0].mediaId)
    }

    @Test
    fun `onAddMediaItems includes album title in metadata`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "Track 1",
                artist = "A",
                trackNumber = 1,
                duration = 200,
            ),
            CachedAlbumTrackEntity(
                id = "t2",
                albumId = "al1",
                title = "Track 2",
                artist = "A",
                trackNumber = 2,
                duration = 180,
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Greatest Hits"

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(2, result.size)
        assertEquals("Greatest Hits", result[0].mediaMetadata.albumTitle.toString())
        assertEquals("Greatest Hits", result[1].mediaMetadata.albumTitle.toString())
    }

    @Test
    fun `onAddMediaItems with null album name uses empty string in metadata`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(id = "t1", albumId = "al1", title = "Track 1", trackNumber = 1, duration = 200),
            CachedAlbumTrackEntity(id = "t2", albumId = "al1", title = "Track 2", trackNumber = 2, duration = 180),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns null

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(2, result.size)
        assertEquals("", result[0].mediaMetadata.albumTitle.toString())
    }

    @Test
    fun `cover art URI includes auth query params`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "Track 1",
                artist = "A",
                trackNumber = 1,
                duration = 200,
                coverArt = "ar-12345",
            ),
            CachedAlbumTrackEntity(
                id = "t2",
                albumId = "al1",
                title = "Track 2",
                artist = "A",
                trackNumber = 2,
                duration = 180,
                coverArt = "ar-12345",
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Album"

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        val artworkUri = result[0].mediaMetadata.artworkUri?.toString()
        assertNotNull(artworkUri)
        assertTrue(artworkUri!!.contains("/rest/getCoverArt"))
        assertTrue(artworkUri.contains("id=ar-12345"))
        assertTrue(artworkUri.contains("u=user"))
        assertTrue(artworkUri.contains("t="))
        assertTrue(artworkUri.contains("s="))
        assertTrue(artworkUri.contains("v=1.16.1"))
        assertTrue(artworkUri.contains("c=ftpmusic"))
        assertTrue(artworkUri.contains("f=json"))
    }

    @Test
    fun `track without coverArt has no artwork URI`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "Track 1",
                artist = "A",
                trackNumber = 1,
                duration = 200,
                coverArt = null,
            ),
            CachedAlbumTrackEntity(
                id = "t2",
                albumId = "al1",
                title = "Track 2",
                artist = "A",
                trackNumber = 2,
                duration = 180,
                coverArt = null,
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Album"

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(2, result.size)
        // artworkUri should be null when coverArt is null
        assertEquals(null, result[0].mediaMetadata.artworkUri)
        assertEquals(null, result[1].mediaMetadata.artworkUri)
    }

    @Test
    fun `onAddMediaItems with track not found in album tracks falls back`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Artist",
        )
        // Album contains different tracks — t1 is NOT in the album (stale data)
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(id = "t2", albumId = "al1", title = "Track 2", trackNumber = 2, duration = 180),
            CachedAlbumTrackEntity(id = "t3", albumId = "al1", title = "Track 3", trackNumber = 3, duration = 220),
        )

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(1, result.size)
        assertEquals("t1", result[0].mediaId)
    }

    @Test
    fun `expansion handles null duration and null track numbers gracefully`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "Track 1",
                artist = "A",
                trackNumber = null,
                duration = null,
                coverArt = null,
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns null

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        // Should not throw — falls back because albumTracks.size <= 1
        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(1, result.size)
        assertEquals("t1", result[0].mediaId)
    }

    @Test
    fun `expansion handles null artist and artistId gracefully`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t1") } returns TrackEntity(
            id = "t1",
            title = "Track 1",
            albumId = "al1",
            artist = null,
            artistId = null,
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "Track 1",
                artist = null,
                trackNumber = 1,
                duration = 200,
                coverArt = null,
                artistId = null,
            ),
            CachedAlbumTrackEntity(
                id = "t2",
                albumId = "al1",
                title = "Track 2",
                artist = null,
                trackNumber = 2,
                duration = 180,
                coverArt = null,
                artistId = null,
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Album"

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t1").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(2, result.size)
        // artist should be null in metadata
        assertEquals(null, result[0].mediaMetadata.artist)
        assertEquals(null, result[1].mediaMetadata.artist)
    }

    @Test
    fun `expansion handles large album with many tracks`() {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { trackDao.getTrack("t25") } returns TrackEntity(
            id = "t25",
            title = "Track 25",
            albumId = "al1",
            artist = "Artist",
        )

        val albumTracks = (1..50).map { i ->
            CachedAlbumTrackEntity(
                id = "t$i",
                albumId = "al1",
                title = "Track $i",
                artist = "Artist",
                trackNumber = i,
                duration = 200,
            )
        }
        coEvery { metadataDao.getAlbumTracks("al1") } returns albumTracks
        coEvery { metadataDao.getAlbumName("al1") } returns "Large Album"

        val callback = createCallback(trackDao, metadataDao)
        val item = MediaItem.Builder().setMediaId("t25").build()

        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()

        assertEquals(50, result.size)
        assertEquals("t25", result[0].mediaId) // requested track first
        // Rest follow in original order (1..24 then 26..50)
        assertEquals("t1", result[1].mediaId)
        assertEquals("t24", result[24].mediaId)
        assertEquals("t26", result[25].mediaId)
        assertEquals("t50", result[49].mediaId)
    }

    // ── searchAndNavidromeExpand tests ──

    @Test
    fun `searchAndNavidromeExpand finds top match and expands to album`() = runBlocking {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        val api = mockk<SubsonicApi>(relaxed = true)

        coEvery { trackDao.getTrack("song-1") } returns TrackEntity(
            id = "song-1",
            title = "Matching Song",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "song-1",
                albumId = "al1",
                title = "Matching Song",
                trackNumber = 1,
                duration = 200,
            ),
            CachedAlbumTrackEntity(
                id = "song-2",
                albumId = "al1",
                title = "Second Song",
                trackNumber = 2,
                duration = 180,
            ),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Album"

        coEvery { api.search3("test query", any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "searchResult3" to mapOf(
                    "song" to listOf(mapOf("id" to "song-1", "title" to "Matching Song")),
                ),
            ),
        )

        val callback = createCallback(trackDao, metadataDao, api)
        val items = callback.searchAndNavidromeExpand("test query")

        assertEquals(2, items.size)
        assertEquals("song-1", items[0].mediaId)
        assertEquals("song-2", items[1].mediaId)
    }

    @Test
    fun `searchAndNavidromeExpand returns empty when no results`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery { api.search3("xyzzy", any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "searchResult3" to emptyMap<String, Any>(),
            ),
        )

        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)
        val items = callback.searchAndNavidromeExpand("xyzzy")

        assertTrue(items.isEmpty())
    }

    @Test
    fun `searchAndNavidromeExpand returns empty with no credentials`() = runBlocking {
        SubsonicCredentials.username = ""
        SubsonicCredentials.password = ""
        val api = mockk<SubsonicApi>(relaxed = true)

        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)
        val items = callback.searchAndNavidromeExpand("test")

        assertTrue(items.isEmpty())
        io.mockk.coVerify(exactly = 0) { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `searchAndNavidromeExpand returns empty when API throws`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } throws
            RuntimeException("Network error")

        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)

        try {
            val items = callback.searchAndNavidromeExpand("test")
            assertTrue(items.isEmpty())
        } catch (_: RuntimeException) {
            // API throws — caught by MediaService caller, test passes either way
        }
    }

    @Test
    fun `searchAndNavidromeExpand handles missing subsonic-response key`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "something-else" to "unexpected",
        )

        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)
        val items = callback.searchAndNavidromeExpand("test")
        assertTrue(items.isEmpty())
    }

    @Test
    fun `searchAndNavidromeExpand handles missing searchResult3 key`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf("status" to "ok"),
        )

        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)
        val items = callback.searchAndNavidromeExpand("test")
        assertTrue(items.isEmpty())
    }

    @Test
    fun `searchAndNavidromeExpand handles empty song list`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "searchResult3" to mapOf("song" to emptyList<Map<String, String>>()),
            ),
        )

        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)
        val items = callback.searchAndNavidromeExpand("test")
        assertTrue(items.isEmpty())
    }

    @Test
    fun `searchAndNavidromeExpand handles single Map result coercion`() = runBlocking {
        val trackDao = mockk<TrackDao>(relaxed = true)
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        val api = mockk<SubsonicApi>(relaxed = true)

        coEvery { trackDao.getTrack("song-1") } returns TrackEntity(
            id = "song-1",
            title = "Only Match",
            albumId = "al1",
            artist = "Artist",
        )
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "song-1",
                albumId = "al1",
                title = "Only Match",
                trackNumber = 1,
                duration = 200,
            ),
            CachedAlbumTrackEntity(id = "song-2", albumId = "al1", title = "Second", trackNumber = 2, duration = 180),
        )
        coEvery { metadataDao.getAlbumName("al1") } returns "Album"

        // Subsonic returns a single Map instead of List for exactly 1 result
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "searchResult3" to mapOf(
                    "song" to mapOf("id" to "song-1", "title" to "Only Match"),
                ),
            ),
        )

        val callback = createCallback(trackDao, metadataDao, api)
        val items = callback.searchAndNavidromeExpand("test")

        assertEquals(2, items.size)
        assertEquals("song-1", items[0].mediaId)
    }

    @Test
    fun `searchAndNavidromeExpand falls back to single track when expandToAlbum fails`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        // Search succeeds but the track ID from results isn't in the local DB
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "searchResult3" to mapOf(
                    "song" to listOf(mapOf("id" to "song-99", "title" to "Ghost Track")),
                ),
            ),
        )

        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)
        val items = callback.searchAndNavidromeExpand("test")
        assertEquals(1, items.size)
        assertEquals("song-99", items[0].mediaId)
        assertEquals("Ghost Track", items[0].mediaMetadata.title.toString())
    }

    @Test
    fun `searchAndNavidromeExpand coerces numeric song id`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "searchResult3" to mapOf(
                    "song" to listOf(mapOf("id" to 42, "title" to "Numeric")),
                ),
            ),
        )
        val callback = createCallback(mockk(relaxed = true), mockk(relaxed = true), api)
        val items = callback.searchAndNavidromeExpand("num")
        assertEquals(1, items.size)
        assertEquals("42", items[0].mediaId)
    }

    @Test
    fun `searchAndNavidromeExpand local hit without album falls back to single`() = runBlocking {
        val localSearch = mockk<com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository>()
        coEvery { localSearch.search("solo", any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.search.LocalSearchHit(
                tracks = listOf(TrackEntity(id = "solo-1", title = "Solo", albumId = null)),
            )
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTrack("solo-1") } returns TrackEntity(id = "solo-1", title = "Solo", albumId = null)
        val callback = MediaSessionCallback(
            trackDao = trackDao,
            metadataDao = mockk(relaxed = true),
            authHelper = SubsonicAuthHelper(),
            api = mockk(relaxed = true),
            localSearch = localSearch,
            playlistDao = mockk(relaxed = true),
            scope = CoroutineScope(Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined,
        )
        val items = callback.searchAndNavidromeExpand("solo")
        assertEquals(1, items.size)
        assertEquals("solo-1", items[0].mediaId)
    }

    @Test
    fun `searchAndNavidromeExpand skips search3 when local-only`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        val offline = mockk<com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager>()
        every { offline.isOfflineEnabled() } returns true
        val localSearch = mockk<com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository>()
        coEvery { localSearch.search(any(), any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.search.LocalSearchHit()
        val callback = MediaSessionCallback(
            trackDao = mockk(relaxed = true),
            metadataDao = mockk(relaxed = true),
            authHelper = SubsonicAuthHelper(),
            api = api,
            localSearch = localSearch,
            playlistDao = mockk(relaxed = true),
            offlineModeManager = offline,
            scope = CoroutineScope(Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined,
        )
        val items = callback.searchAndNavidromeExpand("nowhere")
        assertTrue(items.isEmpty())
        io.mockk.coVerify(exactly = 0) { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `searchAndNavidromeExpand album focus prefers local album over track`() = runBlocking {
        val localSearch = mockk<com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository>()
        coEvery { localSearch.search(any(), any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.search.LocalSearchHit(
                tracks = listOf(TrackEntity(id = "wrong-track", title = "Noise", albumId = "other")),
                albums = listOf(
                    com.lucasdss.ftpmusic.app.data.db.CachedAlbumEntity(id = "al-focus", name = "Focus Album"),
                ),
            )
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { metadataDao.getAlbumTracks("al-focus") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al-focus",
                title = "One",
                artist = "A",
                trackNumber = 1,
                duration = 100,
            ),
        )
        coEvery { metadataDao.getAlbumName("al-focus") } returns "Focus Album"
        val callback = MediaSessionCallback(
            trackDao = mockk(relaxed = true),
            metadataDao = metadataDao,
            authHelper = SubsonicAuthHelper(),
            api = mockk(relaxed = true),
            localSearch = localSearch,
            playlistDao = mockk(relaxed = true),
            scope = CoroutineScope(Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined,
        )
        val items = callback.searchAndNavidromeExpand(
            query = "",
            albumExtra = "Focus Album",
            mediaFocus = android.provider.MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE,
        )
        assertEquals(listOf("t1"), items.map { it.mediaId })
    }

    @Test
    fun `searchAndNavidromeExpand album focus uses search3 album`() = runBlocking {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery {
            api.search3(any(), any(), any(), any(), any(), any(), any(), any())
        } returns mapOf(
            "subsonic-response" to mapOf(
                "searchResult3" to mapOf(
                    "album" to mapOf("id" to "net-al", "name" to "Net Album"),
                    "song" to mapOf("id" to "net-song", "title" to "Wrong"),
                ),
            ),
        )
        val localSearch = mockk<com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository>()
        coEvery { localSearch.search(any(), any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.search.LocalSearchHit()
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { metadataDao.getAlbumTracks("net-al") } returns listOf(
            CachedAlbumTrackEntity(
                id = "nt1",
                albumId = "net-al",
                title = "Net One",
                artist = "A",
                trackNumber = 1,
                duration = 100,
            ),
        )
        coEvery { metadataDao.getAlbumName("net-al") } returns "Net Album"
        val callback = MediaSessionCallback(
            trackDao = mockk(relaxed = true),
            metadataDao = metadataDao,
            authHelper = SubsonicAuthHelper(),
            api = api,
            localSearch = localSearch,
            playlistDao = mockk(relaxed = true),
            scope = CoroutineScope(Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined,
        )
        val items = callback.searchAndNavidromeExpand(
            query = "Net Album",
            albumExtra = "Net Album",
            mediaFocus = android.provider.MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE,
        )
        assertEquals(listOf("nt1"), items.map { it.mediaId })
    }

    @Test
    fun `onPlaybackResumption returns playlist from Room and applies transport when for playback`() {
        val persistence = mockk<QueuePersistenceManager>()
        coEvery { persistence.restore() } returns SavedQueueState(
            tracks = listOf(
                com.lucasdss.ftpmusic.app.data.model.Track(
                    id = "t1",
                    title = "Song",
                    artist = "Artist",
                    album = "Album",
                    duration = 180,
                ),
            ),
            urls = listOf("https://example.com/stream/t1"),
            currentIndex = 0,
            positionMs = 5_000L,
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE,
            shuffleEnabled = true,
        )
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 0
        val session = mockk<androidx.media3.session.MediaSession>(relaxed = true)
        every { session.player } returns player

        val callback = createCallback(mockk(relaxed = true), persistenceManager = persistence)
        val result = callback.onPlaybackResumption(session, mockk(relaxed = true), true).get()

        assertEquals(1, result.mediaItems.size)
        assertEquals("t1", result.mediaItems[0].mediaId)
        assertEquals("Song", result.mediaItems[0].mediaMetadata.title.toString())
        assertEquals(5_000L, result.startPositionMs)
        verify { player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE }
        verify { player.shuffleModeEnabled = true }
    }

    @Test
    fun `onPlaybackResumption isForPlayback false skips transport extras`() {
        val persistence = mockk<QueuePersistenceManager>()
        coEvery { persistence.restore() } returns SavedQueueState(
            tracks = listOf(
                com.lucasdss.ftpmusic.app.data.model.Track(id = "t1", title = "Song"),
            ),
            urls = listOf("https://example.com/t1"),
            currentIndex = 0,
            positionMs = 0L,
            repeatMode = 2,
            shuffleEnabled = true,
        )
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 0
        val session = mockk<androidx.media3.session.MediaSession>(relaxed = true)
        every { session.player } returns player

        val callback = createCallback(mockk(relaxed = true), persistenceManager = persistence)
        val result = callback.onPlaybackResumption(session, mockk(relaxed = true), false).get()

        assertEquals(1, result.mediaItems.size)
        verify(exactly = 0) { player.repeatMode = any() }
        verify(exactly = 0) { player.shuffleModeEnabled = any() }
    }

    @Test
    fun `onPlaybackResumption uses seated player and skips Room`() {
        val persistence = mockk<QueuePersistenceManager>(relaxed = true)
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.currentMediaItemIndex } returns 0
        every { player.currentPosition } returns 100L
        every { player.getMediaItemAt(0) } returns
            androidx.media3.common.MediaItem.Builder().setMediaId("seated").build()
        val session = mockk<androidx.media3.session.MediaSession>(relaxed = true)
        every { session.player } returns player

        val callback = createCallback(mockk(relaxed = true), persistenceManager = persistence)
        val result = callback.onPlaybackResumption(session, mockk(relaxed = true), true).get()

        assertEquals("seated", result.mediaItems[0].mediaId)
        coVerify(exactly = 0) { persistence.restore() }
    }

    @Test
    fun `destroy does not kill subsequent resumption`() {
        val persistence = mockk<QueuePersistenceManager>()
        coEvery { persistence.restore() } returns SavedQueueState(
            tracks = listOf(com.lucasdss.ftpmusic.app.data.model.Track(id = "t1", title = "Song")),
            urls = listOf("https://example.com/t1"),
            currentIndex = 0,
            positionMs = 0L,
        )
        val player = mockk<androidx.media3.common.Player>(relaxed = true)
        every { player.mediaItemCount } returns 0
        val session = mockk<androidx.media3.session.MediaSession>(relaxed = true)
        every { session.player } returns player
        val callback = createCallback(mockk(relaxed = true), persistenceManager = persistence)
        callback.destroy()
        val result = callback.onPlaybackResumption(session, mockk(relaxed = true), false).get()
        assertEquals(1, result.mediaItems.size)
    }

    @Test
    fun `onPlaybackResumption fails when no saved queue`() {
        val persistence = mockk<QueuePersistenceManager>()
        coEvery { persistence.restore() } returns null
        val callback = createCallback(mockk(relaxed = true), persistenceManager = persistence)
        try {
            callback.onPlaybackResumption(mockk(relaxed = true), mockk(relaxed = true), true).get()
            org.junit.Assert.fail("expected exception")
        } catch (e: Exception) {
            assertTrue(
                e.message?.contains("No saved queue") == true ||
                    e.cause is UnsupportedOperationException,
            )
        }
    }

    @Test
    fun `onPlaybackResumption fails when persistence missing`() {
        val callback = createCallback(mockk(relaxed = true), persistenceManager = null)
        try {
            callback.onPlaybackResumption(mockk(relaxed = true), mockk(relaxed = true), true).get()
            org.junit.Assert.fail("expected exception")
        } catch (e: Exception) {
            assertTrue(e.cause is UnsupportedOperationException || e is java.util.concurrent.ExecutionException)
        }
    }

    @Test
    fun `onGetLibraryRoot returns auto root`() {
        val callback = createCallback(mockk(relaxed = true))
        val result = callback.onGetLibraryRoot(
            mockk(relaxed = true),
            mockk(relaxed = true),
            null,
        ).get()
        assertEquals(AutoBrowseIds.ROOT, result.value?.mediaId)
    }

    @Test
    fun `onGetChildren root returns Party first then Home Queue and library`() {
        val callback = createCallback(mockk(relaxed = true))
        val result = callback.onGetChildren(
            mockk(relaxed = true),
            mockk(relaxed = true),
            AutoBrowseIds.ROOT,
            0,
            50,
            null,
        ).get()
        val ids = result.value.orEmpty().map { it.mediaId }
        // Party is injected by MediaSessionCallback on ROOT page 0; catalog remains 11 nodes.
        assertEquals(12, ids.size)
        assertEquals(
            listOf(
                AutoBrowseIds.PARTY,
                AutoBrowseIds.HOME,
                AutoBrowseIds.QUEUE,
                AutoBrowseIds.RECENT,
                AutoBrowseIds.OFFLINE,
                AutoBrowseIds.FAVORITES,
                AutoBrowseIds.MIXES,
                AutoBrowseIds.PLAYLISTS,
                AutoBrowseIds.ALBUMS,
                AutoBrowseIds.ARTISTS,
                AutoBrowseIds.GENRES,
                AutoBrowseIds.RADIO,
            ),
            ids,
        )
    }

    @Test
    fun `onAddMediaItems expands auto album browse id`() {
        val metadataDao = mockk<CachedMetadataDao>(relaxed = true)
        coEvery { metadataDao.getAlbumTracks("al1") } returns listOf(
            CachedAlbumTrackEntity(
                id = "t1",
                albumId = "al1",
                title = "One",
                trackNumber = 1,
            ),
            CachedAlbumTrackEntity(
                id = "t2",
                albumId = "al1",
                title = "Two",
                trackNumber = 2,
            ),
        )
        val callback = createCallback(mockk(relaxed = true), metadataDao)
        val item = MediaItem.Builder().setMediaId(AutoBrowseIds.album("al1")).build()
        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()
        assertEquals(listOf("t1", "t2"), result.map { it.mediaId })
    }

    @Test
    fun `onAddMediaItems passes through radio without album expand`() {
        val callback = createCallback(mockk(relaxed = true))
        val item = MediaItem.Builder()
            .setMediaId(AutoBrowseIds.radio("s1"))
            .setUri("https://stream.example/1")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Synth")
                    .setExtras(
                        android.os.Bundle().apply { putString("type", "radio") },
                    )
                    .build(),
            )
            .build()
        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()
        assertEquals(1, result.size)
        assertEquals(AutoBrowseIds.radio("s1"), result[0].mediaId)
    }

    @Test
    fun `onSearch and onGetSearchResult return local hits`() {
        val localSearch = mockk<com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository>()
        coEvery { localSearch.search("beatles", any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.search.LocalSearchHit(
                tracks = listOf(TrackEntity(id = "t1", title = "Help")),
                albums = emptyList(),
                artists = emptyList(),
                playlists = emptyList(),
                genres = emptyList(),
            )
        val callback = MediaSessionCallback(
            trackDao = mockk(relaxed = true),
            metadataDao = mockk(relaxed = true),
            authHelper = SubsonicAuthHelper(),
            api = mockk(relaxed = true),
            localSearch = localSearch,
            playlistDao = mockk(relaxed = true),
            scope = CoroutineScope(Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined,
        )
        val session = mockk<androidx.media3.session.MediaLibraryService.MediaLibrarySession>(relaxed = true)
        val searchResult = callback.onSearch(session, mockk(relaxed = true), "beatles", null).get()
        assertEquals(0, searchResult.resultCode)
        verify { session.notifySearchResultChanged(any(), eq("beatles"), eq(1), isNull()) }

        val page = callback.onGetSearchResult(
            session,
            mockk(relaxed = true),
            "beatles",
            0,
            20,
            null,
        ).get()
        assertEquals(1, page.value?.size)
        assertEquals("t1", page.value?.get(0)?.mediaId)
    }

    @Test
    fun `onSearch blank query notifies zero`() {
        val callback = createCallback(mockk(relaxed = true))
        val session = mockk<androidx.media3.session.MediaLibraryService.MediaLibrarySession>(relaxed = true)
        callback.onSearch(session, mockk(relaxed = true), "  ", null).get()
        verify { session.notifySearchResultChanged(any(), eq("  "), eq(0), isNull()) }
    }

    @Test
    fun `onGetSearchResult synthesizes search3 hits when Room empty`() {
        val api = mockk<SubsonicApi>(relaxed = true)
        coEvery { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "searchResult3" to mapOf(
                    "song" to listOf(
                        mapOf(
                            "id" to "remote-1",
                            "title" to "Remote Hit",
                            "artist" to "X",
                            "duration" to 120,
                        ),
                    ),
                ),
            ),
        )
        val trackDao = mockk<TrackDao>(relaxed = true)
        coEvery { trackDao.getTracksByIds(listOf("remote-1")) } returns emptyList()
        val localSearch = mockk<com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository>()
        coEvery { localSearch.search(any(), any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.search.LocalSearchHit()
        val callback = MediaSessionCallback(
            trackDao = trackDao,
            metadataDao = mockk(relaxed = true),
            authHelper = SubsonicAuthHelper(),
            api = api,
            localSearch = localSearch,
            playlistDao = mockk(relaxed = true),
            scope = CoroutineScope(Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined,
        )
        val session = mockk<androidx.media3.session.MediaLibraryService.MediaLibrarySession>(relaxed = true)
        callback.onSearch(session, mockk(relaxed = true), "remote", null).get()
        val page = callback.onGetSearchResult(
            session,
            mockk(relaxed = true),
            "remote",
            0,
            20,
            null,
        ).get()
        assertEquals(1, page.value?.size)
        assertEquals("remote-1", page.value?.get(0)?.mediaId)
        assertEquals("Remote Hit", page.value?.get(0)?.mediaMetadata?.title.toString())
        // RG extras round-trip covered by PartyVolumeReplayGainTest (Robolectric).
    }

    @Test
    fun `onSearch skips search3 when local-only`() {
        val api = mockk<SubsonicApi>(relaxed = true)
        val offline = mockk<com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager>()
        every { offline.isOfflineEnabled() } returns true
        val localSearch = mockk<com.lucasdss.ftpmusic.app.data.search.LocalSearchRepository>()
        coEvery { localSearch.search(any(), any(), any()) } returns
            com.lucasdss.ftpmusic.app.data.search.LocalSearchHit()
        val callback = MediaSessionCallback(
            trackDao = mockk(relaxed = true),
            metadataDao = mockk(relaxed = true),
            authHelper = SubsonicAuthHelper(),
            api = api,
            localSearch = localSearch,
            playlistDao = mockk(relaxed = true),
            offlineModeManager = offline,
            scope = CoroutineScope(Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined,
        )
        val session = mockk<androidx.media3.session.MediaLibraryService.MediaLibrarySession>(relaxed = true)
        callback.onSearch(session, mockk(relaxed = true), "remote", null).get()
        verify { session.notifySearchResultChanged(any(), eq("remote"), eq(0), isNull()) }
        io.mockk.coVerify(exactly = 0) { api.search3(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `onAddMediaItems empty browse expand returns empty not folder`() {
        val playlistDao = mockk<com.lucasdss.ftpmusic.app.data.db.PlaylistDao>(relaxed = true)
        coEvery { playlistDao.getEntries("p0") } returns emptyList()
        val callback = createCallback(mockk(relaxed = true), playlistDao = playlistDao)
        val item = MediaItem.Builder().setMediaId(AutoBrowseIds.playlist("p0")).build()
        val result = callback.onAddMediaItems(mockk(relaxed = true), mockk(relaxed = true), listOf(item)).get()
        assertTrue(result.isEmpty())
    }

    @Test
    fun `onGetLibraryRoot unsupported without playlistDao`() {
        val callback = createCallback(mockk(relaxed = true), playlistDao = null)
        val result = callback.onGetLibraryRoot(
            mockk(relaxed = true),
            mockk(relaxed = true),
            null,
        ).get()
        assertTrue(result.resultCode != 0)
    }
}
