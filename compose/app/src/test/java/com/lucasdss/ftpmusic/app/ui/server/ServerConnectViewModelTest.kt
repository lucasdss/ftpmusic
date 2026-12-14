package com.lucasdss.ftpmusic.app.ui.server

import com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor
import com.lucasdss.ftpmusic.app.data.network.ServerProbe
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.ServerConfig
import com.lucasdss.ftpmusic.app.di.ServerConfigStore
import com.lucasdss.ftpmusic.app.party.PartyHealth
import com.lucasdss.ftpmusic.app.party.PartyHealthProbe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ServerConnectViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val serverConfigStore: ServerConfigStore = mockk(relaxed = true)
    private val serverProbe: ServerProbe = mockk(relaxed = true)
    private val partyHealthProbe: PartyHealthProbe = mockk(relaxed = true)
    private val storage: SecureStorage = mockk(relaxed = true)

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        every { serverConfigStore.initialize(any()) } returns ServerConfig()
        every { storage.get(SecureStorage.KEY_CUSTOM_HEADERS) } returns null
        every { storage.put(any(), any()) } returns true
        CustomHeadersInterceptor.clearHeaders()
        coEvery { partyHealthProbe.probe() } returns
            PartyHealth(ok = true, ndReachable = true, protocolVersion = 2)
    }

    private fun vm() = ServerConnectViewModel(serverConfigStore, serverProbe, partyHealthProbe, storage)

    @After
    fun teardown() {
        Dispatchers.resetMain()
        CustomHeadersInterceptor.clearHeaders()
    }

    @Test
    fun `connect saves credentials and headers on success`() = runTest {
        coEvery { serverProbe.ping(any(), any(), any(), any()) } just runs

        val vm = vm()
        vm.onUrlChanged("http://192.168.1.20:4533/")
        vm.onUsernameChanged("user")
        vm.onPasswordChanged("pass")
        vm.onHeadersChanged(listOf("CF-Access-Client-Id" to "abc"))

        vm.connect()
        advanceUntilIdle()

        assertTrue(vm.state.value.connected)
        assertTrue(vm.state.value.partyAvailable)
        verify { serverConfigStore.set("http://192.168.1.20:4533", "user", "pass") }
        coVerify { serverProbe.ping("http://192.168.1.20:4533", "user", "pass", listOf("CF-Access-Client-Id" to "abc")) }
        coVerify { partyHealthProbe.probe() }
        verify { storage.put(SecureStorage.KEY_CUSTOM_HEADERS, any()) }
        assertEquals(listOf("CF-Access-Client-Id" to "abc"), CustomHeadersInterceptor.headers)
    }

    @Test
    fun `connect sets error on failure without persisting headers`() = runTest {
        CustomHeadersInterceptor.updateHeaders(listOf("Keep" to "me"))
        coEvery { serverProbe.ping(any(), any(), any(), any()) } throws RuntimeException("timeout")

        val vm = vm()
        vm.onUrlChanged("https://music.example.com")
        vm.onUsernameChanged("user")
        vm.onPasswordChanged("pass")
        vm.onHeadersChanged(listOf("X-New" to "draft"))

        vm.connect()
        advanceUntilIdle()

        assertEquals("Connection timed out. Try again or check the server.", vm.state.value.error)
        assertFalse(vm.state.value.connected)
        verify(exactly = 0) { serverConfigStore.set(any(), any(), any()) }
        assertEquals(listOf("Keep" to "me"), CustomHeadersInterceptor.headers)
    }

    @Test
    fun `connect rejects invalid URL`() = runTest {
        val vm = vm()
        vm.onUrlChanged("not-a-url")
        vm.onUsernameChanged("user")
        vm.onPasswordChanged("pass")

        vm.connect()
        advanceUntilIdle()

        assertFalse(vm.state.value.connected)
        assertTrue(vm.state.value.error != null)
        coVerify(exactly = 0) { serverProbe.ping(any(), any(), any(), any()) }
    }

    @Test
    fun `connect maps Subsonic auth failure`() = runTest {
        coEvery { serverProbe.ping(any(), any(), any(), any()) } throws
            IllegalStateException("40: Wrong username or password")

        val vm = vm()
        vm.onUrlChanged("https://music.example.com")
        vm.onUsernameChanged("user")
        vm.onPasswordChanged("wrong")
        vm.connect()
        advanceUntilIdle()

        assertEquals("40: Wrong username or password", vm.state.value.error)
        assertFalse(vm.state.value.connected)
    }

    @Test
    fun `editing fields cancels in-flight connect`() = runTest {
        coEvery { serverProbe.ping(any(), any(), any(), any()) } coAnswers {
            kotlinx.coroutines.delay(10_000)
        }

        val vm = vm()
        vm.onUrlChanged("https://music.example.com")
        vm.onUsernameChanged("user")
        vm.onPasswordChanged("pass")
        vm.connect()
        // Run only currently ready tasks — do not advance virtual delay.
        testScheduler.runCurrent()
        assertTrue(vm.state.value.isConnecting)

        vm.onUrlChanged("https://other.example.com")
        assertFalse(vm.state.value.isConnecting)
        // Cancellation must not surface as a mapped connect error.
        assertEquals(null, vm.state.value.error)
    }

    @Test
    fun `connect fails closed when credential persist returns false`() = runTest {
        coEvery { serverProbe.ping(any(), any(), any(), any()) } just runs
        every { serverConfigStore.set(any(), any(), any()) } throws
            IllegalStateException("Could not save server settings securely. Try again.")

        val vm = vm()
        vm.onUrlChanged("https://music.example.com")
        vm.onUsernameChanged("user")
        vm.onPasswordChanged("pass")
        vm.connect()
        advanceUntilIdle()

        assertFalse(vm.state.value.connected)
        assertTrue(vm.state.value.error?.contains("save server settings") == true)
    }
}
