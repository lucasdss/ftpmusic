package com.lucasdss.ftpmusic.app.ui.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.data.network.CustomHeadersInterceptor
import com.lucasdss.ftpmusic.app.data.network.ServerProbe
import com.lucasdss.ftpmusic.app.data.preferences.PreferenceBootstrap
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.ServerConfigStore
import com.lucasdss.ftpmusic.app.party.PartyHealthProbe
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ConnectState(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val customHeaders: List<Pair<String, String>> = emptyList(),
    val advancedExpanded: Boolean = false,
    val isConnecting: Boolean = false,
    val error: String? = null,
    val connected: Boolean = false,
    val partyAvailable: Boolean = false,
)

@HiltViewModel
class ServerConnectViewModel @Inject constructor(
    private val serverConfigStore: ServerConfigStore,
    private val serverProbe: ServerProbe,
    private val partyHealthProbe: PartyHealthProbe,
    private val storage: SecureStorage,
) : ViewModel() {
    private val _state = MutableStateFlow(ConnectState())
    val state: StateFlow<ConnectState> = _state.asStateFlow()

    private var connectJob: Job? = null

    init {
        val config = serverConfigStore.initialize(force = true)
        val storedHeaders = storage.get(SecureStorage.KEY_CUSTOM_HEADERS)
            ?.let { PreferenceBootstrap.parseCustomHeaders(it) }
            ?: CustomHeadersInterceptor.headers
        _state.value = _state.value.copy(
            serverUrl = config.url,
            username = config.username,
            password = config.password,
            customHeaders = storedHeaders.ifEmpty { listOf() },
        )
        if (config.url.isNotBlank() && config.username.isNotBlank() && config.password.isNotBlank()) {
            connect()
        }
    }

    fun onUrlChanged(url: String) {
        cancelInFlightConnect()
        _state.value = _state.value.copy(serverUrl = url, connected = false, error = null)
    }

    fun onUsernameChanged(u: String) {
        cancelInFlightConnect()
        _state.value = _state.value.copy(username = u, connected = false, error = null)
    }

    fun onPasswordChanged(p: String) {
        cancelInFlightConnect()
        _state.value = _state.value.copy(password = p, connected = false, error = null)
    }

    fun onHeadersChanged(headers: List<Pair<String, String>>) {
        cancelInFlightConnect()
        _state.value = _state.value.copy(customHeaders = headers, connected = false, error = null)
    }

    fun toggleAdvanced() {
        _state.value = _state.value.copy(advancedExpanded = !_state.value.advancedExpanded)
    }

    fun connect() {
        val s = _state.value
        val input = validateServerConnectionInput(s.serverUrl, s.username, s.password)
            .getOrElse {
                _state.value = _state.value.copy(error = it.message, connected = false)
                return
            }
        val draftHeaders = s.customHeaders
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            _state.value = _state.value.copy(isConnecting = true, error = null)
            try {
                // Probe with draft headers only — do not mutate interceptor/storage until ok.
                serverProbe.ping(input.url, input.username, input.password, draftHeaders)
                serverConfigStore.set(input.url, input.username, input.password)
                val sanitized = CustomHeadersInterceptor.sanitizeHeaders(draftHeaders)
                CustomHeadersInterceptor.updateHeaders(sanitized)
                if (!storage.put(
                        SecureStorage.KEY_CUSTOM_HEADERS,
                        PreferenceBootstrap.encodeCustomHeaders(sanitized),
                    )
                ) {
                    throw IllegalStateException("Could not save server settings securely. Try again.")
                }
                val party = partyHealthProbe.probe()
                _state.value = _state.value.copy(
                    isConnecting = false,
                    connected = true,
                    error = null,
                    customHeaders = sanitized,
                    partyAvailable = party?.isUsable() == true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isConnecting = false,
                    connected = false,
                    error = mapConnectException(e),
                )
            }
        }
    }

    private fun cancelInFlightConnect() {
        if (connectJob?.isActive == true) {
            connectJob?.cancel()
            _state.value = _state.value.copy(isConnecting = false)
        }
    }
}
