package com.lucasdss.ftpmusic.app.data.db

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.playback.ReplayGainUtil
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/**
 * Real-Room integration tests (in-memory SQLite via Robolectric) for the
 * local-first critical DAO paths: cache-queue atomicity/ordering, queue
 * save transactions, and the 44→45 migration (dedupe + unique index).
 *
 * These are the ONLY tests that exercise actual SQL — every other DAO test
 * mocks the interface, so schema/query bugs previously surfaced only on
 * device. Covers the F8 (duplicate enqueue) and F22 (queue save atomicity)
 * fixes at the SQL layer.
 */
@RunWith(RobolectricTestRunner::class)
class DaosRoomTest {

    private lateinit var db: AppDatabase
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            // No BundledSQLiteDriver / FTS5 callback: Robolectric framework SQLite
            // lacks FTS5 JNI. Production DatabaseModule wires both (ADR 0084).
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun teardown() {
        PlayerHolder.exoPlayer = null
        PlayerHolder.player = null
        db.close()
    }

    // ── CacheQueueDao: F8 atomic enqueue ───────────────────────────────────

    @Test
    fun `insertIgnore dedupes on the unique track_id index`() = runBlocking {
        val dao = db.cacheQueueDao()
        val first = dao.insertIgnore(
            CacheQueueItemEntity(trackId = "t1", remoteUrl = "http://a", priority = 2),
        )
        // Second concurrent-style enqueue for the same track is ignored
        val second = dao.insertIgnore(
            CacheQueueItemEntity(trackId = "t1", remoteUrl = "http://b", priority = 0),
        )
        assertEquals(1L, first)
        assertEquals(-1L, second)
        val rows = dao.getAllFlow().first()
        assertEquals(1, rows.size)
        // The FIRST row wins — the upgrade path must apply priority on it
        assertEquals(2, rows[0].priority)
    }

    @Test
    fun `getNextPendingByPriority returns the highest-priority pending row`() = runBlocking {
        val dao = db.cacheQueueDao()
        dao.insertIgnore(CacheQueueItemEntity(trackId = "p2", remoteUrl = "http://2", priority = 2))
        dao.insertIgnore(CacheQueueItemEntity(trackId = "p0", remoteUrl = "http://0", priority = 0))
        dao.insertIgnore(CacheQueueItemEntity(trackId = "p1", remoteUrl = "http://1", priority = 1))

        // Priority 0 (play-queue urgent window) is always picked first
        assertEquals("p0", dao.getNextPendingByPriority(0)!!.trackId)
        assertEquals("p1", dao.getNextPendingByPriority(1)!!.trackId)
        assertEquals("p2", dao.getNextPendingByPriority(2)!!.trackId)
    }

    @Test
    fun `processing and completed rows are excluded from the worker poll`() = runBlocking {
        val dao = db.cacheQueueDao()
        val id = dao.insertIgnore(
            CacheQueueItemEntity(trackId = "busy", remoteUrl = "http://x", priority = 2),
        ).toInt()
        dao.insertIgnore(CacheQueueItemEntity(trackId = "done", remoteUrl = "http://y", priority = 2))
        dao.updateStatus(id, "processing")

        // Only one pending row remains pickable
        val picked = dao.getNextPendingByPriority(2)
        assertEquals("done", picked!!.trackId)
    }

    // ── QueueDao: F22 atomic save ──────────────────────────────────────────

    @Test
    fun `replaceAllAndState atomically replaces items and state`() = runBlocking {
        val dao = db.queueDao()
        dao.replaceAllAndState(
            listOf(
                QueueItemEntity(trackId = "a", title = "A", url = "http://a", position = 0),
                QueueItemEntity(trackId = "b", title = "B", url = "http://b", position = 1),
            ),
            QueueStateEntity(currentIndex = 1, positionMs = 30_000L, contextSize = 1),
        )

        val items = dao.getAllOnce()
        assertEquals(2, items.size)
        assertEquals("a", items[0].trackId)
        val state = dao.getState()!!
        assertEquals(1, state.currentIndex)
        assertEquals(30_000L, state.positionMs)
        assertEquals(1, state.contextSize)

        // Second save replaces BOTH tables — no residue from the first
        dao.replaceAllAndState(
            listOf(QueueItemEntity(trackId = "c", title = "C", url = "http://c", position = 0)),
            QueueStateEntity(currentIndex = 0, positionMs = 5_000L, contextSize = -1),
        )
        assertEquals(1, dao.getAllOnce().size)
        assertEquals("c", dao.getAllOnce()[0].trackId)
        assertEquals(5_000L, dao.getState()!!.positionMs)
    }

    @Test
    fun `savePositionOnly preserves contextSize and index semantics`() = runBlocking {
        val dao = db.queueDao()
        dao.saveState(QueueStateEntity(currentIndex = 1, positionMs = 9_000L, contextSize = 3))

        dao.savePositionOnly(2, 12_000L)

        val state = dao.getState()!!
        assertEquals(2, state.currentIndex)
        assertEquals(12_000L, state.positionMs)
        assertEquals(3, state.contextSize)
    }

    // ── TrackDao ───────────────────────────────────────────────────────────

    @Test
    fun `watchTracksByIds observes cache status changes for many tracks`() = runBlocking {
        val dao = db.trackDao()
        dao.upsert(TrackEntity(id = "t1", title = "One"))
        dao.upsert(TrackEntity(id = "t2", title = "Two"))

        val flow = dao.watchTracksByIds(listOf("t1", "t2"))
        val initial = flow.first()
        assertEquals(setOf("t1", "t2"), initial.map { it.id }.toSet())

        // A tracks-table write invalidates the flow — one query, not one per track
        dao.upsert(
            TrackEntity(id = "t1", title = "One", cachedFilePath = "/x", cacheSizeBytes = 10, isAutoCached = true),
        )
        val updated = flow.first { it.any { row -> row.id == "t1" && row.cachedFilePath != null } }
        assertTrue(updated.first { it.id == "t1" }.isAutoCached)
        assertNull(updated.first { it.id == "t2" }.cachedFilePath)
    }

    // ── Migration 44→45 ────────────────────────────────────────────────────

