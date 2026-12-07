package com.lucasdss.ftpmusic.app.playback

import com.lucasdss.ftpmusic.app.data.db.CachedArtistEntity
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.ui.artist.ArtistBioUi
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingArtistAboutTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `cached artist bio makes about available`() = runTest {
        val dao = mockk<CachedMetadataDao>()
        coEvery { dao.getArtistById("a1") } returns CachedArtistEntity(
            id = "a1",
            name = "Band",
            biography = "Formed in 1990.",
            publicRating = 4.2,
            publicRatingVotes = 10,
        )
        val (viewModel, provider) = viewModel(dao)
        provider.emit(PlaybackState(title = "Song", artistId = "a1"))
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(ArtistBioUi.shouldShowAbout(state.artistBiography, state.artistPublicRating))
    }

    @Test
    fun `missing artist cache hides about`() = runTest {
        val dao = mockk<CachedMetadataDao>()
        coEvery { dao.getArtistById("a1") } returns null
        val (viewModel, provider) = viewModel(dao)
        provider.emit(PlaybackState(title = "Song", artistId = "a1"))
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(ArtistBioUi.shouldShowAbout(state.artistBiography, state.artistPublicRating))
    }

    @Test
    fun `rating without a biography still shows about`() = runTest {
        val dao = mockk<CachedMetadataDao>()
        coEvery { dao.getArtistById("a1") } returns CachedArtistEntity(
            id = "a1",
            name = "Band",
            publicRating = 4.5,
            publicRatingVotes = 3,
        )
        val (viewModel, provider) = viewModel(dao)
        provider.emit(PlaybackState(title = "Song", artistId = "a1"))
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(ArtistBioUi.shouldShowAbout(state.artistBiography, state.artistPublicRating))
    }

    @Test
    fun `switching artist clears the previous biography`() = runTest {
        val dao = mockk<CachedMetadataDao>()
        coEvery { dao.getArtistById("a1") } returns CachedArtistEntity(
            id = "a1",
            name = "Band",
            biography = "Formed in 1990.",
        )
        coEvery { dao.getArtistById("a2") } returns null
        val (viewModel, provider) = viewModel(dao)
        provider.emit(PlaybackState(title = "Song", artistId = "a1"))
        advanceUntilIdle()
        assertTrue(
            ArtistBioUi.shouldShowAbout(
                viewModel.state.value.artistBiography,
                viewModel.state.value.artistPublicRating,
            ),
        )

        provider.emit(PlaybackState(title = "Other", artistId = "a2"))
        advanceUntilIdle()
        assertFalse(
            ArtistBioUi.shouldShowAbout(
                viewModel.state.value.artistBiography,
                viewModel.state.value.artistPublicRating,
            ),
        )
    }

    private fun viewModel(
        dao: CachedMetadataDao,
    ): Pair<PlaybackViewModel, FakePlaybackStateProvider> {
        val provider = FakePlaybackStateProvider()
        val viewModel = PlaybackViewModel(
            provider,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            ioDispatcher = testDispatcher,
            metadataDao = dao,
        )
        return viewModel to provider
    }
}
