package com.lucasdss.ftpmusic.app.ui.settings

import com.lucasdss.ftpmusic.app.data.repository.ManagedShare
import com.lucasdss.ftpmusic.app.data.repository.ShareDeleteResult
import com.lucasdss.ftpmusic.app.data.repository.ShareListResult
import com.lucasdss.ftpmusic.app.data.repository.ShareRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharesViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var shareRepository: ShareRepository

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        shareRepository = mockk(relaxed = true)
        coEvery { shareRepository.listShares() } returns ShareListResult.Success(emptyList())
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    private fun sampleShare(id: String = "s1") = ManagedShare(
        id = id,
        url = "https://nd.example/share/$id",
        description = "Desc",
        title = "Desc",
        expiresAtMs = 1_800_000_000_000L,
        visitCount = 2,
        createdRaw = null,
    )

    @Test
    fun `init loads shares into Ready`() = runTest {
        coEvery { shareRepository.listShares() } returns ShareListResult.Success(
            listOf(sampleShare()),
        )
        val vm = SharesViewModel(shareRepository)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(SharesLoadStatus.Ready, vm.state.value.status)
        assertEquals(1, vm.state.value.shares.size)
        assertEquals("s1", vm.state.value.shares[0].id)
    }

    @Test
    fun `offline list sets Offline status`() = runTest {
        coEvery { shareRepository.listShares() } returns ShareListResult.Offline
        val vm = SharesViewModel(shareRepository)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(SharesLoadStatus.Offline, vm.state.value.status)
        assertTrue(vm.state.value.shares.isEmpty())
    }

    @Test
    fun `sharing disabled sets SharingDisabled status`() = runTest {
        coEvery { shareRepository.listShares() } returns ShareListResult.SharingDisabled
        val vm = SharesViewModel(shareRepository)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(SharesLoadStatus.SharingDisabled, vm.state.value.status)
    }

    @Test
    fun `delete success removes row`() = runTest {
        coEvery { shareRepository.listShares() } returnsMany listOf(
            ShareListResult.Success(listOf(sampleShare("s1"), sampleShare("s2"))),
            ShareListResult.Success(listOf(sampleShare("s2"))),
        )
        coEvery { shareRepository.deleteShare("s1") } returns ShareDeleteResult.Success
        val vm = SharesViewModel(shareRepository)
        dispatcher.scheduler.advanceUntilIdle()
        var done: ShareDeleteResult? = null
        vm.deleteShare("s1") { done = it }
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(ShareDeleteResult.Success, done)
        assertEquals(listOf("s2"), vm.state.value.shares.map { it.id })
        coVerify { shareRepository.deleteShare("s1") }
        coVerify(exactly = 2) { shareRepository.listShares() }
    }

    @Test
    fun `delete failure keeps rows`() = runTest {
        coEvery { shareRepository.listShares() } returns ShareListResult.Success(
            listOf(sampleShare("s1")),
        )
        coEvery { shareRepository.deleteShare("s1") } returns ShareDeleteResult.Failed("nope")
        val vm = SharesViewModel(shareRepository)
        dispatcher.scheduler.advanceUntilIdle()
        vm.deleteShare("s1") {}
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, vm.state.value.shares.size)
    }
}
