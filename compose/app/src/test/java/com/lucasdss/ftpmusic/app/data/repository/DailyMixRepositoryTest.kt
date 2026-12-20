package com.lucasdss.ftpmusic.app.data.repository

import com.lucasdss.ftpmusic.app.data.cache.MixCacheCoordinator
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverStore
import com.lucasdss.ftpmusic.app.data.db.ArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedGenreEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.CustomMixDao
import com.lucasdss.ftpmusic.app.data.db.CustomMixEntity
import com.lucasdss.ftpmusic.app.data.db.CustomMixStateEntity
import com.lucasdss.ftpmusic.app.data.db.DailyMixEntity
import com.lucasdss.ftpmusic.app.data.db.GenreMixDao
import com.lucasdss.ftpmusic.app.data.db.ListenEventDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DailyMixRepositoryTest {

    private val customMixDao: CustomMixDao = mockk(relaxed = true)
    private val genreMixDao: GenreMixDao = mockk(relaxed = true)
    private val trackDao: TrackDao = mockk(relaxed = true)
    private val metadataDao: CachedMetadataDao = mockk(relaxed = true)
    private val listenEventDao: ListenEventDao = mockk(relaxed = true)
    private val mixCacheCoordinator: MixCacheCoordinator = mockk(relaxed = true)
    private val coverStore: CollectionCoverStore = mockk(relaxed = true)
    private val userCoverLibrary: com.lucasdss.ftpmusic.app.data.cover.UserCoverLibrary =
        mockk(relaxed = true)
    private val testDispatcher = UnconfinedTestDispatcher()
    private val repository = DailyMixRepository(
        customMixDao,
        genreMixDao,
        trackDao,
        metadataDao,
        listenEventDao,
        mixCacheCoordinator,
        coverStore,
        userCoverLibrary,
        testDispatcher,
        // Passthrough: production wires Room withTransaction via DatabaseModule.
        object : DbTransactionRunner {
            override suspend fun <T> run(block: suspend () -> T): T = block()
        },
    )

    private val today = java.time.LocalDate.now().toString()
    private val yesterday = java.time.LocalDate.now().minusDays(1).toString()

    private fun mixEntity(
        id: Long = 1L,
        name: String = "Rock Mix",
        kind: String = DailyMixRepository.KIND_GENRES,
        genres: String = "Rock",
        decades: String = "",
        artists: String = "",
        includeFavorites: Boolean = false,
        autoCache: Boolean = false,
        allowCrossMixFill: Boolean = false,
        isDefault: Boolean = true,
        activeDailyMixId: Int? = null,
        pendingDailyMixId: Int? = null,
    ) = CustomMixEntity(
        id = id,
        name = name,
        sourceKind = kind,
        genresJson = genres,
        decadesJson = decades,
        artistsJson = artists,
        includeFavoriteArtists = includeFavorites,
        autoCache = autoCache,
        allowCrossMixFill = allowCrossMixFill,
        isDefault = isDefault,
        activeDailyMixId = activeDailyMixId,
        pendingDailyMixId = pendingDailyMixId,
    )

    private fun track(id: String, albumId: String? = "al-$id", artistId: String? = null) =
        TrackEntity(id = id, title = "T $id", artist = "A", albumId = albumId, artistId = artistId)

    private fun songInfo(id: String) = com.lucasdss.ftpmusic.app.playback.DailyMixGenerator.SongInfo(
        id = id,
        title = "T $id",
        artist = "A",
        albumId = "al-$id",
        duration = 200,
        trackNumber = 1,
        coverArt = null,
    )

    private fun seeded() {
        coEvery { customMixDao.getState() } returns CustomMixStateEntity(seededAt = 1L)
        // Default: SQL parent-dislike filter is identity (tests that need exclusion
        // override filterMixPlayableIds).
        coEvery { trackDao.filterMixPlayableIds(any()) } coAnswers {
            @Suppress("UNCHECKED_CAST")
            invocation.args[0] as List<String>
        }
        coEvery { metadataDao.getDislikedArtistNames() } returns emptyList()
        // DM-16 defaults: versioned build path + activation pointers.
        coEvery { genreMixDao.getLatestDailyMix(any()) } returns null
        coEvery { genreMixDao.getActiveDailyMix(any()) } returns null
        coEvery { genreMixDao.getPendingDailyMix(any()) } returns null
        coEvery { genreMixDao.getDailyMixByStatus(any(), any()) } returns null
        coEvery { genreMixDao.getSupersededDailyMixes(any(), any()) } returns emptyList()
        coEvery { genreMixDao.getAllReadyDailyMixes() } returns emptyList()
        coEvery { listenEventDao.getDistinctTrackIdsSince(any()) } returns emptyList()
        coEvery { genreMixDao.upsertDailyMix(any()) } coAnswers {
            val entity = invocation.args[0] as DailyMixEntity
            100L + entity.mixId
        }
        coEvery { genreMixDao.getDailyMixById(any()) } coAnswers {
            val id = invocation.args[0] as Int
            DailyMixEntity(
                id = id,
                date = today,
                mixId = (id - 100).toLong(),
                version = 1,
                status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
            )
        }
        coEvery { customMixDao.getById(any()) } coAnswers {
            val id = invocation.args[0] as Long
            mixEntity(id = id)
        }
    }

    // ── Seeding ──────────────────────────────────────────────────────────────

    @Test
    fun `seedIfNeeded seeds top 20 once and marks state`() = runTest {
        coEvery { customMixDao.getState() } returns null
        coEvery { genreMixDao.getTopGenres() } returns (1..25).map {
            CachedGenreEntity(name = "G$it", songCount = 100 - it)
        }
        val inserted = slot<List<CustomMixEntity>>()
        coEvery { customMixDao.seedOnce(capture(inserted), any()) } returns true

        repository.seedIfNeeded()

        assertEquals(20, inserted.captured.size)
        assertEquals("G1 Mix", inserted.captured[0].name)
        assertTrue(inserted.captured.all { it.isDefault })
        coVerify { customMixDao.seedOnce(any(), DailyMixRepository.MAX_MIXES) }
    }

    @Test
    fun `seedIfNeeded is a no-op once seeded`() = runTest {
        coEvery { customMixDao.getState() } returns CustomMixStateEntity(seededAt = 123L)

        repository.seedIfNeeded()

        coVerify(exactly = 0) { customMixDao.seedOnce(any(), any()) }
    }

    @Test
    fun `seedIfNeeded is a no-op with no genres`() = runTest {
        coEvery { customMixDao.getState() } returns null
        coEvery { genreMixDao.getTopGenres() } returns emptyList()

        repository.seedIfNeeded()

        coVerify(exactly = 0) { customMixDao.seedOnce(any(), any()) }
        coVerify(exactly = 0) { customMixDao.upsertState(any()) }
    }

    // ── Mapping / queries ────────────────────────────────────────────────────

    @Test
    fun `getAll maps composite filters to domain`() = runTest {
        coEvery { customMixDao.getAll() } returns listOf(
            mixEntity(id = 1L, genres = "Rock\nJazz", decades = "80s", artists = "ar1"),
            mixEntity(id = 2L, kind = DailyMixRepository.KIND_FAVORITE_ARTISTS, genres = ""),
        )

        val mixes = repository.getAll()

        assertEquals(listOf("Rock", "Jazz"), mixes[0].filters.genres)
        assertEquals(listOf("80s"), mixes[0].filters.decades)
        assertEquals(listOf("ar1"), mixes[0].filters.artistIds)
        assertTrue("legacy favoriteArtists keeps dynamic behavior", mixes[1].filters.includeFavoriteArtists)
    }

    @Test
    fun `allMixGenreNames collects and dedupes every mix dimension`() = runTest {
        coEvery { customMixDao.getAll() } returns listOf(
            mixEntity(id = 1L, genres = "Rock\nJazz", decades = "90s"),
            mixEntity(id = 2L, kind = DailyMixRepository.KIND_MIXED, genres = "Jazz\nBlues", artists = "ar1"),
        )

        assertEquals(listOf("Rock", "Jazz", "Blues"), repository.allMixGenreNames())
    }

    @Test
    fun `missingSourceGenres reports genres no longer in the library`() = runTest {
        coEvery { customMixDao.getAll() } returns listOf(
            mixEntity(id = 1L, genres = "Rock\nGone"),
            mixEntity(id = 2L, genres = "Rock"),
        )
        coEvery { genreMixDao.getTopGenres() } returns listOf(CachedGenreEntity(name = "Rock", songCount = 5))

        assertEquals(mapOf(1L to listOf("Gone")), repository.missingSourceGenres())
    }

    @Test
    fun `hasMixes reflects the recipe count`() = runTest {
        coEvery { customMixDao.count() } returns 3
        assertTrue(repository.hasMixes())
        coEvery { customMixDao.count() } returns 0
        assertTrue(!repository.hasMixes())
    }

    // ── CRUD ─────────────────────────────────────────────────────────────────

    @Test
    fun `addMix rejects when at capacity`() = runTest {
        coEvery { customMixDao.insertIfUnderCap(any(), DailyMixRepository.MAX_MIXES) } returns -1L

        assertNull(repository.addMix("New", MixFilters(genres = listOf("Rock")), false))
        coVerify { customMixDao.insertIfUnderCap(any(), DailyMixRepository.MAX_MIXES) }
    }

    @Test
    fun `addMix keeps every genre without a cap and stores artist ids`() = runTest {
        val inserted = slot<CustomMixEntity>()
        coEvery { customMixDao.maxSortOrder() } returns 4
        coEvery { customMixDao.insertIfUnderCap(capture(inserted), any()) } returns 9L
        val genres = (1..12).map { "G$it" }

        val id = repository.addMix(
            "  Big Mix  ",
            MixFilters(genres = genres, artistIds = listOf("ar1", "ar2"), includeFavoriteArtists = true),
            autoCache = true,
        )

        assertEquals(9L, id)
        assertEquals("Big Mix", inserted.captured.name)
        assertEquals(12, DailyMixRepository.decodeNames(inserted.captured.genresJson).size)
        assertEquals(listOf("ar1", "ar2"), DailyMixRepository.decodeNames(inserted.captured.artistsJson))
        assertTrue(inserted.captured.includeFavoriteArtists)
        assertEquals(DailyMixRepository.KIND_MIXED, inserted.captured.sourceKind)
        assertTrue(inserted.captured.autoCache)
        assertEquals(5, inserted.captured.sortOrder)
    }

    @Test
    fun `reorderMixes writes ordered ids`() = runTest {
        repository.reorderMixes(listOf(3L, 1L, 2L))
        coVerify { customMixDao.reorderByIds(listOf(3L, 1L, 2L)) }
    }

    @Test
    fun `addMix rejects a blank name or empty filters`() = runTest {
        assertNull(repository.addMix("   ", MixFilters(genres = listOf("Rock")), false))
        assertNull(repository.addMix("X", MixFilters(), false))
        coVerify(exactly = 0) { customMixDao.insertIfUnderCap(any(), any()) }
    }

    @Test
    fun `addMix drops unknown decades but keeps valid ones`() = runTest {
        val inserted = slot<CustomMixEntity>()
        coEvery { customMixDao.insertIfUnderCap(capture(inserted), any()) } returns 1L

        repository.addMix("Old", MixFilters(decades = listOf("80s", "bogus", "90s")), false)

        assertEquals(listOf("80s", "90s"), DailyMixRepository.decodeNames(inserted.captured.decadesJson))
    }

    @Test
    fun `updateMix filter change regenerates and reconciles cache`() = runTest {
        val old = mixEntity(id = 5L, genres = "Rock")
        coEvery { customMixDao.getById(5L) } returns old
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(old)
        coEvery { trackDao.getMixTrackIdsByGenre(any()) } returns listOf("t1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("t1"))
        coEvery { genreMixDao.getDailyMix(any(), 5L) } returns null
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        repository.updateMix(5L, "New Name", MixFilters(genres = listOf("Jazz")), autoCache = false)

        coVerify { customMixDao.update(match { it.name == "New Name" && it.genresJson == "Jazz" }) }
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 5L }) }
        coVerify { mixCacheCoordinator.onSourceChanged(5L, listOf("t1")) }
    }

    @Test
    fun `updateMix name-only change does not touch generation or cache`() = runTest {
        val old = mixEntity(id = 5L, genres = "Rock")
        coEvery { customMixDao.getById(5L) } returns old

        repository.updateMix(5L, "Renamed", MixFilters(genres = listOf("Rock")), autoCache = false)

        coVerify { customMixDao.update(match { it.name == "Renamed" }) }
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
        coVerify(exactly = 0) { mixCacheCoordinator.onSourceChanged(any(), any()) }
        coVerify(exactly = 0) { mixCacheCoordinator.onDisabled(any()) }
    }

    @Test
    fun `updateMix auto-cache off evicts exclusives`() = runTest {
        val old = mixEntity(id = 5L, genres = "Rock", autoCache = true)
        coEvery { customMixDao.getById(5L) } returns old

        repository.updateMix(5L, "Rock Mix", MixFilters(genres = listOf("Rock")), autoCache = false)

        coVerify { mixCacheCoordinator.onDisabled(5L) }
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
    }

    @Test
    fun `updateMix auto-cache on caches active tracklist only`() = runTest {
        val old = mixEntity(id = 5L, genres = "Rock", autoCache = false, activeDailyMixId = 7)
        coEvery { customMixDao.getById(5L) } returns old
        coEvery { genreMixDao.getActiveDailyMix(5L) } returns
            DailyMixEntity(id = 7, date = today, mixId = 5L, version = 1)
        coEvery { genreMixDao.getDailyMixTrackIds(7) } returns listOf("t1", "t2")

        repository.updateMix(5L, "Rock Mix", MixFilters(genres = listOf("Rock")), autoCache = true)

        coVerify { mixCacheCoordinator.onSourceChanged(5L, listOf("t1", "t2")) }
    }

    @Test
    fun `updateMix auto-cache on regenerates when no active list exists`() = runTest {
        val old = mixEntity(id = 5L, genres = "Rock", autoCache = false)
        coEvery { customMixDao.getById(5L) } returns old
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(old)
        coEvery { customMixDao.getById(5L) } returns old
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("g1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("g1"))
        coEvery { genreMixDao.getActiveDailyMix(5L) } returns null

        repository.updateMix(5L, "Rock Mix", MixFilters(genres = listOf("Rock")), autoCache = true)

        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 5L }) }
        coVerify { mixCacheCoordinator.onSourceChanged(5L, listOf("g1")) }
    }

    @Test
    fun `deleteMix evicts cache ownership then deletes`() = runTest {
        repository.deleteMix(9L)

        coVerify { mixCacheCoordinator.onDeleted(9L) }
        coVerify { customMixDao.deleteById(9L) }
    }

    // ── Pool resolution / generation ─────────────────────────────────────────

    @Test
    fun `generateAll ANDs dimensions and ORs picks within a dimension`() = runTest {
        val mix = mixEntity(
            id = 1L,
            kind = DailyMixRepository.KIND_MIXED,
            genres = "Rock\nJazz",
            decades = "80s",
            artists = "ar1",
        )
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        // Genres union: t1, t2, t3. Decade: t2, t3, t4. Artist: t3, t5.
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("t1", "t2", "t3")
        coEvery { trackDao.getMixTrackIdsByGenre("Jazz") } returns listOf("t2", "t3")
        coEvery { trackDao.getMixTrackIdsByYearRange(1980, 1989) } returns listOf("t2", "t3", "t4")
        coEvery { trackDao.getMixTrackIdsByArtistIds(listOf("ar1")) } returns listOf("t3", "t5")
        coEvery { metadataDao.getArtistsByIds(listOf("ar1")) } returns
            listOf(CachedArtistEntity(id = "ar1", name = "Artist One"))
        coEvery { trackDao.getMixTrackIdsByArtistNames(listOf("Artist One")) } returns listOf("t3")
        coEvery { trackDao.getTracksByIds(listOf("t3")) } returns listOf(track("t3"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        val produced = repository.generateAll(today, manual = false)

        assertEquals(1, produced)
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
    }

    @Test
    fun `generateAll treats an empty dimension as a wildcard`() = runTest {
        val mix = mixEntity(id = 1L, genres = "Rock")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1", "r2")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"), track("r2"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(1, repository.generateAll(today, manual = false))
        coVerify(exactly = 0) { trackDao.getMixTrackIdsByYearRange(any(), any()) }
    }

    @Test
    fun `generateAll skips a mix whose intersection is empty`() = runTest {
        val mix = mixEntity(id = 1L, kind = DailyMixRepository.KIND_MIXED, genres = "Rock", decades = "90s")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getMixTrackIdsByYearRange(1990, 1999) } returns listOf("d1")

        assertEquals(0, repository.generateAll(today, manual = false))
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
    }

    @Test
    fun `generateAll includes dynamic favorite artists`() = runTest {
        val mix = mixEntity(
            id = 1L,
            kind = DailyMixRepository.KIND_FAVORITE_ARTISTS,
            genres = "",
            includeFavorites = true,
        )
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { metadataDao.getAllStarredArtists() } returns listOf(ArtistEntity(id = "ar9", name = "Liked"))
        coEvery { trackDao.getMixTrackIdsByArtistIds(listOf("ar9")) } returns listOf("f1")
        coEvery { trackDao.getMixTrackIdsByArtistNames(listOf("Liked")) } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("f1"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(1, repository.generateAll(today, manual = false))
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
    }

    @Test
    fun `generateAll chunks oversized artist id lists`() = runTest {
        val artistIds = (1..1000).map { "ar$it" }
        val mix = mixEntity(
            id = 1L,
            kind = DailyMixRepository.KIND_FAVORITE_ARTISTS,
            genres = "",
            artists = DailyMixRepository.encodeNames(artistIds),
        )
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { trackDao.getMixTrackIdsByArtistIds(any()) } returns emptyList()
        coEvery { metadataDao.getArtistsByIds(any()) } returns emptyList()
        coEvery { trackDao.getMixTrackIdsByArtistNames(any()) } returns emptyList()

        repository.generateAll(today, manual = false)

        coVerify(exactly = 2) { trackDao.getMixTrackIdsByArtistIds(any()) }
        coVerify(exactly = 2) { metadataDao.getArtistsByIds(any()) }
    }

    @Test
    fun `generateAll persists non-empty mixes and skips empty pools`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock")
        val jazz = mixEntity(id = 2L, genres = "Jazz")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock, jazz)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1", "r2")
        coEvery { trackDao.getMixTrackIdsByGenre("Jazz") } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"), track("r2"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        val produced = repository.generateAll(today, manual = false)

        assertEquals(1, produced)
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(match { it.mixId == 2L }) }
        coVerify { mixCacheCoordinator.onSourceChanged(1L, any()) }
    }

    @Test
    fun `generateAll respects shouldRegenerate for a fresh mix`() = runTest {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.clear()
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { customMixDao.getById(1L) } returns rock
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        val active = DailyMixEntity(
            id = 3,
            date = today,
            mixId = 1L,
            createdAt = System.currentTimeMillis(),
            version = 1,
        )
        coEvery { genreMixDao.getDailyMixById(3) } returns active
        coEvery { genreMixDao.getActiveDailyMix(1L) } returns active
        coEvery { genreMixDao.getDailyMixTrackIds(3) } returns listOf("r1")
        coEvery { listenEventDao.countDistinctTracksForMix(3, any(), null, false) } returns 0

        val produced = repository.generateAll(today, manual = false)

        assertEquals(0, produced)
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
        val snap = com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.snapshot(
            io.mockk.mockk(relaxed = true),
            offline = false,
            reachable = true,
        )
        assertTrue(snap.contains("skip regen mixId=1"))
        coVerify(exactly = 0) { genreMixDao.deleteDailyMixesBefore(any(), any<Long>()) }
    }

    @Test
    fun `generateAllOutcome counts produced and empty-eligible mixes`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock")
        val jazz = mixEntity(id = 2L, genres = "Jazz")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock, jazz)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getMixTrackIdsByGenre("Jazz") } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        val result = repository.generateAllOutcome(today, manual = false)

        assertEquals(1, result.produced)
        assertEquals(0, result.skippedFresh)
        assertEquals(1, result.emptyEligible)
        assertEquals(2, result.attempted)
        assertFalse("one mix produced, so this is not an empty outcome", result.isEmptyOutcome)
    }

    @Test
    fun `generateAllOutcome reports an all-fresh run as not empty`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { customMixDao.getById(1L) } returns rock
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        val active = DailyMixEntity(
            id = 3,
            date = today,
            mixId = 1L,
            createdAt = System.currentTimeMillis(),
            version = 1,
        )
        coEvery { genreMixDao.getDailyMixById(3) } returns active
        coEvery { genreMixDao.getDailyMixTrackIds(3) } returns listOf("r1")
        coEvery { listenEventDao.countDistinctTracksForMix(3, any(), null, false) } returns 0

        val result = repository.generateAllOutcome(today, manual = false)

        assertEquals(0, result.produced)
        assertEquals(1, result.skippedFresh)
        assertEquals(0, result.emptyEligible)
        assertEquals(0, result.attempted)
        assertFalse("a fresh skip must not suppress same-day retries", result.isEmptyOutcome)
    }

    @Test
    fun `generateAllOutcome reports an all-empty run as empty`() = runTest {
        val mine = mixEntity(id = 1L, genres = "Rock")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mine)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns emptyList()

        val result = repository.generateAllOutcome(today, manual = false)

        assertEquals(0, result.produced)
        assertEquals(0, result.skippedFresh)
        assertEquals(1, result.emptyEligible)
        assertEquals(1, result.attempted)
        assertTrue(result.isEmptyOutcome)
    }

    @Test
    fun `successful regeneration prunes superseded history`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        repository.generateAll(today, manual = false)

        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
        // DM-16: GC keeps active (+ prior active) and drops older superseded.
        coVerify { genreMixDao.deleteSupersededExcept(1L, any()) }
    }

    @Test
    fun `generateAll manual forces regeneration`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        coEvery { genreMixDao.getDailyMix(today, 1L) } returns
            DailyMixEntity(id = 3, date = today, mixId = 1L, createdAt = System.currentTimeMillis())
        coEvery { genreMixDao.getDailyMixTrackIds(3) } returns listOf("r1")

        val produced = repository.generateAll(today, manual = true)

        assertEquals(1, produced)
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
    }

    @Test
    fun `generateAll reports progress through the callback`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null
        val progress = mutableListOf<Pair<Int, Int>>()

        repository.generateAll(today, manual = false) { done, total -> progress.add(done to total) }

        assertEquals(listOf(1 to 1), progress)
    }

    @Test
    fun `generateOne returns empty when the mix no longer exists`() = runTest {
        coEvery { customMixDao.getById(99L) } returns null

        assertEquals(emptyList<String>(), repository.generateOne(99L, manual = true))
    }

    @Test
    fun `explicit-artist-only mixes keep favorites off and use kind artists`() = runTest {
        val inserted = slot<CustomMixEntity>()
        coEvery { customMixDao.insertIfUnderCap(capture(inserted), any()) } returns 1L

        repository.addMix("Solo", MixFilters(artistIds = listOf("ar1")), false)

        assertEquals(DailyMixRepository.KIND_ARTISTS, inserted.captured.sourceKind)
        assertTrue(!inserted.captured.includeFavoriteArtists)
        assertEquals(listOf("ar1"), DailyMixRepository.decodeNames(inserted.captured.artistsJson))
    }

    @Test
    fun `getAll keeps explicit-artist-only mixes favorites-free`() = runTest {
        coEvery { customMixDao.getAll() } returns listOf(
            mixEntity(id = 1L, kind = DailyMixRepository.KIND_ARTISTS, genres = "", artists = "ar1"),
        )

        val mix = repository.getAll().single()

        assertTrue(!mix.filters.includeFavoriteArtists)
        assertEquals(listOf("ar1"), mix.filters.artistIds)
    }

    @Test
    fun `getAll still maps legacy favoriteArtists rows to dynamic favorites`() = runTest {
        coEvery { customMixDao.getAll() } returns listOf(
            mixEntity(id = 1L, kind = DailyMixRepository.KIND_FAVORITE_ARTISTS, genres = "", artists = ""),
        )

        assertTrue(repository.getAll().single().filters.includeFavoriteArtists)
    }

    @Test
    fun `generateAll does not consult favorites for explicit-artist-only mixes`() = runTest {
        val mix = mixEntity(id = 1L, kind = DailyMixRepository.KIND_ARTISTS, genres = "", artists = "ar1")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { metadataDao.getArtistsByIds(listOf("ar1")) } returns
            listOf(CachedArtistEntity(id = "ar1", name = "Explicit"))
        coEvery { trackDao.getMixTrackIdsByArtistIds(listOf("ar1")) } returns listOf("x1")
        coEvery { trackDao.getMixTrackIdsByArtistNames(listOf("Explicit")) } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("x1"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(1, repository.generateAll(today, manual = false))
        coVerify(exactly = 0) { metadataDao.getAllStarredArtists() }
    }

    @Test
    fun `empty pool deletes unpublished builds only`() = runTest {
        val mix = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 9)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { customMixDao.getById(1L) } returns mix
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns emptyList()

        assertEquals(0, repository.generateAll(today, manual = false))
        // DM-16 / R9: never delete the active row; only unpublished builds.
        coVerify { genreMixDao.deleteUnpublishedBuilds(1L) }
        coVerify(exactly = 0) { genreMixDao.deleteDailyMix(any(), any<Long>()) }
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
    }

    @Test
    fun `decode and encode round trip`() {
        assertEquals(listOf("a", "b"), DailyMixRepository.decodeNames(DailyMixRepository.encodeNames(listOf("a", "b"))))
        assertEquals(emptyList<String>(), DailyMixRepository.decodeNames("  \n  "))
    }

    @Test
    fun `addMix rejects filters whose only values are invalid`() = runTest {
        assertNull(repository.addMix("X", MixFilters(decades = listOf("bogus")), false))
        coVerify(exactly = 0) { customMixDao.insertIfUnderCap(any(), any()) }
    }

    @Test
    fun `addMix derives decade-only and favorite-only kinds`() = runTest {
        val inserted = slot<CustomMixEntity>()
        coEvery { customMixDao.insertIfUnderCap(capture(inserted), any()) } returns 1L

        repository.addMix("Decades", MixFilters(decades = listOf("80s")), false)
        assertEquals(DailyMixRepository.KIND_DECADES, inserted.captured.sourceKind)

        repository.addMix("Favs", MixFilters(includeFavoriteArtists = true), false)
        assertEquals(DailyMixRepository.KIND_FAVORITE_ARTISTS, inserted.captured.sourceKind)
    }

    @Test
    fun `updateMix ignores a blank name`() = runTest {
        coEvery { customMixDao.getById(2L) } returns mixEntity(id = 2L)

        repository.updateMix(2L, "   ", MixFilters(genres = listOf("Rock")), false)

        coVerify(exactly = 0) { customMixDao.update(any()) }
    }

    @Test
    fun `generateAll treats an unknown stored decade as an empty dimension`() = runTest {
        val mix = mixEntity(id = 1L, genres = "Rock", decades = "bogus")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")

        assertEquals(0, repository.generateAll(today, manual = false))
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
    }

    @Test
    fun `generateForMix prefers excluding prior superseded tracklists`() = runTest {
        val mix = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 9)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { customMixDao.getById(1L) } returns mix
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1", "r2", "r3")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"), track("r2"), track("r3"))
        val active = DailyMixEntity(
            id = 9,
            date = today,
            mixId = 1L,
            createdAt = System.currentTimeMillis() - 50L * 60L * 60L * 1000L,
            version = 2,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        val superseded = DailyMixEntity(
            id = 8,
            date = yesterday,
            mixId = 1L,
            version = 1,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.SUPERSEDED,
        )
        coEvery { genreMixDao.getDailyMixById(9) } returns active
        coEvery { genreMixDao.getDailyMixTrackIds(9) } returns listOf("r1")
        coEvery { genreMixDao.getSupersededDailyMixes(1L, any()) } returns listOf(superseded)
        coEvery { genreMixDao.getDailyMixTrackIds(8) } returns listOf("r2")
        coEvery { listenEventDao.countDistinctTracksForMix(9, any(), null, false) } returns 1

        val excludeSlot = slot<Set<String>>()
        mockkObject(com.lucasdss.ftpmusic.app.playback.DailyMixGenerator)
        try {
            every {
                com.lucasdss.ftpmusic.app.playback.DailyMixGenerator.shouldRegenerate(
                    any(), any(), any(), any(), any(),
                )
            } returns true
            every {
                com.lucasdss.ftpmusic.app.playback.DailyMixGenerator.generate(
                    any(), any(), any(), any(), capture(excludeSlot), any(),
                )
            } returns listOf(songInfo("r3"))

            assertEquals(1, repository.generateAll(today, manual = true))
            assertTrue(excludeSlot.captured.containsAll(setOf("r1", "r2")))
        } finally {
            unmockkObject(com.lucasdss.ftpmusic.app.playback.DailyMixGenerator)
        }
    }

    @Test
    fun `generateAll regenerates a 25h-old mix with post-creation listens`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { customMixDao.getById(1L) } returns rock
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        val createdAt = System.currentTimeMillis() - 25L * 60 * 60 * 1000
        val active = DailyMixEntity(id = 3, date = today, mixId = 1L, createdAt = createdAt, version = 1)
        coEvery { genreMixDao.getDailyMixById(3) } returns active
        coEvery { genreMixDao.getDailyMixTrackIds(3) } returns listOf("r1")
        coEvery {
            listenEventDao.countDistinctTracksForMix(3, createdAt, null, false)
        } returns 1

        val produced = repository.generateAll(today, manual = false)

        assertEquals(1, produced)
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
    }

    @Test
    fun `generateAll ignores lifetime play counts for a fresh mix (DM-5)`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { customMixDao.getById(1L) } returns rock
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"))
        val active = DailyMixEntity(
            id = 3,
            date = today,
            mixId = 1L,
            createdAt = System.currentTimeMillis(),
            version = 1,
        )
        coEvery { genreMixDao.getDailyMixById(3) } returns active
        coEvery { genreMixDao.getDailyMixTrackIds(3) } returns listOf("r1")
        // Lifetime plays are huge, but no honest listen happened since creation.
        coEvery { trackDao.getTrackPlayCounts(any()) } returns
            listOf(com.lucasdss.ftpmusic.app.data.db.PlayCountInfo(id = "r1", playCount = 50))
        coEvery { listenEventDao.countDistinctTracksForMix(3, any(), null, false) } returns 0

        val produced = repository.generateAll(today, manual = false)

        assertEquals(0, produced)
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
    }

    @Test
    fun `generateAll evaluates the active row even when it is older than yesterday (DM-13)`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 11)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { customMixDao.getById(1L) } returns rock
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1", "r2")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"), track("r2"))
        val threeDaysAgo = java.time.LocalDate.now().minusDays(3).toString()
        val oldRow = DailyMixEntity(
            id = 11,
            date = threeDaysAgo,
            mixId = 1L,
            createdAt = System.currentTimeMillis() - 72L * 60 * 60 * 1000,
            version = 1,
        )
        coEvery { genreMixDao.getDailyMixById(11) } returns oldRow
        coEvery { genreMixDao.getDailyMixTrackIds(11) } returns listOf("r1")
        coEvery { listenEventDao.countDistinctTracksForMix(11, any(), null, false) } returns 0

        val penaltySlot = slot<Set<String>>()
        val listenedSlot = slot<Set<String>>()
        mockkObject(com.lucasdss.ftpmusic.app.playback.DailyMixGenerator)
        try {
            every {
                com.lucasdss.ftpmusic.app.playback.DailyMixGenerator.generate(
                    any(),
                    any(),
                    any(),
                    capture(penaltySlot),
                    capture(listenedSlot),
                    any(),
                )
            } returns listOf(songInfo("r2"))

            val produced = repository.generateAll(today, manual = false)

            assertEquals(1, produced)
            // Sticky anti-repeat: full active tracklist (not listen-only / calendar).
            assertEquals(setOf("r1"), listenedSlot.captured)
            assertEquals(setOf("r1"), penaltySlot.captured)
        } finally {
            unmockkObject(com.lucasdss.ftpmusic.app.playback.DailyMixGenerator)
        }
        coVerify { genreMixDao.getDailyMixTrackIds(11) }
        coVerify { genreMixDao.getSupersededDailyMixes(1L, any()) }
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
    }

    @Test
    fun `generateAll unions recent global listens into exclude set`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 11)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { customMixDao.getById(1L) } returns rock
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("r1", "r2", "r3")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("r1"), track("r2"), track("r3"))
        val active = DailyMixEntity(
            id = 11,
            date = today,
            mixId = 1L,
            createdAt = System.currentTimeMillis() - 50L * 60L * 60L * 1000L,
            version = 1,
        )
        coEvery { genreMixDao.getDailyMixById(11) } returns active
        coEvery { genreMixDao.getDailyMixTrackIds(11) } returns listOf("r1")
        coEvery { listenEventDao.countDistinctTracksForMix(11, any(), null, false) } returns 1
        coEvery { listenEventDao.getDistinctTrackIdsSince(any()) } returns listOf("r3")

        val excludeSlot = slot<Set<String>>()
        mockkObject(com.lucasdss.ftpmusic.app.playback.DailyMixGenerator)
        try {
            every {
                com.lucasdss.ftpmusic.app.playback.DailyMixGenerator.shouldRegenerate(
                    any(), any(), any(), any(), any(),
                )
            } returns true
            every {
                com.lucasdss.ftpmusic.app.playback.DailyMixGenerator.generate(
                    any(), any(), any(), any(), capture(excludeSlot), any(),
                )
            } returns listOf(songInfo("r2"))

            assertEquals(1, repository.generateAll(today, manual = true))
            assertTrue(excludeSlot.captured.containsAll(setOf("r1", "r3")))
        } finally {
            unmockkObject(com.lucasdss.ftpmusic.app.playback.DailyMixGenerator)
        }
    }

    @Test
    fun `anyMixNeedsRegeneration is false for a fresh row`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { genreMixDao.getActiveDailyMix(1L) } returns
            DailyMixEntity(id = 3, date = today, mixId = 1L, createdAt = System.currentTimeMillis())
        coEvery { genreMixDao.getDailyMixTrackCount(3) } returns 10
        coEvery { listenEventDao.countDistinctTracksForMix(3, any(), null, false) } returns 0

        assertTrue(!repository.anyMixNeedsRegeneration())
    }

    @Test
    fun `anyMixNeedsRegeneration is true for a missing recipe`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock")
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { genreMixDao.getActiveDailyMix(1L) } returns null

        assertTrue(repository.anyMixNeedsRegeneration())
    }

    @Test
    fun `anyMixNeedsRegeneration is true for a 48h-old row`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        coEvery { customMixDao.getAll() } returns listOf(rock)
        coEvery { genreMixDao.getActiveDailyMix(1L) } returns DailyMixEntity(
            id = 3,
            date = yesterday,
            mixId = 1L,
            createdAt = System.currentTimeMillis() - 49L * 60 * 60 * 1000,
        )
        coEvery { genreMixDao.getDailyMixTrackCount(3) } returns 30
        coEvery { listenEventDao.countDistinctTracksForMix(3, any(), null, false) } returns 0

        assertTrue(repository.anyMixNeedsRegeneration())
    }

    @Test
    fun `anyMixNeedsRegeneration ignores lifetime plays and requires post-creation listens`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        coEvery { customMixDao.getAll() } returns listOf(rock)
        val createdAt = System.currentTimeMillis() - 25L * 60 * 60 * 1000
        coEvery { genreMixDao.getActiveDailyMix(1L) } returns
            DailyMixEntity(id = 3, date = yesterday, mixId = 1L, createdAt = createdAt)
        coEvery { genreMixDao.getDailyMixTrackCount(3) } returns 30
        coEvery { listenEventDao.countDistinctTracksForMix(3, createdAt, null, false) } returns 0

        assertTrue(!repository.anyMixNeedsRegeneration())
    }

    @Test
    fun `anyMixNeedsRegeneration is true at 24h with enough post-creation listens`() = runTest {
        val rock = mixEntity(id = 1L, genres = "Rock", activeDailyMixId = 3)
        coEvery { customMixDao.getAll() } returns listOf(rock)
        val createdAt = System.currentTimeMillis() - 25L * 60 * 60 * 1000
        coEvery { genreMixDao.getActiveDailyMix(1L) } returns
            DailyMixEntity(id = 3, date = yesterday, mixId = 1L, createdAt = createdAt)
        coEvery { genreMixDao.getDailyMixTrackCount(3) } returns 30
        coEvery { listenEventDao.countDistinctTracksForMix(3, createdAt, null, false) } returns 3

        assertTrue(repository.anyMixNeedsRegeneration())
    }

    @Test
    fun `generateAll unions explicit artists with dynamic favorites`() = runTest {
        val mix = mixEntity(
            id = 1L,
            kind = DailyMixRepository.KIND_MIXED,
            genres = "",
            artists = "ar1",
            includeFavorites = true,
        )
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { metadataDao.getAllStarredArtists() } returns listOf(ArtistEntity(id = "ar9", name = "Liked"))
        coEvery { metadataDao.getArtistsByIds(listOf("ar1")) } returns
            listOf(CachedArtistEntity(id = "ar1", name = "Explicit"))
        coEvery { trackDao.getMixTrackIdsByArtistIds(listOf("ar1", "ar9")) } returns listOf("x1")
        coEvery { trackDao.getMixTrackIdsByArtistNames(listOf("Explicit", "Liked")) } returns emptyList()
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("x1"))
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(1, repository.generateAll(today, manual = false))
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 1L }) }
    }

    @Test
    fun `generateAll drops tracks on disliked albums and artists`() = runTest {
        val mix = mixEntity(id = 1L, genres = "Rock")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("keep", "alb", "art")
        coEvery { trackDao.filterMixPlayableIds(any()) } returns listOf("keep")
        coEvery { trackDao.getTracksByIds(listOf("keep")) } returns listOf(
            track("keep", albumId = "ok-al", artistId = "ok-ar"),
        )
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(1, repository.generateAll(today, manual = false))
        coVerify {
            genreMixDao.insertDailyMixTracks(
                match { rows -> rows.map { it.trackId } == listOf("keep") },
            )
        }
    }

    @Test
    fun `generateAll drops name-only tracks of disliked artists`() = runTest {
        val mix = mixEntity(id = 1L, genres = "Rock")
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mix)
        coEvery { metadataDao.getDislikedArtistNames() } returns listOf("Bad Name")
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("ok", "named")
        coEvery { trackDao.filterMixPlayableIds(any()) } returns listOf("ok", "named")
        coEvery { trackDao.getTracksByIds(listOf("ok", "named")) } returns listOf(
            track("ok", albumId = "a1", artistId = "ar1").copy(artist = "Good"),
            TrackEntity(id = "named", title = "N", artist = "Bad Name", albumId = "a2", artistId = null),
        )
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(1, repository.generateAll(today, manual = false))
        coVerify {
            genreMixDao.insertDailyMixTracks(
                match { rows -> rows.map { it.trackId } == listOf("ok") },
            )
        }
    }

    @Test
    fun `filterPlayableMixTrackIds preserves order and drops blocked ids`() = runTest {
        coEvery { metadataDao.getDislikedArtistNames() } returns emptyList()
        coEvery { trackDao.filterMixPlayableIds(listOf("a", "b", "c")) } returns listOf("c", "a")

        val result = repository.filterPlayableMixTrackIds(listOf("a", "b", "c"))

        assertEquals(listOf("a", "c"), result)
    }

    @Test
    fun `filterPlayableMixTrackIds drops name-only disliked artists`() = runTest {
        coEvery { metadataDao.getDislikedArtistNames() } returns listOf("Bad Name")
        coEvery { trackDao.filterMixPlayableIds(any()) } returns listOf("ok", "named")
        coEvery { trackDao.getTracksByIds(listOf("ok", "named")) } returns listOf(
            track("ok", artistId = "ar1").copy(artist = "Good"),
            TrackEntity(id = "named", title = "N", artist = "Bad Name", artistId = null),
        )

        assertEquals(listOf("ok"), repository.filterPlayableMixTrackIds(listOf("ok", "named")))
    }

    @Test
    fun `generateAll default shrink omits other-mix tracks from supplemental`() = runTest {
        val mpb = mixEntity(id = 1L, genres = "MPB", allowCrossMixFill = false)
        val rock = mixEntity(id = 2L, genres = "Rock", allowCrossMixFill = false)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mpb, rock)
        coEvery { trackDao.getMixTrackIdsByGenre("MPB") } returns listOf("b1", "b2")
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns (1..40).map { "r$it" }
        coEvery { trackDao.getTracksByIds(any()) } coAnswers {
            (invocation.args[0] as List<String>).map { id ->
                track(id).copy(artist = if (id.startsWith("r")) "Rock-$id" else "Brazil")
            }
        }
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(2, repository.generateAll(today, manual = false))
        coVerify {
            genreMixDao.insertDailyMixTracks(
                match { rows ->
                    rows.first().mixId == 101L &&
                        rows.map { it.trackId }.all { it.startsWith("b") }
                },
            )
        }
    }

    @Test
    fun `generateAll with allowCrossMixFill can pull other-mix tracks`() = runTest {
        val mpb = mixEntity(id = 1L, genres = "MPB", allowCrossMixFill = true)
        val rock = mixEntity(id = 2L, genres = "Rock", allowCrossMixFill = false)
        seeded()
        coEvery { customMixDao.getAll() } returns listOf(mpb, rock)
        coEvery { trackDao.getMixTrackIdsByGenre("MPB") } returns listOf("b1", "b2")
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns (1..40).map { "r$it" }
        coEvery { trackDao.getTracksByIds(any()) } coAnswers {
            (invocation.args[0] as List<String>).map { id ->
                track(id).copy(artist = if (id.startsWith("r")) "Rock-$id" else "Brazil")
            }
        }
        coEvery { genreMixDao.getDailyMix(any(), any<Long>()) } returns null

        assertEquals(2, repository.generateAll(today, manual = false))
        coVerify {
            genreMixDao.insertDailyMixTracks(
                match { rows ->
                    rows.first().mixId == 101L &&
                        rows.any { it.trackId.startsWith("r") }
                },
            )
        }
    }

    @Test
    fun `updateMix fill-flag change regenerates`() = runTest {
        val updated = mixEntity(id = 5L, genres = "Rock", allowCrossMixFill = true)
        seeded()
        coEvery { customMixDao.getById(5L) } returnsMany listOf(
            mixEntity(id = 5L, genres = "Rock", allowCrossMixFill = false),
            updated,
            updated,
        )
        coEvery { customMixDao.getAll() } returns listOf(updated)
        coEvery { trackDao.getMixTrackIdsByGenre("Rock") } returns listOf("t1")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("t1"))

        repository.updateMix(
            5L,
            "Rock Mix",
            MixFilters(genres = listOf("Rock")),
            autoCache = false,
            allowCrossMixFill = true,
        )

        coVerify { customMixDao.update(match { it.allowCrossMixFill }) }
        coVerify { genreMixDao.upsertDailyMix(match { it.mixId == 5L }) }
        coVerify { mixCacheCoordinator.onSourceChanged(5L, any()) }
    }

    @Test
    fun `setFixedCover persists navidrome id`() = runTest {
        val old = mixEntity(id = 3L)
        coEvery { customMixDao.getById(3L) } returns old
        repository.setFixedCover(3L, CollectionCoverKind.NAVIDROME, "al-9")
        coVerify {
            customMixDao.update(
                match {
                    it.fixedCoverKind == CollectionCoverKind.NAVIDROME && it.fixedCoverValue == "al-9"
                },
            )
        }
    }

    @Test
    fun `observeAll maps recipe cover fields`() = runTest {
        val row = mixEntity(id = 3L).copy(
            fixedCoverKind = CollectionCoverKind.NAVIDROME,
            fixedCoverValue = "al-9",
        )
        every { customMixDao.getAllFlow() } returns flowOf(listOf(row))
        val mixes = repository.observeAll().first()
        assertEquals(1, mixes.size)
        assertEquals(CollectionCoverKind.NAVIDROME, mixes[0].fixedCoverKind)
        assertEquals("al-9", mixes[0].fixedCoverValue)
    }

    @Test
    fun `observeAll maps later recipe cover writes`() = runTest {
        val pinned = mixEntity(id = 3L).copy(
            fixedCoverKind = CollectionCoverKind.NAVIDROME,
            fixedCoverValue = "al-9",
        )
        val rows = MutableStateFlow(listOf(pinned))
        every { customMixDao.getAllFlow() } returns rows
        val emissions = async(start = CoroutineStart.UNDISPATCHED) {
            repository.observeAll().map { it.single().fixedCoverValue }.take(2).toList()
        }
        rows.value = listOf(pinned.copy(fixedCoverKind = null, fixedCoverValue = null))
        assertEquals(listOf("al-9", null), emissions.await())
    }

    @Test
    fun `clearFixedCover wipes columns but keeps library file`() = runTest {
        val old = mixEntity(id = 3L).copy(
            fixedCoverKind = CollectionCoverKind.LOCAL,
            fixedCoverValue = "library/abc.jpg",
        )
        coEvery { customMixDao.getById(3L) } returns old
        repository.clearFixedCover(3L)
        coVerify(exactly = 0) { coverStore.deleteRelative(any()) }
        coVerify {
            customMixDao.update(match { it.fixedCoverKind == null && it.fixedCoverValue == null })
        }
    }

    @Test
    fun `activateDailyMix supersedes previous and clears pending`() = runTest {
        seeded()
        val recipe = mixEntity(id = 5L, activeDailyMixId = 10, pendingDailyMixId = 20)
        coEvery { customMixDao.getById(5L) } returns recipe
        coEvery { genreMixDao.getDailyMixById(20) } returns DailyMixEntity(
            id = 20,
            date = today,
            mixId = 5L,
            version = 2,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        coEvery { genreMixDao.getDailyMixTrackIds(20) } returns listOf("t1", "t2")

        assertTrue(repository.activateDailyMix(5L, 20))
        coVerify { genreMixDao.updateDailyMixStatus(10, com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.SUPERSEDED) }
        coVerify { customMixDao.updateActivationPointers(5L, 20, null) }
        // Pending cleared → drop orphan ready/building so reconcile cannot
        // resurrect a stale "New mix ready" banner (post-2.1.8 D1).
        coVerify { genreMixDao.deleteUnpublishedBuilds(5L) }
        coVerify { genreMixDao.deleteSupersededExcept(5L, listOf(20, 10)) }
        coVerify { mixCacheCoordinator.onSourceChanged(5L, listOf("t1", "t2")) }
        coVerify(exactly = 0) { mixCacheCoordinator.onGenerated(any(), any()) }
    }

    @Test
    fun `activateDailyMix rejects building rows`() = runTest {
        seeded()
        coEvery { customMixDao.getById(5L) } returns mixEntity(id = 5L, activeDailyMixId = 10)
        coEvery { genreMixDao.getDailyMixById(99) } returns DailyMixEntity(
            id = 99,
            date = today,
            mixId = 5L,
            version = 3,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.BUILDING,
        )
        assertFalse(repository.activateDailyMix(5L, 99))
        coVerify(exactly = 0) { customMixDao.updateActivationPointers(any(), any(), any()) }
    }

    @Test
    fun `activatePending promotes pending pointer`() = runTest {
        seeded()
        coEvery { customMixDao.getById(5L) } returns mixEntity(
            id = 5L,
            activeDailyMixId = 10,
            pendingDailyMixId = 20,
        )
        coEvery { genreMixDao.getDailyMixById(20) } returns DailyMixEntity(
            id = 20,
            date = today,
            mixId = 5L,
            version = 2,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        coEvery { genreMixDao.getDailyMixTrackIds(20) } returns listOf("t9")
        assertTrue(repository.activatePending(5L))
        coVerify { customMixDao.updateActivationPointers(5L, 20, null) }
    }

    @Test
    fun `activatePendingDetached still activates after caller returns`() = runTest(testDispatcher) {
        seeded()
        coEvery { customMixDao.getById(5L) } returns mixEntity(
            id = 5L,
            activeDailyMixId = 10,
            pendingDailyMixId = 20,
        )
        coEvery { genreMixDao.getDailyMixById(20) } returns DailyMixEntity(
            id = 20,
            date = today,
            mixId = 5L,
            version = 2,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        coEvery { genreMixDao.getDailyMixTrackIds(20) } returns listOf("t9")
        repository.activatePendingDetached(5L)
        advanceUntilIdle()
        coVerify { customMixDao.updateActivationPointers(5L, 20, null) }
    }

    @Test
    fun `activateDailyMix rolls back when transaction block throws`() = runTest {
        seeded()
        val recipe = mixEntity(id = 5L, activeDailyMixId = 10, pendingDailyMixId = 20)
        coEvery { customMixDao.getById(5L) } returns recipe
        coEvery { genreMixDao.getDailyMixById(20) } returns DailyMixEntity(
            id = 20,
            date = today,
            mixId = 5L,
            version = 2,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        val failing = DailyMixRepository(
            customMixDao,
            genreMixDao,
            trackDao,
            metadataDao,
            listenEventDao,
            mixCacheCoordinator,
            coverStore,
            userCoverLibrary,
            UnconfinedTestDispatcher(),
            object : DbTransactionRunner {
                override suspend fun <T> run(block: suspend () -> T): T = error("boom")
            },
        )
        try {
            failing.activateDailyMix(5L, 20)
            org.junit.Assert.fail("expected throw")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
        coVerify(exactly = 0) { mixCacheCoordinator.onSourceChanged(any(), any()) }
    }

    @Test
    fun `non-manual generate skips when pending already set`() = runTest {
        seeded()
        val recipe = mixEntity(id = 5L, activeDailyMixId = 10, pendingDailyMixId = 20)
        coEvery { customMixDao.getAll() } returns listOf(recipe)
        coEvery { customMixDao.getById(5L) } returns recipe
        val staleActive = DailyMixEntity(
            id = 10,
            date = yesterday,
            mixId = 5L,
            createdAt = System.currentTimeMillis() - 50L * 60L * 60L * 1000L,
            version = 1,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        coEvery { genreMixDao.getDailyMixById(10) } returns staleActive
        coEvery { genreMixDao.getActiveDailyMix(5L) } returns staleActive
        coEvery { genreMixDao.getDailyMixTrackIds(10) } returns listOf("t1", "t2")
        coEvery { trackDao.getTracksByIds(any()) } returns listOf(track("t1"), track("t2"))
        coEvery { trackDao.getMixTrackIdsByGenre(any()) } returns listOf("t1", "t2")
        coEvery { listenEventDao.countDistinctTracksForMix(any(), any(), any()) } returns 0

        val result = repository.generateAllOutcome(today, manual = false, activate = false)
        assertEquals(0, result.produced)
        assertEquals(1, result.skippedFresh)
        coVerify(exactly = 0) { genreMixDao.upsertDailyMix(any()) }
    }

    @Test
    fun `reconcileOrphans does not rescue ready older than active`() = runTest {
        seeded()
        val recipe = mixEntity(id = 5L, activeDailyMixId = 30, pendingDailyMixId = null)
        coEvery { customMixDao.getById(5L) } returns recipe
        coEvery { customMixDao.getAll() } returns listOf(recipe)
        val staleReady = DailyMixEntity(
            id = 20,
            date = today,
            mixId = 5L,
            version = 2,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        val active = DailyMixEntity(
            id = 30,
            date = today,
            mixId = 5L,
            version = 3,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        coEvery { genreMixDao.getAllReadyDailyMixes() } returns listOf(staleReady, active)
        coEvery { genreMixDao.getDailyMixById(30) } returns active
        coEvery { genreMixDao.getDailyMixById(20) } returns staleReady

        repository.reconcileOrphans()

        coVerify(exactly = 0) { customMixDao.updatePendingPointer(5L, 20) }
    }

    @Test
    fun `reconcileOrphans rescues ready newer than active`() = runTest {
        seeded()
        val recipe = mixEntity(id = 5L, activeDailyMixId = 10, pendingDailyMixId = null)
        coEvery { customMixDao.getById(5L) } returns recipe
        coEvery { customMixDao.getAll() } returns listOf(recipe)
        val active = DailyMixEntity(
            id = 10,
            date = today,
            mixId = 5L,
            version = 1,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        val newerReady = DailyMixEntity(
            id = 40,
            date = today,
            mixId = 5L,
            version = 2,
            status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
        )
        coEvery { genreMixDao.getAllReadyDailyMixes() } returns listOf(newerReady, active)
        coEvery { genreMixDao.getDailyMixById(10) } returns active
        coEvery { genreMixDao.getDailyMixById(40) } returns newerReady

        repository.reconcileOrphans()

        coVerify { customMixDao.updatePendingPointer(5L, 40) }
    }
}
