package com.lucasdss.ftpmusic.app.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.data.backup.BackupExportResult
import com.lucasdss.ftpmusic.app.data.backup.BackupRestoreResult
import com.lucasdss.ftpmusic.app.data.backup.ConfigBackupService
import com.lucasdss.ftpmusic.app.data.backup.ConfigRestoreService
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BackupUiState(
    val includeSecrets: Boolean = false,
    val exportPassphrase: String = "",
    val exportPassphraseConfirm: String = "",
    val restorePassphrase: String = "",
    val busy: Boolean = false,
    val statusMessage: String? = null,
)

@HiltViewModel
class BackupViewModel @Inject constructor(
    private val backupService: ConfigBackupService,
    private val restoreService: ConfigRestoreService,
) : ViewModel() {
    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    fun suggestedFileName(): String = backupService.suggestedFileName()

    fun setIncludeSecrets(value: Boolean) {
        _state.update {
            it.copy(
                includeSecrets = value,
                statusMessage = null,
                exportPassphrase = if (value) it.exportPassphrase else "",
                exportPassphraseConfirm = if (value) it.exportPassphraseConfirm else "",
            )
        }
    }

    fun setExportPassphrase(value: String) {
        _state.update { it.copy(exportPassphrase = value) }
    }

    fun setExportPassphraseConfirm(value: String) {
        _state.update { it.copy(exportPassphraseConfirm = value) }
    }

    fun setRestorePassphrase(value: String) {
        _state.update { it.copy(restorePassphrase = value) }
    }

    fun clearStatus() {
        _state.update { it.copy(statusMessage = null) }
    }

    fun exportTo(uri: Uri) {
        val s = _state.value
        if (s.includeSecrets) {
            if (s.exportPassphrase.isEmpty()) {
                emitToast("Enter a passphrase to protect secrets")
                return
            }
            if (s.exportPassphrase != s.exportPassphraseConfirm) {
                emitToast("Passphrases do not match")
                return
            }
        }
        // Claim busy synchronously so double-taps cannot race before the coroutine runs.
        var claimed = false
        _state.update { current ->
            if (current.busy) {
                current
            } else {
                claimed = true
                current.copy(busy = true, statusMessage = "Exporting…")
            }
        }
        if (!claimed) return
        viewModelScope.launch {
            when (
                val result = backupService.exportToUri(
                    uri = uri,
                    includeSecrets = s.includeSecrets,
                    passphrase = s.exportPassphrase.takeIf { s.includeSecrets },
                )
            ) {
                is BackupExportResult.Ok -> {
                    val msg = "Backup saved" +
                        if (result.downloadedCount > 0) {
                            " (${result.downloadedCount} downloads will re-fetch on restore)"
                        } else {
                            ""
                        }
                    _state.update { it.copy(busy = false, statusMessage = msg) }
                    emitToast(msg)
                }
                is BackupExportResult.Failed -> {
                    _state.update { it.copy(busy = false, statusMessage = result.message) }
                    emitToast(result.message)
                }
            }
        }
    }

    fun restoreFrom(uri: Uri) {
        val s = _state.value
        var claimed = false
        _state.update { current ->
            if (current.busy) {
                current
            } else {
                claimed = true
                current.copy(busy = true, statusMessage = "Restoring…")
            }
        }
        if (!claimed) return
        viewModelScope.launch {
            when (
                val result = restoreService.restoreFromUri(
                    uri = uri,
                    passphrase = s.restorePassphrase.takeIf { it.isNotEmpty() },
                )
            ) {
                BackupRestoreResult.Restarting -> {
                    _state.update { it.copy(statusMessage = "Restarting…") }
                }
                is BackupRestoreResult.Failed -> {
                    _state.update { it.copy(busy = false, statusMessage = result.message) }
                    emitToast(result.message)
                }
            }
        }
    }

    private fun emitToast(msg: String) {
        _toastEvents.tryEmit(msg)
    }
}
