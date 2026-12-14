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
        val started = startResult ?: error("no start result")
        // Mirror server: Start replaces unused pending so refresh keeps the code.
        sessions = sessions.filterNot { it.status == "pending" } +
            LibraryPairSession(started.id, "pending", label, "t", false)
        return started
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
    private var uploadAvailable = true

    private fun vm(label: String = "Pixel") = LibraryUploadViewModel(
        api = api,
        io = testDispatcher,
        probeUploadAvailable = { uploadAvailable },
        deviceLabel = { label },
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        uploadAvailable = true
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun notSignedInSkipsNetwork() = runTest(testDispatcher) {
        api.signedIn = false
        val model = vm()
        advanceUntilIdle()
        assertFalse(model.state.value.signedIn)
        assertEquals(0, api.startCalls)
    }

    @Test
    fun refreshLoadsSessions() = runTest(testDispatcher) {
        api.sessions = listOf(LibraryPairSession("1", "active", "Chrome", "t", false))
        val model = vm()
        advanceUntilIdle()
        assertEquals(1, model.state.value.sessions.size)
        assertEquals("Chrome", model.state.value.sessions[0].label)
        assertTrue(model.state.value.uploadAvailable)
    }

    @Test
    fun startStoresGroupedCodeAndPageUrl() = runTest(testDispatcher) {
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://host/library")
        val model = vm("Pixel 8 Pro")
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        assertEquals("AB7K-2P9Q", model.state.value.pendingCode)
        assertEquals("https://host/library", model.state.value.pageUrl)
        assertTrue(model.state.value.pendingExpiresAtMillis > System.currentTimeMillis())
        assertEquals(1, api.startCalls)
    }

    @Test
    fun listSuccessKeepsStartLimitError() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(409, "sessionLimit")
        val model = vm()
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_limit, model.state.value.errorRes)
        model.refresh()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_limit, model.state.value.errorRes)
    }

    @Test
    fun start409MapsLimit() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(409, "sessionLimit")
        val model = vm()
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_limit, model.state.value.errorRes)
        assertNull(model.state.value.pendingCode)
    }

    @Test
    fun start501MapsDisabled() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(501, "uploadDisabled")
        val model = vm()
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_disabled, model.state.value.errorRes)
    }

    @Test
    fun start401MapsOffline() = runTest(testDispatcher) {
        api.startError = LibrarySessionException(401, "unauthorized")
        val model = vm()
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        assertEquals(R.string.settings_library_upload_offline, model.state.value.errorRes)
    }

    @Test
    fun refreshClearsCodeWhenPendingRedeemed() = runTest(testDispatcher) {
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://host/library")
        val model = vm()
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        api.sessions = listOf(LibraryPairSession("sid", "active", "Chrome", "t", false))
        model.refresh()
        advanceUntilIdle()
        assertNull(model.state.value.pendingCode)
    }

    @Test
    fun refreshClearsCodeWhenPendingRevoked() = runTest(testDispatcher) {
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://host/library")
        val model = vm()
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        assertEquals("AB7K-2P9Q", model.state.value.pendingCode)
        model.revoke("sid")
        advanceUntilIdle()
        assertEquals(listOf("sid"), api.revoked)
        assertTrue(model.state.value.sessions.isEmpty())
        assertNull(model.state.value.pendingCode)
    }

    @Test
    fun revokeCallsClient() = runTest(testDispatcher) {
        api.sessions = listOf(LibraryPairSession("1", "active", "Chrome", "t", false))
        val model = vm()
        advanceUntilIdle()
        model.revoke("1")
        advanceUntilIdle()
        assertEquals(listOf("1"), api.revoked)
    }

    @Test
    fun stopAllClearsPending() = runTest(testDispatcher) {
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://h/library")
        val model = vm()
        advanceUntilIdle()
        model.start()
        advanceUntilIdle()
        model.stopAll()
        advanceUntilIdle()
        assertNull(model.state.value.pendingCode)
        assertTrue(model.state.value.sessions.isEmpty())
        assertEquals(1, api.stopped)
    }

    @Test
    fun missingUploadCapabilityBlocksStart() = runTest(testDispatcher) {
        uploadAvailable = false
        api.startResult = LibraryPairStart("sid", "AB7K-2P9Q", 180, "https://host/library")
        val model = vm()
        advanceUntilIdle()
        assertFalse(model.state.value.uploadAvailable)
        assertEquals(R.string.settings_library_upload_unavailable, model.state.value.errorRes)
        model.start()
        advanceUntilIdle()
        assertEquals(0, api.startCalls)
        assertEquals(R.string.settings_library_upload_unavailable, model.state.value.errorRes)
    }
}
