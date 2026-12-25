package com.lucasdss.ftpmusic.app.data.repository

import com.lucasdss.ftpmusic.app.data.cache.DownloadManager
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeDao
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistPendingEntryDao
import com.lucasdss.ftpmusic.app.data.db.PlaylistPendingEntryEntity
import com.lucasdss.ftpmusic.app.data.db.PlaylistSyncWorker
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.playlistimport.ExternalPlaylistMatcher
import com.lucasdss.ftpmusic.app.data.playlistimport.ImportTrackRef
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import io.mockk.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PlaylistRepositoryTest {

    private val api: SubsonicApi = mockk(relaxed = true)
    private val playlistDao: PlaylistDao = mockk(relaxed = true)
    private val pendingChangeDao: PendingPlaylistChangeDao = mockk(relaxed = true)
    private val pendingEntryDao: PlaylistPendingEntryDao = mockk(relaxed = true)
    private val syncWorker: PlaylistSyncWorker = mockk(relaxed = true)
    private val trackDao: TrackDao = mockk(relaxed = true)
    private val storage: SecureStorage = mockk(relaxed = true)
    private val downloadManager: DownloadManager = mockk(relaxed = true)
    private val matcher: ExternalPlaylistMatcher = mockk(relaxed = true)

    private lateinit var repo: PlaylistRepository

    @Before
    fun setup() {
        every { storage.get(SecureStorage.KEY_USERNAME) } returns "user"
        every { storage.get(SecureStorage.KEY_PASSWORD) } returns "pass"
        coEvery { playlistDao.upsertImportedPlaylistIfUnchanged(any(), any(), any()) } coAnswers {
            playlistDao.upsertImportedPlaylist(firstArg(), secondArg())
            true
        }
        repo = PlaylistRepository(
            api,
            playlistDao,
            pendingChangeDao,
            pendingEntryDao,
            syncWorker,
            trackDao,
            storage,
            downloadManager,
            mockk(relaxed = true),
            mockk(relaxed = true),
            matcher,
        )
    }

    @Test
    fun `createPlaylist saves locally and enqueues sync`() = runTest {
        val name = "My Playlist"
        coEvery { syncWorker.flushNowAndAwait() } returns false
        val id = repo.createPlaylist(name)

        assertTrue(id.startsWith("new-"))
        coVerify { playlistDao.upsertAll(match { it.size == 1 && it[0].name == name && it[0].id == id }) }
        coVerify { pendingChangeDao.insert(match { it.changeType == "create" && it.payload == "name=$name" }) }
        coVerify { syncWorker.flushNowAndAwait() }
    }

    @Test
    fun `createPlaylist returns remapped server id when flush succeeds`() = runTest {
        coEvery { syncWorker.flushNowAndAwait() } returns true
        every { syncWorker.consumeIdRemap(any()) } returns "server-pl-9"
        val id = repo.createPlaylist("Synced Mix")
        assertEquals("server-pl-9", id)
        coVerify { syncWorker.flushNowAndAwait() }
        coVerify { syncWorker.consumeIdRemap(match { it.startsWith("new-") }) }
    }

    @Test
    fun `createPlaylist keeps temp id when remap missing — never name-match`() = runTest {
        coEvery { syncWorker.flushNowAndAwait() } returns true
        every { syncWorker.consumeIdRemap(any()) } returns null
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(
                id = "older-same-name",
                name = "Dup",
                trackCount = 0,
                coverArt = null,
                updatedAt = 1L,
            ),
        )
        val id = repo.createPlaylist("Dup")
        assertTrue(id.startsWith("new-"))
        coVerify(exactly = 0) { playlistDao.getAll() }
    }

    @Test
    fun `createPlaylist returns IDs starting with new- prefix`() = runTest {
        val id = repo.createPlaylist("My Playlist")

        assertTrue(id.startsWith("new-"))
        assertTrue(id.length > 4)
    }

    @Test
    fun `two rapid offline creates produce distinct temp ids`() = runTest {
        coEvery { syncWorker.flushNowAndAwait() } returns false

        val first = repo.createPlaylist("First")
        val second = repo.createPlaylist("Second")

        assertNotEquals(first, second)
        assertTrue(first.startsWith("new-"))
        assertTrue(second.startsWith("new-"))
    }

    @Test
    fun `importPlaylist fetches from server and persists locally`() = runTest {
        val playlistId = "pl-1"
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to playlistId,
                    "name" to "Server Mix",
                    "songCount" to 2,
                    "coverArt" to "ca-1",
                    "owner" to "owner1",
                    "public" to true,
                    "entry" to listOf(
                        mapOf<String, Any?>(
                            "id" to "t1",
                            "title" to "Track 1",
                            "artist" to "Artist A",
                            "albumId" to "al-1",
                            "duration" to 200,
                            "track" to 1,
                        ),
                        mapOf<String, Any?>(
                            "id" to "t2",
                            "title" to "Track 2",
                            "artist" to "Artist B",
                            "albumId" to "al-2",
                            "duration" to 180,
                            "track" to 2,
                        ),
                    ),
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = playlistId) } returns response

        repo.importPlaylist(playlistId)

        coVerify {
            playlistDao.upsertImportedPlaylist(
                match { it.id == playlistId && it.name == "Server Mix" },
                match {
                    it.size == 2 && it[0].trackId == "t1" &&
                        it[1].trackId == "t2"
                },
            )
        }
        coVerify {
            trackDao.upsertTracksPreserveCache(
                match { it.size == 2 && it[0].id == "t1" && it[1].id == "t2" },
            )
        }
    }

    @Test
    fun `importPlaylist persists OpenSubsonic replayGain onto TrackEntity`() = runTest {
        val playlistId = "pl-rg"
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to playlistId,
                    "name" to "RG Mix",
                    "songCount" to 1,
                    "entry" to listOf(
                        mapOf(
                            "id" to "t-rg",
                            "title" to "Loud",
                            "artist" to "A",
                            "replayGain" to mapOf(
                                "trackGain" to -6.5,
                                "albumGain" to -4.0,
                                "trackPeak" to 0.85,
                                "albumPeak" to 0.9,
                            ),
                        ),
                    ),
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = playlistId) } returns response

        repo.importPlaylist(playlistId)

        coVerify {
            trackDao.upsertTracksPreserveCache(
                match {
                    it.size == 1 &&
                        it[0].id == "t-rg" &&
                        it[0].rgTrackGain == -6.5f &&
                        it[0].rgAlbumGain == -4.0f &&
                        it[0].rgTrackPeak == 0.85f &&
                        it[0].rgAlbumPeak == 0.9f
                },
            )
        }
    }

    @Test
    fun `importPlaylist enqueues downloads when auto-download is enabled`() = runTest {
        every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS) } returns
            "true"
        val playlistId = "pl-dl"
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to playlistId,
                    "name" to "DL",
                    "songCount" to 2,
                    "entry" to listOf(
                        mapOf<String, Any?>("id" to "t1", "title" to "A"),
                        mapOf<String, Any?>("id" to "t2", "title" to "B"),
                    ),
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = playlistId) } returns response

        repo.importPlaylist(playlistId)

        coVerify(exactly = 1) { downloadManager.requestDownload("t1", any(), any()) }
        coVerify(exactly = 1) { downloadManager.requestDownload("t2", any(), any()) }
    }

    @Test
    fun `importPlaylist does not download when auto-download is disabled`() = runTest {
        every { storage.get(com.lucasdss.ftpmusic.app.data.security.SecureStorage.KEY_AUTO_DOWNLOAD_PLAYLISTS) } returns
            "false"
        val playlistId = "pl-nodl"
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to playlistId,
                    "name" to "NoDL",
                    "songCount" to 2,
                    "entry" to listOf(
                        mapOf<String, Any?>("id" to "t1", "title" to "A"),
                        mapOf<String, Any?>("id" to "t2", "title" to "B"),
                    ),
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = playlistId) } returns response

        repo.importPlaylist(playlistId)

        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
        // Metadata/entries are still persisted regardless of the toggle
        coVerify {
            playlistDao.upsertImportedPlaylist(
                match { it.name == "NoDL" },
                match { it.size == 2 },
            )
        }
    }

    @Test
    fun `importPlaylist handles server error gracefully`() = runTest {
        coEvery { api.getPlaylist(any(), id = "pl-bad") } returns mapOf(
            "subsonic-response" to mapOf("status" to "failed", "error" to mapOf("message" to "Not found")),
        )

        repo.importPlaylist("pl-bad")

        coVerify(exactly = 0) { playlistDao.upsertAll(any()) }
        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
    }

    @Test
    fun `importPlaylist clears entries when playlist has no tracks`() = runTest {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-empty",
                    "name" to "Empty",
                    "songCount" to 0,
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = "pl-empty") } returns response

        repo.importPlaylist("pl-empty")

        coVerify {
            playlistDao.upsertImportedPlaylist(
                match { it.name == "Empty" },
                match { it.isEmpty() },
            )
        }
    }

    @Test
    fun `refreshImportedPlaylists refreshes local intersect and skips pending`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(
                        mapOf<String, Any?>("id" to "pl-ok", "name" to "OK", "songCount" to 1),
                        mapOf<String, Any?>("id" to "pl-pending", "name" to "Pending", "songCount" to 1),
                        mapOf<String, Any?>("id" to "pl-conflict", "name" to "Conflict", "songCount" to 1),
                        mapOf<String, Any?>("id" to "pl-remote-only", "name" to "Remote", "songCount" to 1),
                    ),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "pl-ok", name = "OK"),
            PlaylistEntity(id = "pl-pending", name = "Pending"),
            PlaylistEntity(id = "pl-conflict", name = "Conflict", isConflicted = true),
            PlaylistEntity(id = "new-123", name = "Temp"),
        )
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-ok") } returns 0
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-pending") } returns 1
        coEvery { playlistDao.getById("pl-ok") } returns PlaylistEntity(id = "pl-ok", name = "OK")
        coEvery { api.getPlaylist(any(), id = "pl-ok") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-ok",
                    "name" to "OK Updated",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "t1", "title" to "Track")),
                ),
            ),
        )
        val upserted = slot<PlaylistEntity>()
        coEvery { playlistDao.upsertImportedPlaylist(capture(upserted), any()) } returns Unit

        repo.refreshImportedPlaylists()

        coVerify { api.getPlaylist(any(), id = "pl-ok") }
        coVerify(exactly = 0) { api.getPlaylist(any(), id = "pl-pending") }
        coVerify(exactly = 0) { api.getPlaylist(any(), id = "pl-conflict") }
        coVerify(exactly = 0) { api.getPlaylist(any(), id = "pl-remote-only") }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
        assertEquals("OK Updated", upserted.captured.name)
    }

    @Test
    fun `refreshImportedPlaylists aborts write when pending appears after fetch`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(
                        mapOf<String, Any?>("id" to "pl-race", "name" to "Race", "songCount" to 1),
                    ),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(PlaylistEntity(id = "pl-race", name = "Race"))
        // Pre-check clear, post-fetch pending
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-race") } returnsMany listOf(0, 1)
        coEvery { playlistDao.getById("pl-race") } returns PlaylistEntity(id = "pl-race", name = "Race")
        coEvery { api.getPlaylist(any(), id = "pl-race") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-race",
                    "name" to "Server Wins",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "t1", "title" to "T")),
                ),
            ),
        )

        repo.refreshImportedPlaylists()

        coVerify { api.getPlaylist(any(), id = "pl-race") }
        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
        coVerify(exactly = 0) { playlistDao.replaceEntries(any(), any()) }
        coVerify(exactly = 0) { playlistDao.upsertAll(any()) }
    }

    @Test
    fun `refreshImportedPlaylists preserves tracks via upsertTracksPreserveCache`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(
                        mapOf<String, Any?>("id" to "pl-ok", "name" to "OK", "songCount" to 1),
                    ),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(PlaylistEntity(id = "pl-ok", name = "OK"))
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-ok") } returns 0
        coEvery { playlistDao.getById("pl-ok") } returns PlaylistEntity(id = "pl-ok", name = "OK")
        coEvery { api.getPlaylist(any(), id = "pl-ok") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-ok",
                    "name" to "OK",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "t1", "title" to "Track")),
                ),
            ),
        )

        repo.refreshImportedPlaylists()

        coVerify { trackDao.upsertTracksPreserveCache(match { it.size == 1 && it[0].id == "t1" }) }
        coVerify(exactly = 0) { trackDao.upsertAll(any()) }
    }

    @Test
    fun `refreshImportedPlaylists aborts when songCount positive but entry missing`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(
                        mapOf<String, Any?>("id" to "pl-bad", "name" to "Bad", "songCount" to 3),
                    ),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "pl-bad", name = "Bad", trackCount = 3),
        )
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-bad") } returns 0
        coEvery { playlistDao.getById("pl-bad") } returns
            PlaylistEntity(id = "pl-bad", name = "Bad", trackCount = 3)
        coEvery { api.getPlaylist(any(), id = "pl-bad") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-bad",
                    "name" to "Bad",
                    "songCount" to 3,
                    // entry omitted — malformed
                ),
            ),
        )

        repo.refreshImportedPlaylists()

        coVerify(exactly = 0) { playlistDao.clearEntries(any()) }
        coVerify(exactly = 0) { playlistDao.replaceEntries(any(), any()) }
        coVerify(exactly = 0) { playlistDao.upsertAll(any()) }
        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
    }

    @Test
    fun `importPlaylist aborts when songCount positive but entry missing`() = runTest {
        coEvery { api.getPlaylist(any(), id = "pl-bad") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-bad",
                    "name" to "Bad",
                    "songCount" to 2,
                ),
            ),
        )

        repo.importPlaylist("pl-bad")

        coVerify(exactly = 0) { playlistDao.upsertAll(any()) }
        coVerify(exactly = 0) { playlistDao.clearEntries(any()) }
        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
    }

    @Test
    fun `loadServerPlaylists returns only non-imported playlists`() = runTest {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(
                        mapOf<String, Any?>("id" to "existing", "name" to "Already Here", "songCount" to 3),
                        mapOf<String, Any?>("id" to "new-one", "name" to "New One", "songCount" to 5),
                    ),
                ),
            ),
        )
        coEvery { api.getPlaylists(any()) } returns response
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "existing", name = "Already Here"),
        )

        val result = repo.loadServerPlaylists()

        assertEquals(1, result.size)
        assertEquals("new-one", result[0].id)
        assertEquals("New One", result[0].name)
        assertEquals(5, result[0].trackCount)
    }

    @Test
    fun `loadServerPlaylists returns empty on API error`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf("status" to "failed"),
        )

        val result = repo.loadServerPlaylists()

        assertTrue(result.isEmpty())
    }

    @Test
    fun `addToPlaylist inserts entries at correct position and enqueues sync`() = runTest {
        coEvery { playlistDao.getEntries("target") } returns emptyList()
        val added = repo.addToPlaylist("target", listOf("t1", "t2"))

        assertEquals(2, added)
        coVerify { playlistDao.addTracksToPlaylist("target", listOf("t1", "t2")) }
        coVerify { pendingChangeDao.insert(match { it.changeType == "add_tracks" && it.payload == "t1,t2" }) }
        coVerify { syncWorker.flushNow() }
    }

    @Test
    fun `addToPlaylist skips already-existing track IDs`() = runTest {
        coEvery { playlistDao.getEntries("target") } returns listOf(
            PlaylistEntryEntity(playlistId = "target", trackId = "t1", position = 0),
        )
        val added = repo.addToPlaylist("target", listOf("t1", "t2"))

        assertEquals(1, added)
        coVerify { playlistDao.addTracksToPlaylist("target", listOf("t2")) }
        coVerify { pendingChangeDao.insert(match { it.changeType == "add_tracks" && it.payload == "t2" }) }
    }

    @Test
    fun `addToPlaylist does not enqueue when all ids already present`() = runTest {
        coEvery { playlistDao.getEntries("target") } returns listOf(
            PlaylistEntryEntity(playlistId = "target", trackId = "t1", position = 0),
        )
        val added = repo.addToPlaylist("target", listOf("t1"))

        assertEquals(0, added)
        coVerify(exactly = 0) { playlistDao.addTracksToPlaylist(any(), any()) }
        coVerify(exactly = 0) { pendingChangeDao.insert(any()) }
    }

    @Test
    fun `addToPlaylist does nothing with empty trackIds`() = runTest {
        val added = repo.addToPlaylist("target", emptyList())

        assertEquals(0, added)
        coVerify(exactly = 0) { playlistDao.addTracksToPlaylist(any(), any()) }
        coVerify(exactly = 0) { pendingChangeDao.insert(any()) }
    }

    @Test
    fun `addToPlaylist starts at position 0 for empty target`() = runTest {
        coEvery { playlistDao.getEntries("empty") } returns emptyList()
        val added = repo.addToPlaylist("empty", listOf("t1"))

        assertEquals(1, added)
        coVerify { playlistDao.addTracksToPlaylist("empty", listOf("t1")) }
    }

    @Test
    fun `loadServerPlaylists throws on network failure`() = runTest {
        coEvery { api.getPlaylists(any()) } throws RuntimeException("Network error")

        try {
            repo.loadServerPlaylists()
            fail("Expected exception")
        } catch (_: Exception) {
            // Expected — exception propagates to caller for ViewModel-level handling
        }
    }

    @Test
    fun `createPlaylist handles DB error gracefully`() = runTest {
        coEvery { playlistDao.upsertAll(any()) } throws RuntimeException("DB error")

        try {
            repo.createPlaylist("Fail")
            fail("Expected exception")
        } catch (_: Exception) {
            // Expected — exception propagates to caller
        }
    }

    @Test
    fun `createPlaylistWithTracksSynced returns server id when flush succeeds`() = runTest {
        coEvery { syncWorker.flushNowAndAwait() } returns true
        every { syncWorker.consumeIdRemap(any()) } returns "server-pl"
        val id = repo.createPlaylistWithTracksSynced("Queue Mix", listOf("t1", "t2"))
        assertEquals("server-pl", id)
        coVerify { pendingChangeDao.insert(match { it.changeType == "create" }) }
        coVerify { pendingChangeDao.insert(match { it.changeType == "add_tracks" && it.payload == "t1,t2" }) }
        coVerify { syncWorker.flushNowAndAwait() }
    }

    @Test
    fun `createPlaylistWithTracksSynced returns null when flush incomplete`() = runTest {
        coEvery { syncWorker.flushNowAndAwait() } returns false
        every { syncWorker.consumeIdRemap(any()) } returns "server-pl"
        val id = repo.createPlaylistWithTracksSynced("Queue Mix", listOf("t1"))
        assertNull(id)
        verify(exactly = 0) { syncWorker.consumeIdRemap(any()) }
    }

    @Test
    fun `importExternal matches and pending`() = runTest {
        coEvery { syncWorker.flushNowAndAwait() } returns false
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { playlistDao.addTracksToPlaylist(any(), any()) } returns 1
        coEvery { matcher.match(match { it.title == "Hit" }) } returns
            TrackEntity(id = "t-hit", title = "Hit", artist = "A")
        coEvery { matcher.match(match { it.title == "Miss" }) } returns null

        val result = repo.importExternal(
            "From Spotify",
            listOf(
                ImportTrackRef(0, "Hit", "A"),
                ImportTrackRef(1, "Miss", "B"),
            ),
        )
        assertEquals(1, result.matched)
        assertEquals(1, result.pending)
        assertTrue(result.playlistId.startsWith("new-"))
        coVerify { pendingEntryDao.upsertAll(match { it.size == 1 && it[0].title == "Miss" }) }
        coVerify { playlistDao.addTracksToPlaylist(result.playlistId, listOf("t-hit")) }
    }

    @Test
    fun `reconcilePendingEntries promotes and deletes pending`() = runTest {
        val pending = PlaylistPendingEntryEntity(
            id = "pend-1",
            playlistId = "pl-1",
            position = 0,
            title = "Later",
            artistName = "Band",
            identityKey = "nm:TRACK:later|band",
        )
        coEvery { pendingEntryDao.getAllUnresolved() } returns listOf(pending)
        coEvery { matcher.match(any()) } returns TrackEntity(id = "t-new", title = "Later", artist = "Band")
        coEvery { playlistDao.getEntries("pl-1") } returns emptyList()
        coEvery { playlistDao.addTracksToPlaylist("pl-1", listOf("t-new")) } returns 1

        val n = repo.reconcilePendingEntries()
        assertEquals(1, n)
        coVerify { pendingEntryDao.deleteById("pend-1") }
        coVerify { playlistDao.addTracksToPlaylist("pl-1", listOf("t-new")) }
    }

    @Test
    fun `onPlaylistDeleted clears pending entries`() = runTest {
        repo.onPlaylistDeleted("pl-x")
        coVerify { pendingEntryDao.deleteByPlaylistId("pl-x") }
    }

    @Test
    fun `setPlaylistVisibility updates Room and enqueues set_public`() = runTest {
        val current = PlaylistEntity(id = "pl-1", name = "Mine", isPublic = false)
        coEvery { playlistDao.getById("pl-1") } returns current

        val updated = repo.setPlaylistVisibility("pl-1", true)

        assertNotNull(updated)
        assertTrue(updated!!.isPublic)
        coVerify {
            playlistDao.upsertAll(match { it.size == 1 && it[0].id == "pl-1" && it[0].isPublic })
        }
        coVerify {
            pendingChangeDao.insert(
                match { it.changeType == "set_public" && it.playlistId == "pl-1" && it.payload == "public=true" },
            )
        }
        coVerify { syncWorker.flushNow() }
    }

    @Test
    fun `setPlaylistVisibility returns null when playlist missing`() = runTest {
        coEvery { playlistDao.getById("missing") } returns null
        assertNull(repo.setPlaylistVisibility("missing", true))
        coVerify(exactly = 0) { pendingChangeDao.insert(any()) }
    }

    @Test
    fun `importPlaylist persists before enqueueing downloads`() = runTest {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-order",
                    "name" to "Order",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "t1", "title" to "T1")),
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = "pl-order") } returns response

        repo.importPlaylist("pl-order")

        coVerifyOrder {
            trackDao.upsertTracksPreserveCache(any())
            playlistDao.upsertImportedPlaylist(any(), any())
            downloadManager.requestDownload("t1", any(), any())
        }
    }

    @Test
    fun `importPlaylist failure before commit enqueues no downloads`() = runTest {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-fail",
                    "name" to "Fail",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "t1", "title" to "T1")),
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = "pl-fail") } returns response
        coEvery { playlistDao.upsertImportedPlaylist(any(), any()) } throws RuntimeException("db")

        val result = runCatching { repo.importPlaylist("pl-fail") }

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
    }

    @Test
    fun `importPlaylist uses canonical server id for entries`() = runTest {
        val response = mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "server-id",
                    "name" to "Canonical",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "t1", "title" to "T1")),
                ),
            ),
        )
        coEvery { api.getPlaylist(any(), id = "requested-id") } returns response

        repo.importPlaylist("requested-id")

        coVerify {
            playlistDao.upsertImportedPlaylist(
                match { it.id == "server-id" },
                match { it.size == 1 && it[0].playlistId == "server-id" },
            )
        }
    }

    @Test
    fun `refreshImportedPlaylists applies legitimate server shrink`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(mapOf("id" to "pl-shrink", "name" to "Shrink")),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(PlaylistEntity(id = "pl-shrink", name = "Shrink"))
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-shrink") } returns 0
        coEvery { playlistDao.getById("pl-shrink") } returns PlaylistEntity(id = "pl-shrink", name = "Shrink")
        coEvery { playlistDao.getEntries("pl-shrink") } returns (0 until 10).map {
            PlaylistEntryEntity(playlistId = "pl-shrink", trackId = "old-$it", position = it)
        }
        coEvery { api.getPlaylist(any(), id = "pl-shrink") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-shrink",
                    "name" to "Shrink",
                    "songCount" to 2,
                    "entry" to listOf(
                        mapOf("id" to "new-0", "title" to "N0"),
                        mapOf("id" to "new-1", "title" to "N1"),
                    ),
                ),
            ),
        )
        val entries = slot<List<PlaylistEntryEntity>>()
        coEvery { playlistDao.upsertImportedPlaylist(any(), capture(entries)) } returns Unit

        repo.refreshImportedPlaylists()

        assertEquals(listOf("new-0", "new-1"), entries.captured.map { it.trackId })
    }

    @Test
    fun `refreshImportedPlaylists clears local entries when server playlist emptied`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(mapOf("id" to "pl-empty2", "name" to "Emptied")),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "pl-empty2", name = "Emptied", trackCount = 3),
        )
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-empty2") } returns 0
        coEvery { playlistDao.getById("pl-empty2") } returns
            PlaylistEntity(id = "pl-empty2", name = "Emptied", trackCount = 3)
        coEvery { playlistDao.getEntries("pl-empty2") } returns (0 until 3).map {
            PlaylistEntryEntity(playlistId = "pl-empty2", trackId = "old-$it", position = it)
        }
        coEvery { api.getPlaylist(any(), id = "pl-empty2") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf("id" to "pl-empty2", "name" to "Emptied", "songCount" to 0),
            ),
        )
        val entries = slot<List<PlaylistEntryEntity>>()
        coEvery { playlistDao.upsertImportedPlaylist(any(), capture(entries)) } returns Unit

        repo.refreshImportedPlaylists()

        assertTrue(entries.captured.isEmpty())
    }

    @Test
    fun `refreshImportedPlaylists skips entries when local changes during fetch`() = runTest {
        val before = listOf(PlaylistEntryEntity(playlistId = "pl-race2", trackId = "old", position = 0))
        val after = before + PlaylistEntryEntity(playlistId = "pl-race2", trackId = "added", position = 1)
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(mapOf("id" to "pl-race2", "name" to "Race")),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(PlaylistEntity(id = "pl-race2", name = "Race"))
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-race2") } returns 0
        coEvery { playlistDao.getById("pl-race2") } returns PlaylistEntity(id = "pl-race2", name = "Race")
        coEvery { playlistDao.getEntries("pl-race2") } returnsMany listOf(before, after)
        coEvery { api.getPlaylist(any(), id = "pl-race2") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-race2",
                    "name" to "Server Name",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "server", "title" to "S")),
                ),
            ),
        )
        val upserted = slot<List<PlaylistEntity>>()
        coEvery { playlistDao.upsertAll(capture(upserted)) } returns Unit

        repo.refreshImportedPlaylists()

        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
        assertEquals("Server Name", upserted.captured[0].name)
        // Local entries were kept, so the count must follow them (2), not server songCount (1).
        assertEquals(2, upserted.captured[0].trackCount)
    }

    @Test
    fun `parser accepts single object playlist and entry shapes`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to mapOf("id" to "single", "name" to "Only One", "songCount" to 1),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns emptyList()
        val serverList = repo.loadServerPlaylists()
        assertEquals(listOf("single"), serverList.map { it.id })

        coEvery { api.getPlaylist(any(), id = "single") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "single",
                    "name" to "Only One",
                    "songCount" to 1,
                    "entry" to mapOf("id" to "t-only", "title" to "Only Track"),
                ),
            ),
        )
        repo.importPlaylist("single")
        coVerify {
            playlistDao.upsertImportedPlaylist(
                match { it.id == "single" },
                match { it.size == 1 && it[0].trackId == "t-only" },
            )
        }
    }

    @Test
    fun `refreshImportedPlaylists keeps entries on missing songCount with local entries`() = runTest {
        val local = listOf(PlaylistEntryEntity(playlistId = "pl-mal", trackId = "old", position = 0))
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(mapOf("id" to "pl-mal", "name" to "Mal")),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(
            PlaylistEntity(id = "pl-mal", name = "Mal", trackCount = 0),
        )
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-mal") } returns 0
        coEvery { playlistDao.getById("pl-mal") } returns PlaylistEntity(id = "pl-mal", name = "Mal", trackCount = 0)
        coEvery { playlistDao.getEntries("pl-mal") } returns local
        coEvery { api.getPlaylist(any(), id = "pl-mal") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf("id" to "pl-mal", "name" to "Mal"),
            ),
        )

        repo.refreshImportedPlaylists()

        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
    }

    @Test
    fun `importPlaylist isolates one auto-download failure and still queues the rest`() = runTest {
        coEvery { api.getPlaylist(any(), id = "pl-i") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-i",
                    "name" to "Import Isolate",
                    "songCount" to 2,
                    "entry" to listOf(
                        mapOf("id" to "t1", "title" to "T1"),
                        mapOf("id" to "t2", "title" to "T2"),
                    ),
                ),
            ),
        )
        coEvery { downloadManager.requestDownload("t1", any(), any()) } throws RuntimeException("enqueue failed")

        repo.importPlaylist("pl-i")

        coVerify { playlistDao.upsertImportedPlaylist(any(), any()) }
        coVerify { downloadManager.requestDownload("t2", any(), any()) }
    }

    @Test
    fun `importPlaylist skips overwrite when outbound pending exists`() = runTest {
        coEvery { playlistDao.getById("pl-p") } returns PlaylistEntity(id = "pl-p", name = "Local", trackCount = 1)
        coEvery { playlistDao.getEntries("pl-p") } returns listOf(
            PlaylistEntryEntity(playlistId = "pl-p", trackId = "local", position = 0),
        )
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-p") } returns 1
        coEvery { api.getPlaylist(any(), id = "pl-p") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-p",
                    "name" to "Server",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "server", "title" to "S")),
                ),
            ),
        )

        repo.importPlaylist("pl-p")

        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
    }

    @Test
    fun `importPlaylist keeps local entries when they change during fetch`() = runTest {
        val before = listOf(PlaylistEntryEntity(playlistId = "pl-race", trackId = "old", position = 0))
        val after = before + PlaylistEntryEntity(playlistId = "pl-race", trackId = "added", position = 1)
        coEvery { playlistDao.getById("pl-race") } returns PlaylistEntity(id = "pl-race", name = "Race", trackCount = 1)
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-race") } returns 0
        coEvery { playlistDao.getEntries("pl-race") } returnsMany listOf(before, after, after)
        coEvery { api.getPlaylist(any(), id = "pl-race") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-race",
                    "name" to "Server",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "server", "title" to "S")),
                ),
            ),
        )
        val upserted = slot<List<PlaylistEntity>>()
        coEvery { playlistDao.upsertAll(capture(upserted)) } returns Unit

        repo.importPlaylist("pl-race")

        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
        assertEquals(2, upserted.captured.last().trackCount)
        assertEquals("Server", upserted.captured.last().name)
    }

    @Test
    fun `importPlaylist commit guard race keeps local entries and skips auto-download`() = runTest {
        val before = listOf(
            PlaylistEntryEntity(playlistId = "pl-guard", trackId = "l1", position = 0),
            PlaylistEntryEntity(playlistId = "pl-guard", trackId = "l2", position = 1),
        )
        coEvery { playlistDao.getById("pl-guard") } returns
            PlaylistEntity(id = "pl-guard", name = "Local", trackCount = 2)
        coEvery { playlistDao.getEntries("pl-guard") } returns before
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-guard") } returns 0
        coEvery { playlistDao.upsertImportedPlaylistIfUnchanged(any(), any(), any()) } returns false
        coEvery { api.getPlaylist(any(), id = "pl-guard") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-guard",
                    "name" to "Server",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "server", "title" to "S")),
                ),
            ),
        )
        val upserted = slot<List<PlaylistEntity>>()
        coEvery { playlistDao.upsertAll(capture(upserted)) } returns Unit

        repo.importPlaylist("pl-guard")

        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
        coVerify(exactly = 0) { downloadManager.requestDownload(any(), any(), any()) }
        assertEquals(2, upserted.captured.last().trackCount)
    }

    @Test
    fun `refreshImportedPlaylists commit guard race keeps local entries and count`() = runTest {
        val local = listOf(
            PlaylistEntryEntity(playlistId = "pl-g", trackId = "l1", position = 0),
            PlaylistEntryEntity(playlistId = "pl-g", trackId = "l2", position = 1),
        )
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf(
                    "playlist" to listOf(mapOf("id" to "pl-g", "name" to "Server")),
                ),
            ),
        )
        coEvery { playlistDao.getAll() } returns
            listOf(PlaylistEntity(id = "pl-g", name = "Local", trackCount = 2))
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-g") } returns 0
        coEvery { playlistDao.getById("pl-g") } returns
            PlaylistEntity(id = "pl-g", name = "Local", trackCount = 2)
        coEvery { playlistDao.getEntries("pl-g") } returns local
        coEvery { playlistDao.upsertImportedPlaylistIfUnchanged(any(), any(), any()) } returns false
        coEvery { api.getPlaylist(any(), id = "pl-g") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-g",
                    "name" to "Server",
                    "songCount" to 1,
                    "entry" to listOf(mapOf("id" to "server", "title" to "S")),
                ),
            ),
        )
        val upserted = slot<List<PlaylistEntity>>()
        coEvery { playlistDao.upsertAll(capture(upserted)) } returns Unit

        repo.refreshImportedPlaylists()

        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
        assertEquals("Server", upserted.captured[0].name)
        assertEquals(2, upserted.captured[0].trackCount)
    }

    @Test
    fun `addToPlaylist rejects missing target without entries or pending change`() = runTest {
        coEvery { playlistDao.getById("gone") } returns null

        val added = repo.addToPlaylist("gone", listOf("t1"))

        assertEquals(0, added)
        coVerify(exactly = 0) { playlistDao.addTracksToPlaylist(any(), any()) }
        coVerify(exactly = 0) { pendingChangeDao.insert(any()) }
    }

    @Test
    fun `re-import merges server fields onto existing playlist row`() = runTest {
        val existing = PlaylistEntity(
            id = "pl-re",
            name = "Keep Name",
            comment = "keep note",
            owner = "owner",
            isPublic = true,
            trackCount = 0,
            coverArt = "old-cover",
            createdAt = 123L,
            fixedCoverKind = "local",
            fixedCoverValue = "covers/x.png",
        )
        coEvery { playlistDao.getById("pl-re") } returns existing
        coEvery { playlistDao.getEntries("pl-re") } returns emptyList()
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-re") } returns 0
        coEvery { pendingChangeDao.pendingTypesForPlaylist("pl-re") } returns emptyList()
        coEvery { api.getPlaylist(any(), id = "pl-re") } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlist" to mapOf(
                    "id" to "pl-re",
                    "songCount" to 0,
                    "entry" to emptyList<Map<String, Any?>>(),
                ),
            ),
        )

        repo.importPlaylist("pl-re")

        coVerify {
            playlistDao.upsertImportedPlaylist(
                match {
                    it.id == "pl-re" &&
                        it.name == "Keep Name" &&
                        it.comment == "keep note" &&
                        it.owner == "owner" &&
                        it.isPublic &&
                        it.coverArt == "old-cover" &&
                        it.createdAt == 123L &&
                        it.fixedCoverValue == "covers/x.png"
                },
                any(),
            )
        }
    }

    @Test
    fun `importExternal persists resolved plus pending track count`() = runTest {
        coEvery { syncWorker.flushNowAndAwait() } returns false
        coEvery { playlistDao.getEntries(any()) } returns emptyList()
        coEvery { matcher.match(any()) } returnsMany listOf(
            TrackEntity(id = "t-hit", title = "Hit"),
            null,
        )

        val result = repo.importExternal(
            name = "Mix",
            rows = listOf(
                ImportTrackRef(position = 0, title = "Hit", artist = "A"),
                ImportTrackRef(position = 1, title = "Miss", artist = "B"),
            ),
        )

        assertEquals(1, result.matched)
        assertEquals(1, result.pending)
        coVerify { playlistDao.setTrackCount(result.playlistId, 2, any()) }
    }

    @Test
    fun `resolvePlaylistId uses worker alias for remapped temp id`() = runTest {
        coEvery { playlistDao.getById("new-1") } returns null
        coEvery { playlistDao.getById("srv-1") } returns PlaylistEntity(id = "srv-1", name = "Mix")
        every { syncWorker.resolveIdAlias("new-1") } returns "srv-1"

        assertEquals("srv-1", repo.resolvePlaylistId("new-1"))
    }

    @Test
    fun `refreshImportedPlaylists does not resurrect playlist deleted during fetch`() = runTest {
        coEvery { api.getPlaylists(any()) } returns mapOf(
            "subsonic-response" to mapOf(
                "status" to "ok",
                "playlists" to mapOf("playlist" to listOf(mapOf("id" to "pl-del", "name" to "Del"))),
            ),
        )
        coEvery { playlistDao.getAll() } returns listOf(PlaylistEntity(id = "pl-del", name = "Del"))
        coEvery { pendingChangeDao.pendingCountForPlaylist("pl-del") } returns 0
        coEvery { playlistDao.getEntries("pl-del") } returns emptyList()
        coEvery { playlistDao.getById("pl-del") } returns null
        coEvery { api.getPlaylist(any(), id = "pl-del") } returns mapOf(
            "subsonic-response" to mapOf(
                "playlist" to mapOf("id" to "pl-del", "name" to "Server", "songCount" to 0),
            ),
        )

        repo.refreshImportedPlaylists()

        coVerify(exactly = 0) { playlistDao.upsertImportedPlaylist(any(), any()) }
        coVerify(exactly = 0) { playlistDao.upsertAll(any()) }
    }
}
