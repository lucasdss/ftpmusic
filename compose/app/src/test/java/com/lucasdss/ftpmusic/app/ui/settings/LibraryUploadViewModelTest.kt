package com.lucasdss.ftpmusic.app.ui.settings

import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.library.LibraryPairSession
import com.lucasdss.ftpmusic.app.data.library.LibraryPairStart
import com.lucasdss.ftpmusic.app.data.library.LibrarySessionApi
import com.lucasdss.ftpmusic.app.data.library.LibrarySessionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeLibrarySessions : LibrarySessionApi {
    var signedIn: Boolean = true
    var sessions: List<LibraryPairSession> = emptyList()
    var startResult: LibraryPairStart? = null
    var startError: LibrarySessionException? = null
    var startCalls = 0
    var revoked = mutableListOf<String>()
    var stopped = 0

    override fun signedIn(): Boolean = signedIn

    override fun start(label: String): LibraryPairStart {
        startCalls++
        startError?.let { throw it }
        return startResult ?: error("no start result")
    }

    override fun list(): List<LibraryPairSession> = sessions

    override fun revoke(id: String) {
        revoked += id
        sessions = sessions.filterNot { it.id == id }
    }

    override fun stopAll() {
        stopped++
        sessions = emptyList()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryUploadViewModelTest {
    private val api = FakeLibrarySessions()
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun notSignedInSkipsNetwork() = runTest(testDispatcher) {
        api.signedIn = false
        val vm = LibraryUploadViewModel(api, testDispatcher)
        advanceUntilIdle()
        assertFalse(vm.state.value.signedIn)
        assertEquals(0, api.startCalls)
    }

    @Test
    fun refreshLoadsSessions() = runTest(testDispatcher) {
        api.sessions = listOf(LibraryPairSession("1", "active", "Chrome", "t", false))
        val vm = LibraryUploadViewModel(api, testDispatcher)
        advanceUntilIdle()
        assertEquals(1, vm.state.value.sessions.size)
        assertEquals("Chrome", vm.state.value.sessions[0].label)
    }

    @Test
    fun startStoresGroupedCodeAndPageUrl() = runTest(testDispatcher) {
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://host/library")
        val vm = LibraryUploadViewModel(api, testDispatcher) { "Pixel 8 Pro" }
        advanceUntilIdle()
        vm.start()
        advanceUntilIdle()
        assertEquals("AB7K-2P9Q", vm.state.value.pendingCode)
        assertEquals("https://host/library", vm.state.value.pageUrl)
        assertTrue(vm.state.value.pendingExpiresAtMillis > System.currentTimeMillis())
        assertEquals(1, api.startCalls)
    }

    @Test
    fun listSuccessKeepsStartLimitError() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(409, "sessionLimit")
        val vm = LibraryUploadViewModel(api, testDispatcher) { "Pixel" }
        advanceUntilIdle()
        vm.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_limit, vm.state.value.errorRes)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_limit, vm.state.value.errorRes)
    }

    @Test
    fun start409MapsLimit() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(409, "sessionLimit")
        val vm = LibraryUploadViewModel(api, testDispatcher) { "Pixel" }
        advanceUntilIdle()
        vm.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_limit, vm.state.value.errorRes)
        assertNull(vm.state.value.pendingCode)
    }

    @Test
    fun start501MapsDisabled() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(501, "uploadDisabled")
        val vm = LibraryUploadViewModel(api, testDispatcher) { "Pixel" }
        advanceUntilIdle()
        vm.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_disabled, vm.state.value.errorRes)
    }

    @Test
    fun start401MapsOffline() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(401, "unauthorized")
        val vm = LibraryUploadViewModel(api, testDispatcher) { "Pixel" }
        advanceUntilIdle()
        vm.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_offline, vm.state.value.errorRes)
    }

    @Test
    fun refreshClearsCodeWhenPendingRedeemed() = runTest(testDispatcher) {
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://host/library")
        val vm = LibraryUploadViewModel(api, testDispatcher) { "Pixel" }
        advanceUntilIdle()
        vm.start()
        advanceUntilIdle()
        api.sessions = listOf(LibraryPairSession("sid", "active", "Chrome", "t", false))
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.state.value.pendingCode)
    }

    @Test
    fun revokeCallsClient() = runTest(testDispatcher) {
        api.sessions = listOf(LibraryPairSession("1", "active", "Chrome", "t", false))
        val vm = LibraryUploadViewModel(api, testDispatcher)
        advanceUntilIdle()
        vm.revoke("1")
        advanceUntilIdle()
        assertEquals(listOf("1"), api.revoked)
    }

    @Test
    fun stopAllClearsPending() = runTest(testDispatcher) {
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://h/library")
        val vm = LibraryUploadViewModel(api, testDispatcher) { "Pixel" }
        advanceUntilIdle()
        vm.start()
        advanceUntilIdle()
        vm.stopAll()
        advanceUntilIdle()
        assertNull(vm.state.value.pendingCode)
        assertTrue(vm.state.value.sessions.isEmpty())
        assertEquals(1, api.stopped)
    }
}
