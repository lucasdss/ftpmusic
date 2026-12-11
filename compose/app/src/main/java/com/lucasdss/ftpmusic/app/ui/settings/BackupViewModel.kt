package com.lucasdss.ftpmusic.app.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.data.backup.BackupArchive
import com.lucasdss.ftpmusic.app.data.backup.BackupExportResult
import com.lucasdss.ftpmusic.app.data.backup.BackupFolderCopy
import com.lucasdss.ftpmusic.app.data.backup.BackupRestoreResult
import com.lucasdss.ftpmusic.app.data.backup.BackupRetention
import com.lucasdss.ftpmusic.app.data.backup.BackupScheduleStore
import com.lucasdss.ftpmusic.app.data.backup.BackupScheduler
import com.lucasdss.ftpmusic.app.data.backup.ConfigBackupService
import com.lucasdss.ftpmusic.app.data.backup.ConfigRestoreService
import com.lucasdss.ftpmusic.app.data.backup.LocalBackupCopy
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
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
    val automaticEnabled: Boolean = false,
    val retentionDays: Int = BackupRetention.DEFAULT_DAYS,
    val folderLabel: String? = null,
    val lastSuccessAt: Long = 0L,
    val folderCopyFailed: Boolean = false,
    val localCopies: List<LocalBackupCopy> = emptyList(),
)

@HiltViewModel
class BackupViewModel @Inject constructor(
    private val backupService: ConfigBackupService,
    private val restoreService: ConfigRestoreService,
    private val schedule: BackupScheduleStore,
    private val scheduler: BackupScheduler,
    private val archive: BackupArchive,
    private val folder: BackupFolderCopy,
) : ViewModel() {
    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    init {
        refresh()
    }

    fun suggestedFileName(): String = backupService.suggestedFileName()

    fun refresh() {
        _state.update {
            it.copy(
                automaticEnabled = schedule.enabled(),
                retentionDays = schedule.retentionDays(),
                folderLabel = schedule.folderLabel(),
                lastSuccessAt = schedule.lastSuccessAt(),
                folderCopyFailed = schedule.folderCopyFailed(),
                localCopies = archive.copies(),
            )
        }
    }

    fun setAutomaticEnabled(value: Boolean) {
        _state.update { it.copy(automaticEnabled = value) }
        viewModelScope.launch(Dispatchers.IO) {
            schedule.setEnabled(value)
            scheduler.sync(value)
        }
    }

    fun setRetentionDays(days: Int) {
        val clamped = BackupRetention.clampDays(days)
        _state.update { it.copy(retentionDays = clamped) }
        viewModelScope.launch(Dispatchers.IO) {
            schedule.setRetentionDays(clamped)
            archive.pruneLocal()
            _state.update { it.copy(localCopies = archive.copies()) }
        }
    }

    fun setFolder(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val label = folder.remember(uri)
            if (label == null) {
                emitToast(MSG_FOLDER)
                return@launch
            }
            schedule.setFolder(uri, label)
            _state.update { it.copy(folderLabel = label, folderCopyFailed = false) }
        }
    }

    fun clearFolder() {
        _state.update { it.copy(folderLabel = null, folderCopyFailed = false) }
        viewModelScope.launch(Dispatchers.IO) {
            schedule.treeUri()?.let { folder.release(it) }
            schedule.clearFolder()
        }
    }

    fun uriForLocal(epoch: Long): Uri? = archive.fileForEpoch(epoch)?.let { BackupArchive.uriFor(it) }

    fun reportMissingLocalCopy(message: String) {
        refresh()
        emitToast(message)
    }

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
        if (!claimBusy("Exporting…")) return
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
                BackupExportResult.Busy -> {
                    _state.update { it.copy(busy = false, statusMessage = ConfigBackupService.MSG_BUSY) }
                    emitToast(ConfigBackupService.MSG_BUSY)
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
        if (!claimBusy("Restoring…")) return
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

    private fun claimBusy(status: String): Boolean {
        var claimed = false
        _state.update { current ->
            if (current.busy) {
                current
            } else {
                claimed = true
                current.copy(busy = true, statusMessage = status)
            }
        }
        return claimed
    }

    private fun emitToast(msg: String) {
        _toastEvents.tryEmit(msg)
    }

    companion object {
        const val MSG_FOLDER = "Could not use that folder"
    }
}
