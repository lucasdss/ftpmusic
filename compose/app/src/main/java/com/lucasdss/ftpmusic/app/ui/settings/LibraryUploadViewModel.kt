package com.lucasdss.ftpmusic.app.ui.settings

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.library.LibraryPairSession
import com.lucasdss.ftpmusic.app.data.library.LibrarySessionApi
import com.lucasdss.ftpmusic.app.data.library.LibrarySessionClient
import com.lucasdss.ftpmusic.app.data.library.LibrarySessionException
import com.lucasdss.ftpmusic.app.party.PartyHealthProbe
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibraryUploadUiState(
    val signedIn: Boolean = false,
    val uploadAvailable: Boolean = false,
    val loading: Boolean = false,
    val errorRes: Int? = null,
    val pendingCode: String? = null,
    val pendingExpiresAtMillis: Long = 0L,
    val pageUrl: String? = null,
    val sessions: List<LibraryPairSession> = emptyList(),
)

@HiltViewModel
class LibraryUploadViewModel(
    private val api: LibrarySessionApi,
    private val io: CoroutineDispatcher,
    private val probeUploadAvailable: suspend () -> Boolean,
    private val deviceLabel: () -> String = {
        Build.MODEL.take(64).ifBlank { "Android" }
    },
) : ViewModel() {
    @Inject
    constructor(
        client: LibrarySessionClient,
        io: CoroutineDispatcher,
        healthProbe: PartyHealthProbe,
    ) : this(
        api = client,
        io = io,
        probeUploadAvailable = {
            healthProbe.probe()
            healthProbe.isLibraryUploadAvailable()
        },
    )

    private val _state = MutableStateFlow(LibraryUploadUiState())
    val state: StateFlow<LibraryUploadUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val uploadAvailable = runCatching { probeUploadAvailable() }.getOrDefault(false)
            if (!api.signedIn()) {
                _state.value = LibraryUploadUiState(
                    signedIn = false,
                    uploadAvailable = uploadAvailable,
                )
                return@launch
            }
            if (!uploadAvailable) {
                _state.value = LibraryUploadUiState(
                    signedIn = true,
                    uploadAvailable = false,
                    errorRes = R.string.settings_library_upload_unavailable,
                )
                return@launch
            }
            runCatching { withContext(io) { api.list() } }
                .onSuccess { sessions ->
                    val now = System.currentTimeMillis()
                    _state.update { st ->
                        val hasPending = sessions.any { row -> row.status == "pending" }
                        val expired = st.pendingExpiresAtMillis != 0L && now >= st.pendingExpiresAtMillis
                        // Successful list is source of truth: keep the code only while a
                        // pending row still exists (revoked/redeemed/empty clears it).
                        val pendingCode = when {
                            hasPending && !expired -> st.pendingCode
                            else -> null
                        }
                        st.copy(
                            signedIn = true,
                            uploadAvailable = true,
                            loading = false,
                            sessions = sessions,
                            pendingCode = pendingCode,
                            pendingExpiresAtMillis = if (pendingCode == null) 0L else st.pendingExpiresAtMillis,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(
                            signedIn = true,
                            uploadAvailable = true,
                            loading = false,
                            errorRes = mapError(e),
                        )
                    }
                }
        }
    }

    fun start() {
        if (!api.signedIn() || _state.value.loading) return
        viewModelScope.launch {
            val uploadAvailable = runCatching { probeUploadAvailable() }.getOrDefault(false)
            if (!uploadAvailable) {
                _state.update {
                    it.copy(
                        uploadAvailable = false,
                        loading = false,
                        errorRes = R.string.settings_library_upload_unavailable,
                    )
                }
                return@launch
            }
            _state.update { it.copy(loading = true, errorRes = null, uploadAvailable = true) }
            runCatching {
                withContext(io) {
                    api.start(deviceLabel())
                }
            }.onSuccess { started ->
                _state.update {
                    it.copy(
                        loading = false,
                        uploadAvailable = true,
                        pendingCode = started.code,
                        pendingExpiresAtMillis = System.currentTimeMillis() + started.expiresIn * 1000L,
                        pageUrl = started.pageUrl,
                        errorRes = null,
                    )
                }
                refresh()
            }.onFailure { e ->
                _state.update { it.copy(loading = false, errorRes = mapError(e)) }
            }
        }
    }

    fun revoke(id: String) {
        viewModelScope.launch {
            runCatching { withContext(io) { api.revoke(id) } }
                .onSuccess { refresh() }
                .onFailure { e ->
                    _state.update { it.copy(errorRes = mapError(e)) }
                }
        }
    }

    fun stopAll() {
        viewModelScope.launch {
            runCatching { withContext(io) { api.stopAll() } }
                .onSuccess {
                    _state.update {
                        it.copy(
                            pendingCode = null,
                            pendingExpiresAtMillis = 0L,
                            sessions = emptyList(),
                            errorRes = null,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update { it.copy(errorRes = mapError(e)) }
                }
        }
    }

    private fun mapError(e: Throwable): Int {
        val ex = generateSequence(e) { it.cause }.filterIsInstance<LibrarySessionException>().firstOrNull()
        return when (ex?.code) {
            409 -> R.string.settings_library_upload_limit
            501 -> R.string.settings_library_upload_disabled
            401 -> R.string.settings_library_upload_offline
            else -> R.string.settings_library_upload_failed
        }
    }
}