    @Test
    fun `migration 44 to 45 dedupes rows and 45 to 46 repairs the unique index`() {
        // Unique per run: Robolectric app data persists across gradle invocations.
        val testDb = "migration-44-46-${System.nanoTime()}.db"
        context.deleteDatabase(testDb)
        // Real framework SQLite at version 44 (raw SupportSQLiteDatabase —
        // MigrationTestHelper would require exported Room schemas).
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDb)
                .callback(object : SupportSQLiteOpenHelper.Callback(44) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE cache_queue_items (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                track_id TEXT NOT NULL,
                                remote_url TEXT NOT NULL,
                                priority INTEGER NOT NULL,
                                status TEXT NOT NULL,
                                is_download INTEGER NOT NULL,
                                retry_count INTEGER NOT NULL DEFAULT 0,
                                downloaded_bytes INTEGER NOT NULL DEFAULT 0,
                                total_bytes INTEGER NOT NULL DEFAULT 0,
                                created_at INTEGER NOT NULL
                            )
                            """.trimIndent(),
                        )
                        // REAL v44 schema: Room auto-generated a NON-unique
                        // index on track_id named index_cache_queue_items_track_id.
                        // 44→45's CREATE UNIQUE INDEX IF NOT EXISTS is a no-op
                        // against it (the bug that crashed devices at v45).
                        db.execSQL(
                            "CREATE INDEX `index_cache_queue_items_track_id` " +
                                "ON `cache_queue_items` (`track_id`)",
                        )
                        // Minimal tables the migration indexes (column names
                        // matter — SQLite validates them at CREATE INDEX time)
                        db.execSQL(
                            "CREATE TABLE tracks (id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, starred_at INTEGER, last_played_at INTEGER, genre TEXT, user_rating INTEGER, is_disliked INTEGER NOT NULL DEFAULT 0)",
                        )
                        db.execSQL(
                            "CREATE TABLE cached_albums (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, artist TEXT, artist_id TEXT)",
                        )
                        db.execSQL(
                            "CREATE TABLE cached_album_tracks (id TEXT PRIMARY KEY NOT NULL, album_id TEXT NOT NULL, title TEXT NOT NULL, artist_id TEXT)",
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build(),
        )
        val db = helper.writableDatabase
        // Duplicates exactly like the F8 bug produced (two enqueues, same track)
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('dup1', 'http://a', 2, 'pending', 0, 1000)",
        )
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('dup1', 'http://a', 0, 'pending', 0, 2000)",
        )
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('solo', 'http://b', 1, 'pending', 0, 3000)",
        )

        AppDatabase.MIGRATION_44_45.migrate(db)

        // Dedup: only the MAX(id) row per track survives (the newest)
        val rows = mutableListOf<String>()
        db.query("SELECT track_id FROM cache_queue_items ORDER BY track_id").use { cursor ->
            while (cursor.moveToNext()) rows.add(cursor.getString(0))
        }
        assertEquals(listOf("dup1", "solo"), rows)

        // 44→45 ALONE leaves the index NON-unique (known no-op against the
        // pre-existing index) — a duplicate insert is still accepted.
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('dup1', 'http://e', 0, 'pending', 0, 6000)",
        )
        var rejected = false
        try {
            db.execSQL(
                "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('dup1', 'http://f', 0, 'pending', 0, 7000)",
            )
        } catch (_: Exception) {
            rejected = true
        }
        assertFalse("44->45 must NOT enforce uniqueness on its own (known no-op)", rejected)

        // 45→46 drops the stale non-unique index and recreates it as UNIQUE —
        // the repair that fixes the device crash.
        AppDatabase.MIGRATION_45_46.migrate(db)

        val dupCount = db.query("SELECT COUNT(*) FROM cache_queue_items WHERE track_id = 'dup1'").use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }
        assertEquals("45->46 dedupes before creating the unique index", 1L, dupCount)

        // Unique index enforced from now on: first insert OK, duplicate rejected
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('fresh', 'http://c', 2, 'pending', 0, 4000)",
        )
        rejected = false
        try {
            db.execSQL(
                "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('fresh', 'http://d', 2, 'pending', 0, 5000)",
            )
        } catch (_: Exception) {
            rejected = true
        }
        assertTrue("Second insert for the same track must be rejected after 45->46", rejected)
        helper.close()
        context.deleteDatabase(testDb)
    }

    @Test
    fun `migration 45 to 46 repairs a device already stuck at 45`() {
        // Simulates the crashed phone state: DB at v45 with the non-unique
        // index and a duplicate row (44→45's dedupe ran, but its unique-index
        // creation was a no-op — duplicates could have been re-inserted).
        val testDb = "migration-45-46-${System.nanoTime()}.db"
        context.deleteDatabase(testDb)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDb)
                .callback(object : SupportSQLiteOpenHelper.Callback(45) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE cache_queue_items (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                track_id TEXT NOT NULL,
                                remote_url TEXT NOT NULL,
                                priority INTEGER NOT NULL,
                                status TEXT NOT NULL,
                                is_download INTEGER NOT NULL,
                                retry_count INTEGER NOT NULL DEFAULT 0,
                                downloaded_bytes INTEGER NOT NULL DEFAULT 0,
                                total_bytes INTEGER NOT NULL DEFAULT 0,
                                created_at INTEGER NOT NULL
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            "CREATE INDEX `index_cache_queue_items_track_id` " +
                                "ON `cache_queue_items` (`track_id`)",
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build(),
        )
        val db = helper.writableDatabase
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('x', 'http://x', 2, 'pending', 0, 1000)",
        )
        db.execSQL(
            "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('x', 'http://y', 0, 'pending', 0, 2000)",
        )

        AppDatabase.MIGRATION_45_46.migrate(db)

        val count = db.query("SELECT COUNT(*) FROM cache_queue_items WHERE track_id = 'x'").use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }
        assertEquals(1L, count)
        var rejected = false
        try {
            db.execSQL(
                "INSERT INTO cache_queue_items (track_id, remote_url, priority, status, is_download, created_at) VALUES ('x', 'http://z', 2, 'pending', 0, 3000)",
            )
        } catch (_: Exception) {
            rejected = true
        }
        assertTrue("Unique index must be enforced after the repair", rejected)
        helper.close()
        context.deleteDatabase(testDb)
    }

    // ── Custom Daily Mix DAOs (v47) ────────────────────────────────────────

    @Test
    fun `seedOnce fills only free slots and is idempotent`() = runBlocking {
        val dao = db.customMixDao()
        dao.insertIfUnderCap(
            CustomMixEntity(name = "User Mix", sourceKind = "genres", genresJson = "Rock"),
            20,
        )
        val seeded = (1..20).map {
            CustomMixEntity(name = "Default $it", sourceKind = "genres", genresJson = "G$it")
        }

        assertTrue(dao.seedOnce(seeded, 20))
        assertEquals("must not overshoot the cap", 20, dao.count())
        assertFalse("second seed must be a no-op", dao.seedOnce(seeded, 20))
        assertEquals(20, dao.count())
    }

    @Test
    fun `insertIfUnderCap rejects the twenty-first mix`() = runBlocking {
        val dao = db.customMixDao()
        repeat(20) { i ->
            dao.insertIfUnderCap(CustomMixEntity(name = "Mix $i", sourceKind = "genres", genresJson = "G"), 20)
        }

        assertEquals(-1L, dao.insertIfUnderCap(CustomMixEntity(name = "Extra", sourceKind = "genres"), 20))
        assertEquals(20, dao.count())
    }

    @Test
    fun `reorderByIds sets Home shelf order`() = runBlocking {
        val dao = db.customMixDao()
        val a = dao.insert(CustomMixEntity(name = "A", sourceKind = "genres", genresJson = "A", sortOrder = 0))
        val b = dao.insert(CustomMixEntity(name = "B", sourceKind = "genres", genresJson = "B", sortOrder = 1))
        val c = dao.insert(CustomMixEntity(name = "C", sourceKind = "genres", genresJson = "C", sortOrder = 2))

        dao.reorderByIds(listOf(c, a, b))

        assertEquals(listOf(c, a, b), dao.getAll().map { it.id })
        assertEquals(listOf(0, 1, 2), dao.getAll().map { it.sortOrder })
    }

    @Test
    fun `deleting a mix cascades daily rows and cache ownership`() = runBlocking {
        val mixDao = db.customMixDao()
        val mixId = mixDao.insert(CustomMixEntity(name = "Rock Mix", sourceKind = "genres", genresJson = "Rock"))
        val genreMixDao = db.genreMixDao()
        genreMixDao.replaceDailyMix(
            "2026-09-10",
            mixId,
            listOf(
                DailyMixTrackEntity(mixId = 0, trackId = "t1", position = 0),
                DailyMixTrackEntity(mixId = 0, trackId = "t2", position = 1),
            ),
        )
        mixDao.upsertCacheTracks(listOf(CustomMixCacheTrackEntity(customMixId = mixId, trackId = "t1")))
        val daily = genreMixDao.getDailyMix("2026-09-10", mixId)!!
        assertEquals(listOf("t1", "t2"), genreMixDao.getDailyMixTrackIds(daily.id))

        mixDao.deleteById(mixId)

        assertNull(genreMixDao.getDailyMix("2026-09-10", mixId))
        assertEquals(emptyList<String>(), mixDao.getOwnedTrackIds(mixId))
    }

    @Test
    fun `daily mix pruning keeps today and yesterday and cascades older tracks`() = runBlocking {
        val mixDao = db.customMixDao()
        val mixId = mixDao.insert(CustomMixEntity(name = "Rock Mix", sourceKind = "genres", genresJson = "Rock"))
        val genreMixDao = db.genreMixDao()
        genreMixDao.replaceDailyMix(
            "2026-09-08",
            mixId,
            listOf(DailyMixTrackEntity(mixId = 0, trackId = "old", position = 0)),
        )
        genreMixDao.replaceDailyMix(
            "2026-09-09",
            mixId,
            listOf(DailyMixTrackEntity(mixId = 0, trackId = "y", position = 0)),
        )
        genreMixDao.replaceDailyMix(
            "2026-09-10",
            mixId,
            listOf(DailyMixTrackEntity(mixId = 0, trackId = "t", position = 0)),
        )
        val oldRow = genreMixDao.getDailyMix("2026-09-08", mixId)!!

        // DM-15 retention floor: yesterday is the anti-repeat/fallback anchor.
        genreMixDao.deleteDailyMixesBefore("2026-09-09", mixId)

        assertNull(genreMixDao.getDailyMix("2026-09-08", mixId))
        assertEquals("older tracks must cascade", 0, genreMixDao.getDailyMixTrackCount(oldRow.id))
        assertNotNull(genreMixDao.getDailyMix("2026-09-09", mixId))
        val today = genreMixDao.getDailyMix("2026-09-10", mixId)!!
        assertEquals(listOf("t"), genreMixDao.getDailyMixTrackIds(today.id))
        assertEquals("2026-09-10", genreMixDao.getLatestDailyMix(mixId)!!.date)
    }

    @Test
    fun `getDailyMixCovers returns distinct covers in position order`() = runBlocking {
        val mixDao = db.customMixDao()
        val mixId = mixDao.insert(CustomMixEntity(name = "Rock Mix", sourceKind = "genres", genresJson = "Rock"))
        val trackDao = db.trackDao()
        trackDao.upsert(TrackEntity(id = "t1", title = "One", coverArtUrl = "ca-1"))
        trackDao.upsert(TrackEntity(id = "t2", title = "Two", coverArtUrl = "ca-2"))
        trackDao.upsert(TrackEntity(id = "t3", title = "Three", coverArtUrl = "ca-1"))
        trackDao.upsert(TrackEntity(id = "t4", title = "Four", coverArtUrl = "ca-4"))
        val genreMixDao = db.genreMixDao()
        genreMixDao.replaceDailyMix(
            "2026-09-10",
            mixId,
            listOf("t1", "t2", "t3", "t4").mapIndexed { i, id ->
                DailyMixTrackEntity(mixId = 0, trackId = id, position = i)
            },
        )
        val daily = genreMixDao.getDailyMix("2026-09-10", mixId)!!

        val covers = genreMixDao.getDailyMixCovers(daily.id).map { it.coverArtUrl }

        assertEquals(listOf("ca-1", "ca-2", "ca-4"), covers)
    }

    @Test
    fun `getDailyMixCovers falls back to album cover when track art null`() = runBlocking {
        val mixDao = db.customMixDao()
        val mixId = mixDao.insert(CustomMixEntity(name = "Album Art Mix", sourceKind = "genres", genresJson = "Rock"))
        val trackDao = db.trackDao()
        trackDao.upsert(TrackEntity(id = "t1", title = "One", albumId = "al1", coverArtUrl = null))
        db.cachedMetadataDao().replaceAlbums(
            listOf(CachedAlbumEntity(id = "al1", name = "Album", coverArt = "album-ca")),
        )
        val genreMixDao = db.genreMixDao()
        genreMixDao.replaceDailyMix(
            "2026-09-10",
            mixId,
            listOf(DailyMixTrackEntity(mixId = 0, trackId = "t1", position = 0)),
        )
        val daily = genreMixDao.getDailyMix("2026-09-10", mixId)!!
        assertEquals(listOf("album-ca"), genreMixDao.getDailyMixCovers(daily.id).map { it.coverArtUrl })
    }

    @Test
    fun `deleteUnpublishedBuilds keeps active and pending ready rows`() = runBlocking {
        val mixDao = db.customMixDao()
        val mixId = mixDao.insert(CustomMixEntity(name = "Sticky Mix", sourceKind = "genres", genresJson = "Rock"))
        val genreMixDao = db.genreMixDao()
        val activeId = genreMixDao.upsertDailyMix(
            DailyMixEntity(
                date = "2026-11-20",
                mixId = mixId,
                version = 1,
                status = DailyMixStatus.READY,
            ),
        ).toInt()
        val pendingId = genreMixDao.upsertDailyMix(
            DailyMixEntity(
                date = "2026-11-21",
                mixId = mixId,
                version = 2,
                status = DailyMixStatus.READY,
            ),
        ).toInt()
        val orphanId = genreMixDao.upsertDailyMix(
            DailyMixEntity(
                date = "2026-11-19",
                mixId = mixId,
                version = 3,
                status = DailyMixStatus.READY,
            ),
        ).toInt()
        val buildingId = genreMixDao.upsertDailyMix(
            DailyMixEntity(
                date = "2026-11-21",
                mixId = mixId,
                version = 4,
                status = DailyMixStatus.BUILDING,
            ),
        ).toInt()
        mixDao.updateActivationPointers(mixId, activeId, pendingId)

        genreMixDao.deleteUnpublishedBuilds(mixId)

        assertNotNull("active ready must survive", genreMixDao.getDailyMixById(activeId))
        assertNotNull("pending ready must survive", genreMixDao.getDailyMixById(pendingId))
        assertNull("orphan ready must go", genreMixDao.getDailyMixById(orphanId))
        assertNull("orphan building must go", genreMixDao.getDailyMixById(buildingId))
        assertEquals(
            listOf(activeId),
            genreMixDao.getActiveDailyMixesForRecipes(listOf(mixId)).map { it.id },
        )
    }

    @Test
    fun `mix source pools filter disliked tracks and join albums and artists`() = runBlocking {
        val trackDao = db.trackDao()
        trackDao.upsert(TrackEntity(id = "g1", title = "G1", genre = "Rock"))
        trackDao.upsert(TrackEntity(id = "g2", title = "G2", genre = "Rock", isDisliked = true))
        trackDao.upsert(TrackEntity(id = "y1", title = "Y1", albumId = "al1"))
        trackDao.upsert(TrackEntity(id = "a1", title = "A1", artistId = "ar1"))
        trackDao.upsert(TrackEntity(id = "a2", title = "A2", artist = "Name Only"))
        db.cachedMetadataDao().replaceAlbums(
            listOf(CachedAlbumEntity(id = "al1", name = "Album", artist = "X", year = 1985)),
        )
        db.cachedMetadataDao().insertNewAlbumsToLedger()

        assertEquals(listOf("g1"), trackDao.getMixTrackIdsByGenre("Rock"))
        assertEquals(listOf("y1"), trackDao.getMixTrackIdsByYearRange(1980, 1989))
        assertEquals(listOf("a1"), trackDao.getMixTrackIdsByArtistIds(listOf("ar1")))
        assertEquals(listOf("a2"), trackDao.getMixTrackIdsByArtistNames(listOf("Name Only")))
    }

    @Test
    fun `mix decade pool excludes disliked albums`() = runBlocking {
        val trackDao = db.trackDao()
        val meta = db.cachedMetadataDao()
        trackDao.upsert(TrackEntity(id = "y1", title = "Y1", albumId = "al1"))
        trackDao.upsert(TrackEntity(id = "y2", title = "Y2", albumId = "al2"))
        meta.replaceAlbums(
            listOf(
                CachedAlbumEntity(id = "al1", name = "Good", artist = "X", year = 1985),
                CachedAlbumEntity(id = "al2", name = "Bad", artist = "Y", year = 1986),
            ),
        )
        meta.insertNewAlbumsToLedger()
        meta.setAlbumDisliked("al2", true)

        assertEquals(listOf("y1"), trackDao.getMixTrackIdsByYearRange(1980, 1989))
    }

    @Test
    fun `mix genre pool excludes disliked album and artist via join`() = runBlocking {
        val trackDao = db.trackDao()
        val meta = db.cachedMetadataDao()
        trackDao.upsert(
            TrackEntity(id = "g1", title = "G1", genre = "Rock", albumId = "al1", artistId = "ar1"),
        )
        trackDao.upsert(
            TrackEntity(id = "g2", title = "G2", genre = "Rock", albumId = "al2", artistId = "ar1"),
        )
        trackDao.upsert(
            TrackEntity(id = "g3", title = "G3", genre = "Rock", albumId = "al1", artistId = "ar2"),
        )
        meta.replaceAlbums(
            listOf(
                CachedAlbumEntity(id = "al1", name = "A1", artist = "X", year = 2000),
                CachedAlbumEntity(id = "al2", name = "A2", artist = "Y", year = 2001),
            ),
        )
        meta.insertNewAlbumsToLedger()
        // ensureArtistLedgerRow reads from cached_artists — seed those first.
        meta.replaceArtists(
            listOf(
                CachedArtistEntity(id = "ar1", name = "Artist One"),
                CachedArtistEntity(id = "ar2", name = "Artist Two"),
            ),
        )
        meta.ensureArtistLedgerRow("ar1")
        meta.ensureArtistLedgerRow("ar2")
        meta.setAlbumDisliked("al2", true)
        meta.setArtistDisliked("ar2", true)

        assertEquals(listOf("g1"), trackDao.getMixTrackIdsByGenre("Rock"))
        assertEquals(listOf("g1"), trackDao.filterMixPlayableIds(listOf("g1", "g2", "g3")))
    }

    @Test
    fun `migration 46 to 47 maps settings and rekeys daily mix on real SQLite`() {
        val testDb = "migration-46-47-${System.nanoTime()}.db"
        context.deleteDatabase(testDb)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDb)
                .callback(object : SupportSQLiteOpenHelper.Callback(46) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE daily_mix (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                "date TEXT NOT NULL, genre TEXT NOT NULL, created_at INTEGER NOT NULL)",
                        )
                        db.execSQL(
                            "CREATE TABLE daily_mix_tracks (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                "mix_id INTEGER NOT NULL, track_id TEXT NOT NULL, position INTEGER NOT NULL)",
                        )
                        db.execSQL(
                            "CREATE TABLE daily_mix_settings (id INTEGER NOT NULL, " +
                                "genre_names_json TEXT NOT NULL, is_custom INTEGER NOT NULL, PRIMARY KEY(id))",
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build(),
        )
        val raw = helper.writableDatabase
        raw.execSQL("INSERT INTO daily_mix_settings (id, genre_names_json, is_custom) VALUES (1, 'Jazz\nBlues', 1)")
        raw.execSQL("INSERT INTO daily_mix (date, genre, created_at) VALUES ('2026-01-01', 'Jazz', 1)")
        raw.execSQL("INSERT INTO daily_mix_tracks (mix_id, track_id, position) VALUES (1, 't1', 0)")

        AppDatabase.MIGRATION_46_47.migrate(raw)

        val names = mutableListOf<String>()
        raw.query("SELECT name FROM custom_mixes ORDER BY id").use { c ->
            while (c.moveToNext()) names.add(c.getString(0))
        }
        assertEquals(listOf("Jazz Mix", "Blues Mix"), names)

        val seededAtNull = raw.query("SELECT seeded_at FROM custom_mix_state WHERE id = 1").use { c ->
            c.moveToFirst()
            c.isNull(0)
        }
        assertFalse("seed marker must be set by the legacy mapping", seededAtNull)

        val columns = mutableListOf<String>()
        raw.query("PRAGMA table_info(daily_mix)").use { c ->
            while (c.moveToNext()) columns.add(c.getString(1))
        }
        assertTrue(columns.contains("mix_id"))
        assertFalse(columns.contains("genre"))

        var settingsGone = false
        try {
            raw.query("SELECT 1 FROM daily_mix_settings LIMIT 1").close()
        } catch (_: Exception) {
            settingsGone = true
        }
        assertTrue("legacy settings table must be dropped", settingsGone)

        helper.close()
        context.deleteDatabase(testDb)
    }

    @Test
    fun `searchArtistsPaged pages through the library and getArtistsByIds resolves names`() = runBlocking {
        val dao = db.cachedMetadataDao()
        dao.replaceArtists(
            (1..75).map { i ->
                CachedArtistEntity(id = "ar$i", name = "Artist %02d".format(i))
            },
        )

        val firstPage = dao.searchArtistsPaged("Artist", limit = 50, offset = 0)
        val secondPage = dao.searchArtistsPaged("Artist", limit = 50, offset = 50)

        assertEquals(50, firstPage.size)
        assertEquals(25, secondPage.size)
        assertEquals(listOf("Artist 01", "Artist 02"), dao.getArtistsByIds(listOf("ar1", "ar2")).map { it.name })
    }

    @Test
    fun `searchAllTracks finds singles with null album_id by title and genre`() = runBlocking {
        val trackDao = db.trackDao()
        trackDao.upsertAll(
            listOf(
                TrackEntity(
                    id = "single-1",
                    title = "Lonely Single",
                    artist = "Solo Act",
                    album = null,
                    albumId = null,
                    genre = "Indie",
                ),
            ),
        )
        val byTitle = trackDao.searchAllTracks("Lonely")
        assertEquals(1, byTitle.size)
        assertNull(byTitle[0].albumId)
        val byGenre = trackDao.searchAllTracks("Indie")
        assertEquals(1, byGenre.size)
        assertEquals("single-1", byGenre[0].id)
    }

    @Test
    fun `migration 47 to 48 adds composite filter columns and backfills favorites`() {
        val testDb = "migration-47-48-${System.nanoTime()}.db"
        context.deleteDatabase(testDb)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDb)
                .callback(object : SupportSQLiteOpenHelper.Callback(47) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE custom_mixes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                "name TEXT NOT NULL, source_kind TEXT NOT NULL, " +
                                "genres_json TEXT NOT NULL, decades_json TEXT NOT NULL, " +
                                "auto_cache INTEGER NOT NULL, is_default INTEGER NOT NULL, created_at INTEGER NOT NULL)",
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build(),
        )
        val raw = helper.writableDatabase
        raw.execSQL(
            "INSERT INTO custom_mixes " +
                "(name, source_kind, genres_json, decades_json, auto_cache, is_default, created_at) " +
                "VALUES ('Favs', 'favoriteArtists', '', '', 0, 0, 1)",
        )
        raw.execSQL(
            "INSERT INTO custom_mixes " +
                "(name, source_kind, genres_json, decades_json, auto_cache, is_default, created_at) " +
                "VALUES ('Rock Mix', 'genres', 'Rock', '', 0, 1, 2)",
        )

        AppDatabase.MIGRATION_47_48.migrate(raw)

        val columns = mutableListOf<String>()
        raw.query("PRAGMA table_info(custom_mixes)").use { c ->
            while (c.moveToNext()) columns.add(c.getString(1))
        }
        assertTrue(columns.contains("artists_json"))
        assertTrue(columns.contains("include_favorite_artists"))

        val favFlag = raw.query("SELECT include_favorite_artists FROM custom_mixes WHERE name = 'Favs'").use { c ->
            c.moveToFirst()
            c.getInt(0)
        }
        val genreFlag = raw.query(
            "SELECT include_favorite_artists FROM custom_mixes WHERE name = 'Rock Mix'",
        ).use { c ->
            c.moveToFirst()
            c.getInt(0)
        }
        assertEquals(1, favFlag)
        assertEquals(0, genreFlag)
        helper.close()
        context.deleteDatabase(testDb)
    }

    @Test
    fun `insertArtistsIgnore fills cache so ensureArtistLedgerRow like sticks`() = runBlocking {
        val meta = db.cachedMetadataDao()
        // Seed one enriched artist — IGNORE must not wipe enrichment on re-insert.
        meta.upsertArtists(
            listOf(
                CachedArtistEntity(
                    id = "ar-keep",
                    name = "Keep",
                    musicbrainzId = "mbid-keep",
                    publicRating = 4.5,
                ),
            ),
        )
        // Simulate Library API artists: one existing, one missing from cache.
        meta.insertArtistsIgnore(
            listOf(
                CachedArtistEntity(id = "ar-keep", name = "Keep Overwrite Attempt", musicbrainzId = null),
                CachedArtistEntity(id = "ar-new", name = "New From API", coverArt = "cov"),
            ),
        )

        val kept = meta.getArtistById("ar-keep")!!
        assertEquals("Keep", kept.name)
        assertEquals("mbid-keep", kept.musicbrainzId)
        assertEquals(4.5, kept.publicRating!!, 0.0)

        val neu = meta.getArtistById("ar-new")!!
        assertEquals("New From API", neu.name)

        // Like path without prior syncArtistLedger — ensure + star must persist.
        meta.ensureArtistLedgerRow("ar-new")
        meta.setArtistStarredAt("ar-new", 1_700_000_000_000L)
        val starred = meta.getStarredArtists()
        assertEquals(1, starred.size)
        assertEquals("ar-new", starred[0].id)
        assertEquals(1_700_000_000_000L, starred[0].starredAt)

        // Dislike path for a cache-only-via-IGNORE artist.
        meta.ensureArtistLedgerRow("ar-keep")
        meta.setArtistDisliked("ar-keep", true, at = 99L)
        assertTrue(meta.getDislikedArtistIds().contains("ar-keep"))
    }

    @Test
    fun `insertAlbumsIgnore fills cache so ensureAlbumLedgerRow like sticks`() = runBlocking {
        val meta = db.cachedMetadataDao()
        meta.upsertAlbums(
            listOf(
                CachedAlbumEntity(
                    id = "al-keep",
                    name = "Keep",
                    musicbrainzId = "mbid-al",
                    publicRating = 3.2,
                ),
            ),
        )
        meta.insertAlbumsIgnore(
            listOf(
                CachedAlbumEntity(id = "al-keep", name = "Overwrite Attempt", musicbrainzId = null),
                CachedAlbumEntity(id = "al-new", name = "New From API", artist = "X", coverArt = "cov"),
            ),
        )

        val kept = meta.getAlbumById("al-keep")!!
        assertEquals("Keep", kept.name)
        assertEquals("mbid-al", kept.musicbrainzId)

        val neu = meta.getAlbumById("al-new")!!
        assertEquals("New From API", neu.name)

        meta.ensureAlbumLedgerRow("al-new")
        meta.setAlbumStarredAt("al-new", 1_700_000_000_000L)
        assertTrue(meta.isAlbumStarred("al-new"))
        assertEquals(1, meta.getStarredAlbums().size)
    }

    @Test
    fun `ensureTrackRow lets like stick without prior track sync`() = runBlocking {
        val tracks = db.trackDao()
        tracks.ensureTrackRow("t-ghost")
        tracks.setStarredAt("t-ghost", 99L)
        assertTrue(tracks.isTrackStarred("t-ghost"))
        tracks.setDisliked("t-ghost", true, at = 100L)
        assertTrue(tracks.isTrackDisliked("t-ghost"))
    }

    @Test
    fun `upsertAlbumsPreserveEnrich keeps notes and mbid across catalog refresh`() = runBlocking {
        val meta = db.cachedMetadataDao()
        meta.upsertAlbums(
            listOf(
                CachedAlbumEntity(
                    id = "al-en",
                    name = "Old",
                    notes = "keep-notes",
                    musicbrainzId = "mbid-al",
                    publicRating = 4.0,
                ),
            ),
        )
        meta.upsertAlbumsPreserveEnrich(
            listOf(
                CachedAlbumEntity(id = "al-en", name = "New Name", songCount = 12, notes = null),
            ),
        )
        val row = meta.getAlbumById("al-en")!!
        assertEquals("New Name", row.name)
        assertEquals(12, row.songCount)
        assertEquals("keep-notes", row.notes)
        assertEquals("mbid-al", row.musicbrainzId)
        assertEquals(4.0, row.publicRating!!, 0.0)
    }

    @Test
    fun `replaceAlbumsDiffPreserveEnrich deletes missing and keeps enrich`() = runBlocking {
        val meta = db.cachedMetadataDao()
        meta.upsertAlbums(
            listOf(
                CachedAlbumEntity(id = "keep", name = "K", notes = "n1", musicbrainzId = "mb1"),
                CachedAlbumEntity(id = "gone", name = "G", notes = "n2"),
            ),
        )
        meta.replaceAlbumsDiffPreserveEnrich(
            listOf(CachedAlbumEntity(id = "keep", name = "K2", songCount = 3)),
        )
        assertNull(meta.getAlbumById("gone"))
        val kept = meta.getAlbumById("keep")!!
        assertEquals("K2", kept.name)
        assertEquals("n1", kept.notes)
        assertEquals("mb1", kept.musicbrainzId)
    }

    @Test
    fun `upsertArtistsPreserveEnrich keeps biography aliases tags`() = runBlocking {
        val meta = db.cachedMetadataDao()
        meta.upsertArtists(
            listOf(
                CachedArtistEntity(
                    id = "ar-1",
                    name = "Artist",
                    biography = "bio",
                    searchAliases = "aka",
                    searchTags = "rock",
                    musicbrainzId = "mb-ar",
                ),
            ),
        )
        meta.upsertArtistsPreserveEnrich(
            listOf(CachedArtistEntity(id = "ar-1", name = "Artist Renamed", albumCount = 5)),
        )
        val row = meta.getArtistById("ar-1")!!
        assertEquals("Artist Renamed", row.name)
        assertEquals(5, row.albumCount)
        assertEquals("bio", row.biography)
        assertEquals("aka", row.searchAliases)
        assertEquals("rock", row.searchTags)
        assertEquals("mb-ar", row.musicbrainzId)
    }

    @Test
    fun `upsertTracksPreserveCache keeps album_id and cache columns on orphan merge`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "t-merge",
                title = "Old",
                albumId = "al-1",
                album = "Album",
                starredAt = 99L,
                cachedFilePath = "/cache/t",
                isDownloaded = true,
                downloadQuality = "original",
                cachedFormat = "FLAC",
            ),
        )
        tracks.upsertTracksPreserveCache(
            listOf(
                TrackEntity(
                    id = "t-merge",
                    title = "New Title",
                    artist = "Solo",
                    albumId = null,
                    album = null,
                ),
            ),
        )
        val row = tracks.getTrack("t-merge")!!
        assertEquals("New Title", row.title)
        assertEquals("al-1", row.albumId)
        assertEquals("Album", row.album)
        assertEquals(99L, row.starredAt)
        assertEquals("/cache/t", row.cachedFilePath)
        assertTrue(row.isDownloaded)
        assertEquals("original", row.downloadQuality)
        assertEquals("FLAC", row.cachedFormat)
        assertEquals(1, tracks.trackCountAll())
    }

    @Test
    fun `upsertTracksPreserveCache merges server RG tags and clears local fill`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "t-rg",
                title = "Loud",
                rgLocalGain = -4f,
                rgLocalPeak = 0.9f,
            ),
        )
        tracks.upsertTracksPreserveCache(
            listOf(
                TrackEntity(
                    id = "t-rg",
                    title = "Loud",
                    rgTrackGain = -3f,
                    rgAlbumGain = -6f,
                    rgTrackPeak = 0.8f,
                ),
            ),
        )
        val row = tracks.getTrack("t-rg")!!
        assertEquals(-3f, row.rgTrackGain)
        assertEquals(-6f, row.rgAlbumGain)
        assertEquals(0.8f, row.rgTrackPeak)
        assertNull(row.rgLocalGain)
        assertNull(row.rgLocalPeak)
    }

    @Test
    fun `upsertTracksPreserveCache keeps local fill when densify omits RG`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "t-local",
                title = "Local",
                rgLocalGain = -5f,
                rgLocalPeak = 0.7f,
            ),
        )
        tracks.upsertTracksPreserveCache(
            listOf(TrackEntity(id = "t-local", title = "Local Updated")),
        )
        val row = tracks.getTrack("t-local")!!
        assertEquals("Local Updated", row.title)
        assertEquals(-5f, row.rgLocalGain)
        assertEquals(0.7f, row.rgLocalPeak)
    }

    @Test
    fun `upsertTracksPreserveCache does not patch live queue when merged tags are unchanged`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "t-same",
                title = "Same",
                rgTrackGain = -3f,
                rgAlbumGain = -6f,
            ),
        )
        val item = MediaItem.Builder()
            .setMediaId("t-same")
            .setMediaMetadata(MediaMetadata.Builder().build())
            .build()
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns item
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player

        tracks.upsertTracksPreserveCache(
            listOf(
                TrackEntity(
                    id = "t-same",
                    title = "Same",
                    rgTrackGain = -3f,
                    rgAlbumGain = null,
                ),
            ),
        )
        ShadowLooper.idleMainLooper()

        verify(exactly = 0) { player.replaceMediaItem(match { true }, match { true }) }
    }

    @Test
    fun `upsertTracksPreserveCache patches live queue when tags newly arrive`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "t-new", title = "New"))
        val item = MediaItem.Builder()
            .setMediaId("t-new")
            .setMediaMetadata(MediaMetadata.Builder().build())
            .build()
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns item
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns item
        val replaced = slot<MediaItem>()
        every { player.replaceMediaItem(0, capture(replaced)) } answers {
            every { player.currentMediaItem } returns replaced.captured
            every { player.getMediaItemAt(0) } returns replaced.captured
        }
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player

        tracks.upsertTracksPreserveCache(
            listOf(TrackEntity(id = "t-new", title = "New", rgTrackGain = -4f)),
        )
        ShadowLooper.idleMainLooper()

        verify { player.replaceMediaItem(0, match { true }) }
        assertEquals(
            -4f,
            replaced.captured.mediaMetadata.extras!!.getFloat(ReplayGainUtil.EXTRA_TRACK_GAIN),
            0.001f,
        )
    }

    @Test
    fun `upsertTracksPreserveCache patches live queue when a new tagged row is inserted`() = runBlocking {
        val tracks = db.trackDao()
        val item = MediaItem.Builder()
            .setMediaId("t-insert")
            .setMediaMetadata(MediaMetadata.Builder().build())
            .build()
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns item
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns item
        val replaced = slot<MediaItem>()
        every { player.replaceMediaItem(0, capture(replaced)) } answers {
            every { player.currentMediaItem } returns replaced.captured
            every { player.getMediaItemAt(0) } returns replaced.captured
        }
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player

        tracks.upsertTracksPreserveCache(
            listOf(TrackEntity(id = "t-insert", title = "Insert", rgTrackGain = -5f)),
        )
        ShadowLooper.idleMainLooper()

        verify { player.replaceMediaItem(0, match { true }) }
        assertEquals(
            -5f,
            replaced.captured.mediaMetadata.extras!!.getFloat(ReplayGainUtil.EXTRA_TRACK_GAIN),
            0.001f,
        )
    }

    @Test
    fun `upsertTracksPreserveCache patches live queue when tagged gains change`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "t-change",
                title = "Change",
                rgTrackGain = -3f,
                rgAlbumGain = -6f,
            ),
        )
        val item = MediaItem.Builder()
            .setMediaId("t-change")
            .setMediaMetadata(MediaMetadata.Builder().build())
            .build()
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns item
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns item
        val replaced = slot<MediaItem>()
        every { player.replaceMediaItem(0, capture(replaced)) } answers {
            every { player.currentMediaItem } returns replaced.captured
            every { player.getMediaItemAt(0) } returns replaced.captured
        }
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player

        tracks.upsertTracksPreserveCache(
            listOf(
                TrackEntity(
                    id = "t-change",
                    title = "Change",
                    rgTrackGain = -1f,
                    rgAlbumGain = -8f,
                ),
            ),
        )
        ShadowLooper.idleMainLooper()

        verify { player.replaceMediaItem(0, match { true }) }
        val extras = replaced.captured.mediaMetadata.extras!!
        assertEquals(-1f, extras.getFloat(ReplayGainUtil.EXTRA_TRACK_GAIN), 0.001f)
        assertEquals(-8f, extras.getFloat(ReplayGainUtil.EXTRA_ALBUM_GAIN), 0.001f)
    }

    @Test
    fun `upsertTracksPreserveCache patches live queue when only album gain changes`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "t-album",
                title = "Album",
                rgTrackGain = -3f,
                rgAlbumGain = -6f,
            ),
        )
        val item = MediaItem.Builder()
            .setMediaId("t-album")
            .setMediaMetadata(MediaMetadata.Builder().build())
            .build()
        val player = mockk<Player>(relaxed = true)
        every { player.mediaItemCount } returns 1
        every { player.getMediaItemAt(0) } returns item
        every { player.currentMediaItemIndex } returns 0
        every { player.currentMediaItem } returns item
        val replaced = slot<MediaItem>()
        every { player.replaceMediaItem(0, capture(replaced)) } answers {
            every { player.currentMediaItem } returns replaced.captured
            every { player.getMediaItemAt(0) } returns replaced.captured
        }
        PlayerHolder.exoPlayer = player
        PlayerHolder.player = player

        tracks.upsertTracksPreserveCache(
            listOf(
                TrackEntity(
                    id = "t-album",
                    title = "Album",
                    rgTrackGain = -3f,
                    rgAlbumGain = -8f,
                ),
            ),
        )
        ShadowLooper.idleMainLooper()

        verify { player.replaceMediaItem(0, match { true }) }
        val extras = replaced.captured.mediaMetadata.extras!!
        assertEquals(-3f, extras.getFloat(ReplayGainUtil.EXTRA_TRACK_GAIN), 0.001f)
        assertEquals(-8f, extras.getFloat(ReplayGainUtil.EXTRA_ALBUM_GAIN), 0.001f)
    }

    @Test
    fun `upsertTracksPreserveCache fills path and mbid from densify onto stub`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "t-path",
                title = "Stub",
                path = null,
                musicbrainzId = null,
                albumId = "al-1",
            ),
        )
        tracks.upsertTracksPreserveCache(
            listOf(
                TrackEntity(
                    id = "t-path",
                    title = "Stub",
                    path = "/music/a.mp3",
                    musicbrainzId = "mb-track",
                    albumId = null,
                ),
            ),
        )
        val row = tracks.getTrack("t-path")!!
        assertEquals("/music/a.mp3", row.path)
        assertEquals("mb-track", row.musicbrainzId)
        assertEquals("al-1", row.albumId)
    }

    @Test
    fun `orphan track without album_id persists and counts once`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsertTracksPreserveCache(
            listOf(
                TrackEntity(id = "orphan", title = "Single", albumId = null, artist = "A"),
                TrackEntity(id = "orphan", title = "Single", albumId = null, artist = "A"),
            ),
        )
        assertEquals(1, tracks.trackCountAll())
        assertNull(tracks.getTrack("orphan")!!.albumId)
    }

    @Test
    fun `getTracksNeedingLocalLufs selects downloaded untagged locals only`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "need",
                title = "Need",
                cachedFilePath = "/cache/need",
                isDownloaded = true,
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "tagged",
                title = "Tagged",
                cachedFilePath = "/cache/tagged",
                isDownloaded = true,
                rgTrackGain = -3f,
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "filled",
                title = "Filled",
                cachedFilePath = "/cache/filled",
                isDownloaded = true,
                rgLocalGain = -4f,
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "stream",
                title = "Stream",
                cachedFilePath = null,
                isDownloaded = false,
            ),
        )
        val need = tracks.getTracksNeedingLocalLufs(10).map { it.id }
        assertEquals(listOf("need"), need)
    }

    @Test
    fun `setLocalReplayGain fills only when OpenSubsonic tags absent`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "untagged",
                title = "U",
                cachedFilePath = "/c/u",
                isDownloaded = true,
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "tagged",
                title = "T",
                cachedFilePath = "/c/t",
                isDownloaded = true,
                rgTrackGain = -2f,
            ),
        )
        tracks.setLocalReplayGain("untagged", -5f, 0.7f)
        tracks.setLocalReplayGain("tagged", -9f, 0.5f)
        assertEquals(-5f, tracks.getTrack("untagged")!!.rgLocalGain)
        assertEquals(0.7f, tracks.getTrack("untagged")!!.rgLocalPeak)
        assertNull(tracks.getTrack("tagged")!!.rgLocalGain)
        assertEquals(-2f, tracks.getTrack("tagged")!!.rgTrackGain)
    }

    @Test
    fun `clearFailedLocalReplayGainSentinels requeues 0 dB peak-null untagged rows`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "failed",
                title = "F",
                cachedFilePath = "/c/f",
                isDownloaded = true,
                rgLocalGain = 0f,
                rgLocalPeak = null,
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "ok-fill",
                title = "O",
                cachedFilePath = "/c/o",
                isDownloaded = true,
                rgLocalGain = 0f,
                rgLocalPeak = 0.8f,
            ),
        )
        assertTrue(tracks.getTracksNeedingLocalLufs(10).isEmpty())
        val cleared = tracks.clearFailedLocalReplayGainSentinels()
        assertEquals(1, cleared)
        assertNull(tracks.getTrack("failed")!!.rgLocalGain)
        assertEquals(0.8f, tracks.getTrack("ok-fill")!!.rgLocalPeak)
        assertEquals(listOf("failed"), tracks.getTracksNeedingLocalLufs(10).map { it.id })
    }

    @Test
    fun `starred paging page0 and page1 are disjoint and short page clears hasMore`() = runBlocking {
        val tracks = db.trackDao()
        val base = 1_700_000_000_000L
        // 3 starred tracks — page size 2 → page0=[newest,next], page1=[oldest], page2=[]
        for (i in 0 until 3) {
            val id = "page-t-$i"
            tracks.ensureTrackRow(id)
            tracks.setStarredAt(id, base + i)
        }
        val page0 = tracks.getStarred(limit = 2, offset = 0)
        val page1 = tracks.getStarred(limit = 2, offset = 2)
        val page2 = tracks.getStarred(limit = 2, offset = 4)
        assertEquals(2, page0.size)
        assertEquals(1, page1.size)
        assertEquals(0, page2.size)
        val ids0 = page0.map { it.id }.toSet()
        val ids1 = page1.map { it.id }.toSet()
        assertTrue(ids0.intersect(ids1).isEmpty())
        assertTrue(page1.size < 2) // hasMore false when short page

        val meta = db.cachedMetadataDao()
        for (i in 0 until 3) {
            val id = "page-al-$i"
            meta.upsertAlbums(listOf(CachedAlbumEntity(id = id, name = "A$i")))
            meta.ensureAlbumLedgerRow(id)
            meta.setAlbumStarredAt(id, base + i)
        }
        val al0 = meta.getStarredAlbums(2, 0)
        val al1 = meta.getStarredAlbums(2, 2)
        assertEquals(2, al0.size)
        assertEquals(1, al1.size)
        assertTrue(al0.map { it.id }.toSet().intersect(al1.map { it.id }.toSet()).isEmpty())
    }

    // ── Pending-unstar survival (YT Music second-tap unlike) ───────────────

    @Test
    fun `reconcileSearchCorpusAgainstCatalog prunes densify ghosts keeps local weight`() = runBlocking {
        val tracks = db.trackDao()
        val meta = db.cachedMetadataDao()
        val genres = db.genreMixDao()

        meta.upsertAlbums(listOf(CachedAlbumEntity(id = "al-1", name = "Keep", songCount = 1)))
        meta.upsertAlbumTracks(
            listOf(CachedAlbumTrackEntity(id = "t-album", albumId = "al-1", title = "Album Song")),
        )
        genres.upsertSongs(
            listOf(
                CachedGenreSongEntity(
                    id = "t-genre",
                    genre = "Rock",
                    title = "Genre Song",
                ),
            ),
        )
        tracks.upsert(TrackEntity(id = "t-album", title = "Album Song", albumId = "al-1"))
        tracks.upsert(TrackEntity(id = "t-genre", title = "Genre Song", genre = "Rock"))
        tracks.upsert(TrackEntity(id = "t-ghost", title = "Ghost densify"))
        tracks.upsert(TrackEntity(id = "t-star", title = "Starred ghost", starredAt = 99L))
        tracks.upsert(TrackEntity(id = "t-played", title = "Played ghost", playCount = 3))
        tracks.upsert(
            TrackEntity(
                id = "t-played-once",
                title = "Last-played ghost",
                playCount = 0,
                lastPlayedAt = 1_700_000_000_000L,
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "t-dl",
                title = "Downloaded ghost",
                isDownloaded = true,
                cachedFilePath = "/dl",
            ),
        )

        val pruned = tracks.reconcileSearchCorpusAgainstCatalog()
        assertEquals(1, pruned)
        assertEquals(6, tracks.trackCountAll())
        assertNull(tracks.getTrack("t-ghost"))
        assertNotNull(tracks.getTrack("t-album"))
        assertNotNull(tracks.getTrack("t-genre"))
        assertNotNull(tracks.getTrack("t-star"))
        assertNotNull(tracks.getTrack("t-played"))
        assertNotNull(tracks.getTrack("t-played-once"))
        assertNotNull(tracks.getTrack("t-dl"))
    }

    @Test
    fun `populateAllTrackGenres preserves pending_unstar_at`() = runBlocking {
        val tracks = db.trackDao()
        val meta = db.cachedMetadataDao()
        tracks.upsert(
            TrackEntity(
                id = "t-pending",
                title = "Pending",
                albumId = "al-p",
                starredAt = null,
                pendingUnstarAt = 1_700_000_000_111L,
            ),
        )
        meta.upsertAlbums(
            listOf(CachedAlbumEntity(id = "al-p", name = "Album", genre = "Rock")),
        )
        meta.upsertAlbumTracks(
            listOf(
                CachedAlbumTrackEntity(
                    id = "t-pending",
                    albumId = "al-p",
                    title = "Pending Updated",
                    artist = "A",
                ),
            ),
        )

        tracks.populateAllTrackGenres()

        val row = tracks.getTrack("t-pending")!!
        assertEquals(1_700_000_000_111L, row.pendingUnstarAt)
        assertNull(row.starredAt)
        assertEquals("Pending Updated", row.title)
    }

    @Test
    fun `populateAllTrackGenres preserves disc_number when cache disc null`() = runBlocking {
        val tracks = db.trackDao()
        val meta = db.cachedMetadataDao()
        tracks.upsert(
            TrackEntity(
                id = "t-disc",
                title = "Disc Song",
                albumId = "al-disc",
                discNumber = 2,
            ),
        )
        meta.upsertAlbums(
            listOf(CachedAlbumEntity(id = "al-disc", name = "Album", genre = "Jazz")),
        )
        meta.upsertAlbumTracks(
            listOf(
                CachedAlbumTrackEntity(
                    id = "t-disc",
                    albumId = "al-disc",
                    title = "Disc Song Updated",
                    artist = "A",
                    discNumber = null,
                ),
            ),
        )

        tracks.populateAllTrackGenres()

        val row = tracks.getTrack("t-disc")!!
        assertEquals(2, row.discNumber)
        assertEquals("Disc Song Updated", row.title)
    }

    @Test
    fun `populateGenresFromCachedGenreSongs preserves disc track and enrichment`() = runBlocking {
        val tracks = db.trackDao()
        val genres = db.genreMixDao()
        tracks.upsert(
            TrackEntity(
                id = "t-genre-preserve",
                title = "Preserve Me",
                albumId = "al-preserve",
                discNumber = 2,
                trackNumber = 5,
                musicbrainzId = "mbid-1",
                publicRating = 4.5,
                publicRatingVotes = 10,
            ),
        )
        genres.upsertSongs(
            listOf(
                CachedGenreSongEntity(
                    id = "t-genre-preserve",
                    genre = "Rock",
                    title = "Genre Song",
                    // trackNumber null → must keep existing tracks.track_number
                ),
            ),
        )

        tracks.populateGenresFromCachedGenreSongs()

        val row = tracks.getTrack("t-genre-preserve")!!
        assertEquals(2, row.discNumber) // genre source has no disc → preserve
        assertEquals(5, row.trackNumber) // genre track null → preserve
        assertEquals("mbid-1", row.musicbrainzId)
        assertEquals(4.5, row.publicRating ?: 0.0, 0.0)
        assertEquals(10, row.publicRatingVotes ?: 0)
    }

    @Test
    fun `populateAllTrackGenres preserves ReplayGain and local LUFS`() = runBlocking {
        val tracks = db.trackDao()
        val meta = db.cachedMetadataDao()
        tracks.upsert(
            TrackEntity(
                id = "t-rg-keep",
                title = "Keep RG",
                albumId = "al-rg",
                rgTrackGain = -2.5f,
                rgAlbumGain = -4f,
                rgTrackPeak = 0.85f,
                rgLocalGain = -3f,
                rgLocalPeak = 0.9f,
            ),
        )
        meta.upsertAlbums(
            listOf(CachedAlbumEntity(id = "al-rg", name = "Album", genre = "Rock")),
        )
        meta.upsertAlbumTracks(
            listOf(
                CachedAlbumTrackEntity(
                    id = "t-rg-keep",
                    albumId = "al-rg",
                    title = "Keep RG Updated",
                    artist = "A",
                ),
            ),
        )

        tracks.populateAllTrackGenres()

        val row = tracks.getTrack("t-rg-keep")!!
        assertEquals("Keep RG Updated", row.title)
        assertEquals(-2.5f, row.rgTrackGain)
        assertEquals(-4f, row.rgAlbumGain)
        assertEquals(0.85f, row.rgTrackPeak)
        assertEquals(-3f, row.rgLocalGain)
        assertEquals(0.9f, row.rgLocalPeak)
    }

    @Test
    fun `populateGenresFromCachedGenreSongs preserves local LUFS fill`() = runBlocking {
        val tracks = db.trackDao()
        val genres = db.genreMixDao()
        tracks.upsert(
            TrackEntity(
                id = "t-lufs-keep",
                title = "Local Fill",
                rgLocalGain = -7f,
                rgLocalPeak = 0.6f,
            ),
        )
        genres.upsertSongs(
            listOf(
                CachedGenreSongEntity(
                    id = "t-lufs-keep",
                    genre = "Jazz",
                    title = "Local Fill Genre",
                ),
            ),
        )

        tracks.populateGenresFromCachedGenreSongs()

        val row = tracks.getTrack("t-lufs-keep")!!
        assertEquals("Local Fill Genre", row.title)
        assertEquals(-7f, row.rgLocalGain)
        assertEquals(0.6f, row.rgLocalPeak)
    }

    @Test
    fun `getAlbumTracks orders by disc then track null disc last`() = runBlocking {
        val meta = db.cachedMetadataDao()
        meta.upsertAlbumTracks(
            listOf(
                CachedAlbumTrackEntity(
                    id = "t21",
                    albumId = "al-multi",
                    title = "D2 T1",
                    discNumber = 2,
                    trackNumber = 1,
                ),
                CachedAlbumTrackEntity(
                    id = "t12",
                    albumId = "al-multi",
                    title = "D1 T2",
                    discNumber = 1,
                    trackNumber = 2,
                ),
                CachedAlbumTrackEntity(
                    id = "t11",
                    albumId = "al-multi",
                    title = "D1 T1",
                    discNumber = 1,
                    trackNumber = 1,
                ),
                CachedAlbumTrackEntity(
                    id = "tnull",
                    albumId = "al-multi",
                    title = "No Disc",
                    discNumber = null,
                    trackNumber = 0,
                ),
            ),
        )

        val ordered = meta.getAlbumTracks("al-multi")

        assertEquals(listOf("t11", "t12", "t21", "tnull"), ordered.map { it.id })
    }

    @Test
    fun `clearStarAndMarkPendingUnstar is atomic`() = runBlocking {
        val tracks = db.trackDao()
        tracks.ensureTrackRow("t-atom")
        tracks.setStarredAt("t-atom", 99L)
        tracks.clearStarAndMarkPendingUnstar("t-atom", 1_700_000_000_222L)
        val row = tracks.getTrack("t-atom")!!
        assertNull(row.starredAt)
        assertEquals(1_700_000_000_222L, row.pendingUnstarAt)
        assertEquals(listOf("t-atom"), tracks.getPendingUnstarIds())
    }

    @Test
    fun `pruneAlbumLedger keeps pending-unstar rows`() = runBlocking {
        val meta = db.cachedMetadataDao()
        // Ledger-only albums (not in cached_albums).
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO albums (id, server_id, name, is_disliked, pending_unstar_at) " +
                "VALUES ('al-pend', '', 'Gone', 0, 1700000000333)",
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO albums (id, server_id, name, is_disliked) " +
                "VALUES ('al-drop', '', 'Drop Me', 0)",
        )

        meta.pruneAlbumLedger()

        val pending = meta.getPendingUnstarAlbumIds()
        assertTrue("pending-unstar album must survive prune", pending.contains("al-pend"))
        assertFalse(pending.contains("al-drop"))
    }

    @Test
    fun `pruneArtistLedger keeps pending-unstar rows`() = runBlocking {
        val meta = db.cachedMetadataDao()
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO artists (id, server_id, name, is_disliked, pending_unstar_at) " +
                "VALUES ('ar-pend', '', 'Gone', 0, 1700000000444)",
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO artists (id, server_id, name, is_disliked) " +
                "VALUES ('ar-drop', '', 'Drop Me', 0)",
        )

        meta.pruneArtistLedger()

        assertTrue(meta.getPendingUnstarArtistIds().contains("ar-pend"))
        assertFalse(meta.getPendingUnstarArtistIds().contains("ar-drop"))
    }

    // ── Artist-view Songs keyset (ADR-0142 pagination) ─────────────────────

    @Test
    fun `getTracksForArtistViewAfter keeps duplicate titles via id tiebreak`() = runBlocking {
        val tracks = db.trackDao()
        // Three same-title rows + one later title; page size 2 ends mid-dupe group.
        tracks.upsert(TrackEntity(id = "id-a", title = "Intro", artistId = "ar-1"))
        tracks.upsert(TrackEntity(id = "id-b", title = "Intro", artistId = "ar-1"))
        tracks.upsert(TrackEntity(id = "id-c", title = "Intro", artistId = "ar-1"))
        tracks.upsert(TrackEntity(id = "id-z", title = "Zebra", artistId = "ar-1"))

        val page1 = tracks.getTracksForArtistView("ar-1", "Artist", limit = 2)
        assertEquals(listOf("id-a", "id-b"), page1.map { it.id })

        val page2 = tracks.getTracksForArtistViewAfter(
            artistId = "ar-1",
            artistName = "Artist",
            cursorTitle = page1.last().title,
            cursorId = page1.last().id,
            limit = 2,
        )
        assertEquals(
            "remaining Intro + Zebra must not be skipped",
            listOf("id-c", "id-z"),
            page2.map { it.id },
        )
    }

    // ── Artist-view Songs sort keysets (ADR-0152) ─────────────────────────

    @Test
    fun `play count desc pages duplicate counts via title and id tiebreak`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "b2", title = "Beta", artistId = "ar-1", playCount = 5))
        tracks.upsert(TrackEntity(id = "a2", title = "Alpha", artistId = "ar-1", playCount = 5))
        tracks.upsert(TrackEntity(id = "a1", title = "Alpha", artistId = "ar-1", playCount = 5))
        tracks.upsert(TrackEntity(id = "zero", title = "Zero", artistId = "ar-1", playCount = 0))
        tracks.upsert(TrackEntity(id = "other", title = "Other", artistId = "ar-2", playCount = 99))

        val page1 = tracks.getTracksForArtistViewByPlayCountDesc("ar-1", "Artist", limit = 2)
        // Same count → title asc, then id asc. The ar-2 row is outside membership.
        assertEquals(listOf("a1", "a2"), page1.map { it.id })

        val page2 = tracks.getTracksForArtistViewAfterByPlayCountDesc(
            artistId = "ar-1",
            artistName = "Artist",
            cursorPlayCount = page1.last().playCount,
            cursorTitle = page1.last().title,
            cursorId = page1.last().id,
            limit = 2,
        )
        assertEquals(listOf("b2", "zero"), page2.map { it.id })

        val page3 = tracks.getTracksForArtistViewAfterByPlayCountDesc(
            artistId = "ar-1",
            artistName = "Artist",
            cursorPlayCount = page2.last().playCount,
            cursorTitle = page2.last().title,
            cursorId = page2.last().id,
            limit = 2,
        )
        assertTrue("cursor exhausted", page3.isEmpty())
    }

    @Test
    fun `play count asc is the mirror image and never skips duplicates`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "b2", title = "Beta", artistId = "ar-1", playCount = 1))
        tracks.upsert(TrackEntity(id = "a2", title = "Alpha", artistId = "ar-1", playCount = 1))
        tracks.upsert(TrackEntity(id = "a1", title = "Alpha", artistId = "ar-1", playCount = 1))
        tracks.upsert(TrackEntity(id = "zero", title = "Zero", artistId = "ar-1", playCount = 0))

        val page1 = tracks.getTracksForArtistViewByPlayCountAsc("ar-1", "Artist", limit = 2)
        assertEquals(listOf("zero", "a1"), page1.map { it.id })

        val page2 = tracks.getTracksForArtistViewAfterByPlayCountAsc(
            artistId = "ar-1",
            artistName = "Artist",
            cursorPlayCount = page1.last().playCount,
            cursorTitle = page1.last().title,
            cursorId = page1.last().id,
            limit = 2,
        )
        assertEquals(listOf("a2", "b2"), page2.map { it.id })
    }

    @Test
    fun `title desc pages duplicate titles via id tiebreak`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "z1", title = "Zebra", artistId = "ar-1"))
        tracks.upsert(TrackEntity(id = "i1", title = "Intro", artistId = "ar-1"))
        tracks.upsert(TrackEntity(id = "i2", title = "Intro", artistId = "ar-1"))
        tracks.upsert(TrackEntity(id = "i3", title = "Intro", artistId = "ar-1"))

        val page1 = tracks.getTracksForArtistViewByTitleDesc("ar-1", "Artist", limit = 2)
        assertEquals(listOf("z1", "i1"), page1.map { it.id })

        val page2 = tracks.getTracksForArtistViewAfterByTitleDesc(
            artistId = "ar-1",
            artistName = "Artist",
            cursorTitle = page1.last().title,
            cursorId = page1.last().id,
            limit = 2,
        )
        assertEquals(listOf("i2", "i3"), page2.map { it.id })
    }

    // ── Artist-view membership split (ADR-0145) ───────────────────────────

    @Test
    fun `getAllTracksForArtistView includes guest on own album excludes coartist on VA`() = runBlocking {
        val tracks = db.trackDao()
        val meta = db.cachedMetadataDao()

        meta.upsertAlbums(
            listOf(
                CachedAlbumEntity(
                    id = "own",
                    name = "Studio",
                    artist = "Caetano",
                    artistId = "ar-cae",
                ),
                CachedAlbumEntity(
                    id = "va",
                    name = "OST",
                    artist = "Original Soundtrack",
                    artistId = "ar-ost",
                ),
            ),
        )
        meta.upsertAlbumTracks(
            listOf(
                CachedAlbumTrackEntity(
                    id = "cae-own",
                    albumId = "own",
                    title = "Own Song",
                    artistId = "ar-cae",
                ),
                CachedAlbumTrackEntity(
                    id = "guest-own",
                    albumId = "own",
                    title = "Guest Song",
                    artistId = "ar-guest",
                ),
                CachedAlbumTrackEntity(
                    id = "cae-va",
                    albumId = "va",
                    title = "Caetano VA",
                    artistId = "ar-cae",
                ),
                CachedAlbumTrackEntity(
                    id = "other-va",
                    albumId = "va",
                    title = "Other VA",
                    artistId = "ar-other",
                ),
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "cae-own",
                title = "Own Song",
                albumId = "own",
                artistId = "ar-cae",
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "guest-own",
                title = "Guest Song",
                albumId = "own",
                artistId = "ar-guest",
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "cae-va",
                title = "Caetano VA",
                albumId = "va",
                artistId = "ar-cae",
            ),
        )
        tracks.upsert(
            TrackEntity(
                id = "other-va",
                title = "Other VA",
                albumId = "va",
                artistId = "ar-other",
            ),
        )

        val ids = tracks.getAllTracksForArtistView("ar-cae", "Caetano").map { it.id }.toSet()
        assertEquals(setOf("cae-own", "guest-own", "cae-va"), ids)
        assertFalse(ids.contains("other-va"))
        assertEquals(3, tracks.countTracksForArtistView("ar-cae", "Caetano"))
    }

    // ── MET-9: targeted cache writes preserve local-weight columns ──────────

    @Test
    fun `ensureTrackRow preserves existing metadata for the cache write path`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "meta1",
                title = "Real Title",
                artist = "Real Artist",
                album = "Real Album",
                durationSeconds = 240,
                playCount = 9,
            ),
        )

        tracks.ensureTrackRow("meta1")

        val row = tracks.getTrack("meta1")!!
        assertEquals("Real Title", row.title)
        assertEquals("Real Artist", row.artist)
        assertEquals("Real Album", row.album)
        assertEquals(240, row.durationSeconds)
        assertEquals(9, row.playCount)
    }

    @Test
    fun `cache updates never clobber play count star rating or dislike`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(
            TrackEntity(
                id = "m1",
                title = "Metrics",
                playCount = 17,
                lastPlayedAt = 1_700_000_000_000,
                starredAt = 1_700_000_000_001,
                userRating = 5,
                isDisliked = true,
            ),
        )

        tracks.markCachedAsAuto("m1", "/cache/m1", 4096, 1_700_000_000_002)
        var row = tracks.getTrack("m1")!!
        assertEquals(17, row.playCount)
        assertEquals(1_700_000_000_000, row.lastPlayedAt)
        assertEquals(1_700_000_000_001, row.starredAt)
        assertEquals(5, row.userRating)
        assertTrue(row.isDisliked)
        assertEquals("/cache/m1", row.cachedFilePath)
        assertTrue(row.isAutoCached)
        assertFalse(row.isDownloaded)

        tracks.markCachedAsDownload("m1", "/cache/m1", 4096, 1_700_000_000_003)
        row = tracks.getTrack("m1")!!
        assertTrue(row.isDownloaded)
        assertFalse(row.isAutoCached)
        assertEquals(17, row.playCount)

        tracks.clearCacheState("m1")
        row = tracks.getTrack("m1")!!
        assertNull(row.cachedFilePath)
        assertNull(row.cacheSizeBytes)
        assertFalse(row.isDownloaded)
        assertFalse(row.isAutoCached)
        assertEquals(17, row.playCount)
        assertEquals(1_700_000_000_001, row.starredAt)
        assertEquals(5, row.userRating)
    }

    @Test
    fun `auto-cache marker preserves an existing download`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "d1", title = "Download"))
        tracks.markCachedAsDownload("d1", "/cache/d1", 2048, 123L)
        tracks.markCachedAsAuto("d1", "/cache/d1", 2048, 456L)

        val row = tracks.getTrack("d1")!!
        assertTrue(row.isDownloaded)
        assertFalse(row.isAutoCached)
    }

    @Test
    fun `promote auto-cache is guarded and does not resurrect a cleared row`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "p1", title = "Auto"))
        tracks.markCachedAsAuto("p1", "/cache/p1", 1024, 1L)

        assertEquals(1, tracks.promoteAutoCacheToDownload("p1"))
        assertTrue(tracks.getTrack("p1")!!.isDownloaded)
        assertFalse(tracks.getTrack("p1")!!.isAutoCached)
        assertEquals(0, tracks.promoteAutoCacheToDownload("p1"))

        tracks.clearDownloadState("p1")
        val cleared = tracks.getTrack("p1")!!
        assertFalse(cleared.isDownloaded)
        assertFalse(cleared.isAutoCached)
    }

    @Test
    fun `CP-6 fallback queries select by genre and artist with cached variants`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsertAll(
            listOf(
                TrackEntity(
                    id = "a",
                    title = "A",
                    genre = "Rock",
                    artistId = "ar-1",
                    cachedFilePath = "/cache/a",
                    playCount = 5,
                ),
                TrackEntity(id = "b", title = "B", genre = "Rock", artistId = "ar-1"),
                TrackEntity(id = "c", title = "C", genre = "Jazz", artistId = "ar-2"),
            ),
        )

        assertEquals(setOf("a", "b"), tracks.getRandomTracksByGenre("Rock", 10).map { it.id }.toSet())
        assertEquals(listOf("a"), tracks.getRandomCachedTracksByGenre("Rock", 10).map { it.id })
        assertEquals(setOf("a", "b"), tracks.getRandomTracksByArtist("ar-1", 10).map { it.id }.toSet())
        assertEquals(listOf("a"), tracks.getRandomCachedTracksByArtist("ar-1", 10).map { it.id })
        assertEquals("a", tracks.getMostPlayed(10).first().id)
        assertEquals(listOf("a"), tracks.getRandomCachedTracks(10).map { it.id })
        assertTrue(tracks.getRandomTracks(10).isNotEmpty())
    }

    // ── v77 download quality columns (ADR-0197) ─────────────────────────────

    @Test
    fun `markCachedAsDownload and markCachedAsAuto record format and level`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "q1", title = "Q1"))

        tracks.markCachedAsDownload("q1", "/c/q1", 1200, 10L, "FLAC", "original")
        var row = tracks.getTrack("q1")!!
        assertEquals("/c/q1", row.cachedFilePath)
        assertEquals(1200, row.cacheSizeBytes)
        assertTrue(row.isDownloaded)
        assertFalse(row.isAutoCached)
        assertEquals("FLAC", row.cachedFormat)
        assertEquals("original", row.downloadQuality)

        // Fresh auto-cache row records the stream baseline level + codec.
        tracks.upsert(TrackEntity(id = "q2", title = "Q2"))
        tracks.markCachedAsAuto("q2", "/c/q2", 900, 11L, "MP3", "high")
        val auto = tracks.getTrack("q2")!!
        assertFalse(auto.isDownloaded)
        assertTrue(auto.isAutoCached)
        assertEquals("MP3", auto.cachedFormat)
        assertEquals("high", auto.downloadQuality)
    }

    @Test
    fun `markCachedAsAuto preserves download level and format when already downloaded`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "q1", title = "Q1"))
        tracks.markCachedAsDownload("q1", "/c/q1", 5000, 10L, "FLAC", "original")

        // A prefetch/auto-cache write on the same row must not downgrade it.
        tracks.markCachedAsAuto("q1", "/c/q1", 5000, 20L, "MP3", "high")

        val row = tracks.getTrack("q1")!!
        assertTrue(row.isDownloaded)
        assertFalse(row.isAutoCached)
        assertEquals("FLAC", row.cachedFormat)
        assertEquals("original", row.downloadQuality)
        assertEquals(20L, row.cachedAt)

        // Auto-cache on a legacy downloaded row (null level/format) leaves them null.
        tracks.upsert(TrackEntity(id = "q3", title = "Q3", isDownloaded = true))
        tracks.markCachedAsAuto("q3", "/c/q3", 100, 30L, "MP3", "high")
        val legacy = tracks.getTrack("q3")!!
        assertTrue(legacy.isDownloaded)
        assertNull(legacy.cachedFormat)
        assertNull(legacy.downloadQuality)
    }

    @Test
    fun `promoteAutoCacheToDownload preserves valid level and normalises missing or invalid levels`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "p1", title = "P1"))
        tracks.markCachedAsAuto("p1", "/c/p1", 1000, 1L, "MP3", "high")
        tracks.upsert(TrackEntity(id = "p2", title = "P2"))
        tracks.markCachedAsAuto("p2", "/c/p2", 1000, 1L, "MP3", null)
        tracks.upsert(TrackEntity(id = "p3", title = "P3", isDownloaded = true))
        tracks.upsert(TrackEntity(id = "p4", title = "P4", isAutoCached = false, isDownloaded = false))
        tracks.upsert(TrackEntity(id = "p5", title = "P5", downloadQuality = "bogus"))

        assertEquals(1, tracks.promoteAutoCacheToDownload("p1", "original"))
        var p1 = tracks.getTrack("p1")!!
        assertTrue(p1.isDownloaded)
        assertFalse(p1.isAutoCached)
        // Recorded HIGH span is kept even when promoted with Original.
        assertEquals("high", p1.downloadQuality)

        assertEquals(1, tracks.promoteAutoCacheToDownload("p2", "saver"))
        val p2 = tracks.getTrack("p2")!!
        assertTrue(p2.isDownloaded)
        assertEquals("saver", p2.downloadQuality)

        // Stream-only spans (is_auto_cached = 0) are promotable too.
        assertEquals(1, tracks.promoteAutoCacheToDownload("p4", "high"))
        assertTrue(tracks.getTrack("p4")!!.isDownloaded)
        assertEquals("high", tracks.getTrack("p4")!!.downloadQuality)

        // Invalid stored key is replaced, not preserved.
        assertEquals(1, tracks.promoteAutoCacheToDownload("p5", "standard"))
        assertEquals("standard", tracks.getTrack("p5")!!.downloadQuality)

        // Already-downloaded and missing rows are not touched.
        assertEquals(0, tracks.promoteAutoCacheToDownload("p3", "saver"))
        assertEquals(0, tracks.promoteAutoCacheToDownload("ghost", "saver"))
        assertNull(tracks.getTrack("p3")!!.downloadQuality)
    }

    @Test
    fun `clear methods reset new columns`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "c1", title = "C1"))
        tracks.markCachedAsDownload("c1", "/c/c1", 100, 1L, "FLAC", "original")

        tracks.clearStaleCachePath("c1")
        var row = tracks.getTrack("c1")!!
        assertTrue(row.isDownloaded)
        assertNull(row.cachedFilePath)
        assertNull(row.cacheSizeBytes)
        assertNull(row.cachedFormat)
        assertNull(row.downloadQuality) // stale span must not keep claiming Original

        tracks.markDownloadIntent("c1")
        row = tracks.getTrack("c1")!!
        assertNull(row.cachedFormat)
        assertNull(row.downloadQuality)
        assertNull(row.cachedFilePath)
        assertNull(row.cacheSizeBytes)

        tracks.markCachedAsDownload("c1", "/c/c1", 100, 2L, "MP3", "standard")
        tracks.clearAutoCacheState("c1")
        row = tracks.getTrack("c1")!!
        assertTrue(row.isDownloaded)
        assertNull(row.cachedFormat)
        assertNull(row.downloadQuality)

        tracks.markCachedAsDownload("c1", "/c/c1", 100, 3L, "MP3", "saver")
        tracks.clearDownloadState("c1")
        row = tracks.getTrack("c1")!!
        assertFalse(row.isDownloaded)
        assertNull(row.cachedFormat)
        assertNull(row.downloadQuality)

        tracks.markCachedAsDownload("c1", "/c/c1", 100, 4L, "OGG", "high")
        tracks.clearCacheState("c1")
        row = tracks.getTrack("c1")!!
        assertFalse(row.isDownloaded)
        assertNull(row.cachedFilePath)
        assertNull(row.cachedFormat)
        assertNull(row.downloadQuality)
    }

    @Test
    fun `populate queries preserve download_quality and cached_format`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "g1", title = "G1", genre = "old"))
        tracks.markCachedAsDownload("g1", "/c/g1", 100, 1L, "FLAC", "original")
        tracks.upsert(TrackEntity(id = "g2", title = "G2"))
        tracks.markCachedAsAuto("g2", "/c/g2", 50, 1L, "MP3", "high")

        db.genreMixDao().upsertSongs(
            listOf(
                CachedGenreSongEntity(id = "g1", genre = "Rock", title = "G1"),
                CachedGenreSongEntity(id = "g2", genre = "Rock", title = "G2"),
            ),
        )
        tracks.populateGenresFromCachedGenreSongs()
        var g1 = tracks.getTrack("g1")!!
        assertEquals("Rock", g1.genre)
        assertEquals("FLAC", g1.cachedFormat)
        assertEquals("original", g1.downloadQuality)
        assertTrue(g1.isDownloaded)
        var g2 = tracks.getTrack("g2")!!
        assertEquals("MP3", g2.cachedFormat)
        assertEquals("high", g2.downloadQuality)
        assertTrue(g2.isAutoCached)

        db.cachedMetadataDao().upsertAlbums(listOf(CachedAlbumEntity(id = "al1", name = "Album", genre = "Jazz")))
        db.cachedMetadataDao().upsertAlbumTracks(listOf(CachedAlbumTrackEntity(id = "g1", albumId = "al1", title = "G1")))
        tracks.populateAllTrackGenres()
        g1 = tracks.getTrack("g1")!!
        assertEquals("Jazz", g1.genre)
        assertEquals("FLAC", g1.cachedFormat)
        assertEquals("original", g1.downloadQuality)
        g2 = tracks.getTrack("g2")!!
        assertEquals("MP3", g2.cachedFormat)
        assertEquals("high", g2.downloadQuality)
    }

    @Test
    fun `resetForDownload rewrites queue row fields and leaves tracks untouched`() = runBlocking {
        val dao = db.cacheQueueDao()
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "r1", title = "R1"))
        tracks.markCachedAsDownload("r1", "/c/r1", 777, 42L, "MP3", "saver")
        val id = dao.insertIgnore(
            CacheQueueItemEntity(
                trackId = "r1",
                remoteUrl = "http://old",
                status = "completed",
                priority = 2,
                isDownload = false,
                requestedQuality = "saver",
                createdAt = 1L,
                downloadedBytes = 777L,
                totalBytes = 777L,
            ),
        ).toInt()
        dao.updateRetryCount(id, 3)

        dao.resetForDownload(
            id = id,
            priority = 1,
            quality = "original",
            url = "http://new?id=r1",
            now = 999L,
        )

        val row = dao.getByTrackId("r1")!!
        assertEquals("pending", row.status)
        assertEquals(0, row.retryCount)
        assertEquals(1, row.priority)
        assertTrue(row.isDownload)
        assertEquals("original", row.requestedQuality)
        assertEquals("http://new?id=r1", row.remoteUrl)
        assertEquals(999L, row.createdAt)

        // Old download stays playable until the worker swaps in the new span.
        val track = tracks.getTrack("r1")!!
        assertTrue(track.isDownloaded)
        assertEquals("/c/r1", track.cachedFilePath)
        assertEquals(777, track.cacheSizeBytes)
        assertEquals("MP3", track.cachedFormat)
        assertEquals("saver", track.downloadQuality)
    }

    @Test
    fun `resetForDownload keeps processing status for an in-flight row`() = runBlocking {
        val dao = db.cacheQueueDao()
        val id = dao.insertIgnore(
            CacheQueueItemEntity(
                trackId = "r2",
                remoteUrl = "http://old",
                status = "processing",
                priority = 1,
                isDownload = true,
                requestedQuality = "high",
                createdAt = 1L,
            ),
        ).toInt()

        dao.resetForDownload(id, 1, "original", "http://new?id=r2", 999L)

        val row = dao.getByTrackId("r2")!!
        assertEquals("processing", row.status)
        assertEquals("original", row.requestedQuality)
        assertEquals("http://new?id=r2", row.remoteUrl)
        assertEquals(999L, row.createdAt)
    }

    @Test
    fun `updateRemoteUrl rewrites only the URL`() = runBlocking {
        val dao = db.cacheQueueDao()
        val id = dao.insertIgnore(
            CacheQueueItemEntity(trackId = "r3", remoteUrl = "http://old", requestedQuality = "high"),
        ).toInt()
        dao.updateRemoteUrl(id, "http://new")
        val row = dao.getByTrackId("r3")!!
        assertEquals("http://new", row.remoteUrl)
        assertEquals("high", row.requestedQuality)
    }

    @Test
    fun `updateRequestedQuality and getByTrackIds`() = runBlocking {
        val dao = db.cacheQueueDao()
        val a = dao.insertIgnore(
            CacheQueueItemEntity(trackId = "m1", remoteUrl = "u1", status = "pending", requestedQuality = "high"),
        ).toInt()
        dao.insertIgnore(CacheQueueItemEntity(trackId = "m2", remoteUrl = "u2", status = "completed", requestedQuality = "saver"))

        dao.updateRequestedQuality(a, "original")
        assertEquals("original", dao.getByTrackId("m1")!!.requestedQuality)
        dao.updateRequestedQuality(a, null)
        assertNull(dao.getByTrackId("m1")!!.requestedQuality)

        val rows = dao.getByTrackIds(listOf("m1", "m2")).associateBy { it.trackId }
        assertEquals(setOf("m1", "m2"), rows.keys)
        assertEquals("saver", rows["m2"]!!.requestedQuality)
        assertTrue(dao.getByTrackIds(listOf("missing")).isEmpty())
        assertTrue(dao.getByTrackIds(emptyList()).isEmpty())
    }

    @Test
    fun `getDownloadedCount and ids reflect v77 rows`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "d1", title = "D1"))
        tracks.markCachedAsDownload("d1", "/c/d1", 10, 1L, "MP3", "high")
        tracks.upsert(TrackEntity(id = "d2", title = "D2"))
        tracks.markCachedAsAuto("d2", "/c/d2", 10, 1L, "MP3", "high")

        assertEquals(1, tracks.getDownloadedCount())
        assertEquals(listOf("d1"), tracks.getDownloadedTrackIds())
    }

    @Test
    fun `recordPromotedSpanMetadata fills stream-only promoted rows and keeps existing fields`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "s1", title = "S1"))
        assertEquals(1, tracks.promoteAutoCacheToDownload("s1", "high"))

        tracks.recordPromotedSpanMetadata("s1", "/c/s1", 4096, "FLAC", 99L)
        val row = tracks.getTrack("s1")!!
        assertEquals("/c/s1", row.cachedFilePath)
        assertEquals(4096, row.cacheSizeBytes)
        assertEquals("FLAC", row.cachedFormat)
        assertEquals(99L, row.cachedAt)
        assertEquals("high", row.downloadQuality)

        // Existing format/timestamp win; null format does not clear it.
        tracks.recordPromotedSpanMetadata("s1", "/c/s1-new", 8192, null, 120L)
        val kept = tracks.getTrack("s1")!!
        assertEquals("/c/s1-new", kept.cachedFilePath)
        assertEquals(8192, kept.cacheSizeBytes)
        assertEquals("FLAC", kept.cachedFormat)
        assertEquals(99L, kept.cachedAt)

        // Non-download rows are untouched by the guarded UPDATE.
        tracks.upsert(TrackEntity(id = "s2", title = "S2"))
        tracks.recordPromotedSpanMetadata("s2", "/c/s2", 100, "MP3", 50L)
        val other = tracks.getTrack("s2")!!
        assertNull(other.cachedFilePath)
        assertNull(other.cachedFormat)
    }

    @Test
    fun `upsertImportedPlaylistIfUnchanged guards against stale snapshots atomically`() = runBlocking {
        val dao = db.playlistDao()
        dao.upsertAll(listOf(PlaylistEntity(id = "pl1", name = "Local", trackCount = 1)))
        val localEntry = PlaylistEntryEntity(playlistId = "pl1", trackId = "old", position = 0)
        dao.upsertEntries(listOf(localEntry))

        val serverMeta = PlaylistEntity(id = "pl1", name = "Server", trackCount = 1)
        val serverEntries = listOf(PlaylistEntryEntity(playlistId = "pl1", trackId = "new", position = 0))

        // Expected snapshot differs (simulates a local mutation before commit).
        assertFalse(
            dao.upsertImportedPlaylistIfUnchanged(
                serverMeta,
                serverEntries,
                listOf(PlaylistEntryEntity(playlistId = "pl1", trackId = "different", position = 0)),
            ),
        )
        assertEquals("Local", dao.getById("pl1")!!.name)
        assertEquals(listOf("old"), dao.getEntries("pl1").map { it.trackId })

        // Matching snapshot commits meta + entries.
        assertTrue(dao.upsertImportedPlaylistIfUnchanged(serverMeta, serverEntries, listOf(localEntry)))
        assertEquals("Server", dao.getById("pl1")!!.name)
        assertEquals(listOf("new"), dao.getEntries("pl1").map { it.trackId })
    }

    @Test
    fun `clearConflict clears persisted flags without touching metadata`() = runBlocking {
        val dao = db.playlistDao()
        dao.upsertAll(
            listOf(
                PlaylistEntity(
                    id = "plc",
                    name = "Keep Name",
                    trackCount = 4,
                    isConflicted = true,
                    conflictMessage = "Server rejected rename",
                ),
            ),
        )

        dao.clearConflict("plc", 123L)

        val row = dao.getById("plc")!!
        assertFalse(row.isConflicted)
        assertNull(row.conflictMessage)
        assertEquals("Keep Name", row.name)
        assertEquals(4, row.trackCount)
        // Missing row is a harmless no-op.
        dao.clearConflict("missing", 124L)
    }

    @Test
    fun `pending playlist change types and cancellation are scoped per playlist`() = runBlocking {
        val pending = db.pendingPlaylistChangeDao()
        pending.insert(PendingPlaylistChangeEntity(id = 1, playlistId = "plc", changeType = "rename", payload = "name=A"))
        pending.insert(PendingPlaylistChangeEntity(id = 2, playlistId = "plc", changeType = "add_tracks", payload = "t1"))
        pending.insert(PendingPlaylistChangeEntity(id = 3, playlistId = "other", changeType = "rename", payload = "name=B"))

        assertEquals(setOf("rename", "add_tracks"), pending.pendingTypesForPlaylist("plc").toSet())
        pending.deletePendingForPlaylist("plc")
        assertTrue(pending.pendingTypesForPlaylist("plc").isEmpty())
        assertEquals(listOf("rename"), pending.pendingTypesForPlaylist("other"))
    }

    @Test
    fun `auto cache replacing a poison download demotes download flags and metadata`() = runBlocking {
        val tracks = db.trackDao()
        tracks.upsert(TrackEntity(id = "p1", title = "P"))
        tracks.markCachedAsDownload("p1", "/old/span", 100, 1L, "FLAC", "original")

        tracks.markCachedAsAutoReplacingDownload("p1", "/new/span", 200, 2L, "MP3", "high")

        val row = tracks.getTrack("p1")!!
        assertFalse(row.isDownloaded)
        assertTrue(row.isAutoCached)
        assertEquals("/new/span", row.cachedFilePath)
        assertEquals(200, row.cacheSizeBytes)
        assertEquals("MP3", row.cachedFormat)
        assertEquals("high", row.downloadQuality)
        assertEquals(2L, row.cachedAt)
    }

    @Test
    fun `playlist track count includes pending entries and recomputes after removal`() = runBlocking {
        val dao = db.playlistDao()
        val pendingEntries = db.playlistPendingEntryDao()
        dao.upsertAll(listOf(PlaylistEntity(id = "plp", name = "Pending Mix", trackCount = 0)))
        pendingEntries.upsertAll(
            listOf(
                PlaylistPendingEntryEntity(
                    id = "pend-1",
                    playlistId = "plp",
                    position = 0,
                    title = "Missing Song",
                    identityKey = "nm:TRACK:missing|",
                ),
            ),
        )

        val count = dao.addTracksToPlaylist("plp", listOf("t1"))
        assertEquals(2, count)
        assertEquals(2, dao.getById("plp")!!.trackCount)

        pendingEntries.deleteById("pend-1")
        dao.recomputeTrackCount("plp")
        assertEquals(1, dao.getById("plp")!!.trackCount)
    }
}
