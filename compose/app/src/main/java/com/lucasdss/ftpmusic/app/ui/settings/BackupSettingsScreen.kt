package com.lucasdss.ftpmusic.app.ui.settings

import androidx.compose.material3.MaterialTheme

import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.backup.BackupRetention
import com.lucasdss.ftpmusic.app.data.backup.ConfigBackupService
import com.lucasdss.ftpmusic.app.data.backup.LocalBackupCopy
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.components.ConfirmationSheet
import com.lucasdss.ftpmusic.app.ui.components.SectionCard
import com.lucasdss.ftpmusic.app.ui.components.SectionLabel
import com.lucasdss.ftpmusic.app.ui.components.SectionToggleRow
import com.lucasdss.ftpmusic.app.ui.components.SettingsPageScaffold
import com.lucasdss.ftpmusic.app.ui.components.settingsTextFieldColors
import com.lucasdss.ftpmusic.app.ui.cornerS
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.textLabelM
import com.lucasdss.ftpmusic.app.ui.textLabelS
import java.text.DateFormat
import java.util.Date

@Composable
fun BackupSettingsScreen(
    onBack: () -> Unit = {},
    viewModel: BackupViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var pendingRestoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var pendingRestoreWhen by remember { mutableStateOf<String?>(null) }
    var showExportPassphrase by remember { mutableStateOf(false) }
    var showRestorePassphrase by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.refresh()
        viewModel.toastEvents.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) viewModel.setFolder(uri)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ConfigBackupService.MIME_ZIP),
    ) { uri ->
        if (uri != null) viewModel.exportTo(uri)
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingRestoreUri = uri
            pendingRestoreWhen = null
            showRestoreConfirm = true
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.settings_page_backup),
        onBack = onBack,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            SectionLabel(stringResource(R.string.settings_backup_section_auto))
            SectionCard {
                Column(Modifier.padding(bottom = 8.dp)) {
                    SectionToggleRow(
                        label = stringResource(R.string.settings_backup_auto_title),
                        subtitle = "",
                        checked = state.automaticEnabled,
                        onToggle = viewModel::setAutomaticEnabled,
                        testTagId = "settings_backup_auto",
                    )
                    Text(
                        stringResource(
                            if (state.automaticEnabled) {
                                R.string.settings_backup_auto_status_on
                            } else {
                                R.string.settings_backup_auto_status_off
                            },
                        ),
                        color = LocalFtpColors.current.foreground,
                        fontSize = textLabelM(),
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .testTag("settings_backup_auto_status"),
                    )
                    BackupSettingLine(
                        label = stringResource(R.string.settings_backup_when_label),
                        value = stringResource(R.string.settings_backup_when_value),
                    )
                    Text(
                        stringResource(R.string.settings_backup_keep_label),
                        color = LocalFtpColors.current.dimmed,
                        fontSize = textLabelS(),
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp),
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val fewer = stringResource(R.string.settings_backup_keep_fewer)
                        val more = stringResource(R.string.settings_backup_keep_more)
                        TextButton(
                            onClick = { viewModel.setRetentionDays(state.retentionDays - 1) },
                            enabled = state.retentionDays > BackupRetention.MIN_DAYS && !state.busy,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = fewer }
                                .testTag("settings_backup_days_less"),
                        ) {
                            Text("−", color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            stringResource(R.string.settings_backup_keep_days, state.retentionDays),
                            color = Color.White,
                            fontSize = textLabelM(),
                        )
                        TextButton(
                            onClick = { viewModel.setRetentionDays(state.retentionDays + 1) },
                            enabled = state.retentionDays < BackupRetention.MAX_DAYS && !state.busy,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = more }
                                .testTag("settings_backup_days_more"),
                        ) {
                            Text("+", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    val folderLabel = state.folderLabel
                    val whereValue = if (folderLabel == null) {
                        stringResource(R.string.settings_backup_where_phone)
                    } else {
                        stringResource(R.string.settings_backup_where_folder, folderLabel)
                    }
                    BackupSettingLine(
                        label = stringResource(R.string.settings_backup_where_label),
                        value = whereValue,
                    )
                    Text(
                        stringResource(R.string.settings_backup_folder_hint),
                        color = LocalFtpColors.current.dimmed,
                        fontSize = textLabelS(),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Row(Modifier.padding(horizontal = 8.dp)) {
                        TextButton(
                            onClick = { folderLauncher.launch(null) },
                            enabled = !state.busy,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_backup_folder_choose"),
                        ) {
                            Text(
                                stringResource(R.string.settings_backup_folder_choose),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (state.folderLabel != null) {
                            TextButton(
                                onClick = viewModel::clearFolder,
                                enabled = !state.busy,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            ) {
                                Text(
                                    stringResource(R.string.settings_backup_folder_clear),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    BackupSettingLine(
                        label = stringResource(R.string.settings_backup_secrets_label),
                        value = stringResource(R.string.settings_backup_secrets_value),
                    )
                    BackupSettingLine(
                        label = stringResource(R.string.settings_backup_passphrase_unused_label),
                        value = stringResource(R.string.settings_backup_passphrase_unused),
                    )
                    BackupSettingLine(
                        label = stringResource(R.string.settings_backup_contents_label),
                        value = stringResource(R.string.settings_backup_contents_value),
                    )
                    val lastLabel = if (state.lastSuccessAt <= 0L) {
                        stringResource(R.string.settings_backup_last_never)
                    } else {
                        stringResource(R.string.settings_backup_last_run, formatBackupWhen(state.lastSuccessAt))
                    }
                    Text(
                        lastLabel,
                        color = LocalFtpColors.current.dimmed,
                        fontSize = textLabelM(),
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .testTag("settings_backup_last"),
                    )
                    if (state.folderCopyFailed) {
                        Text(
                            stringResource(R.string.settings_backup_folder_failed),
                            color = LocalFtpColors.current.dimmed,
                            fontSize = textLabelS(),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(spacingS()))
            SectionLabel(stringResource(R.string.settings_backup_section_copies))
            SectionCard {
                Column(Modifier.padding(vertical = 8.dp)) {
                    val copies = state.localCopies
                    if (copies.isEmpty()) {
                        Text(
                            stringResource(R.string.settings_backup_copies_empty),
                            color = LocalFtpColors.current.dimmed,
                            fontSize = textLabelM(),
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("settings_backup_copies_summary"),
                        )
                    } else {
                        val totalBytes = copies.sumOf { it.bytes }
                        Text(
                            pluralStringResource(
                                R.plurals.settings_backup_copies_summary,
                                copies.size,
                                copies.size,
                                Formatter.formatFileSize(context, totalBytes),
                            ),
                            color = LocalFtpColors.current.foreground,
                            fontSize = textLabelM(),
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("settings_backup_copies_summary"),
                        )
                        val missingCopy = stringResource(R.string.settings_backup_copy_missing)
                        copies.forEach { copy ->
                            PhoneCopyRow(
                                copy = copy,
                                enabled = !state.busy,
                                onRestore = {
                                    val uri = viewModel.uriForLocal(copy.epoch)
                                    if (uri != null) {
                                        pendingRestoreUri = uri
                                        pendingRestoreWhen = formatBackupWhen(copy.epoch)
                                        showRestoreConfirm = true
                                    } else {
                                        viewModel.reportMissingLocalCopy(missingCopy)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(spacingS()))
            SectionLabel(stringResource(R.string.settings_backup_section_export))
            SectionCard {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.settings_backup_export_hint),
                        color = Color(0xFF888888),
                        fontSize = textLabelM(),
                    )
                    Spacer(Modifier.height(12.dp))
                    SectionToggleRow(
                        label = stringResource(R.string.settings_backup_include_secrets),
                        subtitle = stringResource(R.string.settings_backup_include_secrets_sub),
                        checked = state.includeSecrets,
                        onToggle = { viewModel.setIncludeSecrets(it) },
                        testTagId = "settings_backup_include_secrets",
                    )
                    if (state.includeSecrets) {
                        Spacer(Modifier.height(8.dp))
                        PassphraseFields(
                            passphrase = state.exportPassphrase,
                            confirm = state.exportPassphraseConfirm,
                            show = showExportPassphrase,
                            onShowToggle = { showExportPassphrase = !showExportPassphrase },
                            onPassphrase = viewModel::setExportPassphrase,
                            onConfirm = viewModel::setExportPassphraseConfirm,
                            confirmVisible = true,
                            passphraseTestTag = "settings_backup_passphrase",
                            confirmTestTag = "settings_backup_passphrase_confirm",
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            exportLauncher.launch(viewModel.suggestedFileName())
                        },
                        enabled = !state.busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_backup_export"),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        shape = RoundedCornerShape(cornerS()),
                    ) {
                        Text(stringResource(R.string.settings_backup_export), color = Color.White)
                    }
                }
            }

            Spacer(Modifier.height(spacingS()))
            SectionLabel(stringResource(R.string.settings_backup_section_restore))
            SectionCard {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.settings_backup_restore_hint),
                        color = Color(0xFF888888),
                        fontSize = textLabelM(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.settings_backup_downloads_note),
                        color = Color(0xFF888888),
                        fontSize = textLabelS(),
                    )
                    Spacer(Modifier.height(12.dp))
                    PassphraseFields(
                        passphrase = state.restorePassphrase,
                        confirm = "",
                        show = showRestorePassphrase,
                        onShowToggle = { showRestorePassphrase = !showRestorePassphrase },
                        onPassphrase = viewModel::setRestorePassphrase,
                        onConfirm = {},
                        confirmVisible = false,
                        label = stringResource(R.string.settings_backup_passphrase_restore),
                        passphraseTestTag = "settings_backup_restore_passphrase",
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            importLauncher.launch(
                                arrayOf(
                                    ConfigBackupService.MIME_ZIP,
                                    "application/octet-stream",
                                    "*/*",
                                ),
                            )
                        },
                        enabled = !state.busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_backup_restore"),
                        shape = RoundedCornerShape(cornerS()),
                    ) {
                        Text(stringResource(R.string.settings_backup_restore), color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            if (state.busy) {
                Spacer(Modifier.height(16.dp))
                CircularProgressIndicator(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            state.statusMessage?.let { msg ->
                Spacer(Modifier.height(8.dp))
                Text(
                    msg,
                    color = Color(0xFF888888),
                    fontSize = textLabelM(),
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .testTag("settings_backup_status"),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showRestoreConfirm) {
        val restoreWhen = pendingRestoreWhen
        ConfirmationSheet(
            title = if (restoreWhen == null) {
                stringResource(R.string.settings_backup_restore_confirm_title)
            } else {
                stringResource(R.string.settings_backup_restore_confirm_title_dated, restoreWhen)
            },
            message = stringResource(R.string.settings_backup_restore_confirm_body),
            confirmLabel = stringResource(R.string.settings_backup_restore),
            onConfirm = {
                showRestoreConfirm = false
                val uri = pendingRestoreUri
                pendingRestoreUri = null
                pendingRestoreWhen = null
                if (uri != null) viewModel.restoreFrom(uri)
            },
            onDismiss = {
                showRestoreConfirm = false
                pendingRestoreUri = null
                pendingRestoreWhen = null
            },
        )
    }
}

@Composable
private fun PassphraseFields(
    passphrase: String,
    confirm: String,
    show: Boolean,
    onShowToggle: () -> Unit,
    onPassphrase: (String) -> Unit,
    onConfirm: (String) -> Unit,
    confirmVisible: Boolean,
    label: String = stringResource(R.string.settings_backup_passphrase),
    passphraseTestTag: String,
    confirmTestTag: String = "",
) {
    val transform = if (show) VisualTransformation.None else PasswordVisualTransformation()
    val visibilityCd = if (show) {
        stringResource(R.string.settings_backup_passphrase_hide)
    } else {
        stringResource(R.string.settings_backup_passphrase_show)
    }
    OutlinedTextField(
        value = passphrase,
        onValueChange = onPassphrase,
        label = { Text(label, color = Color(0xFF888888)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(passphraseTestTag),
        colors = settingsTextFieldColors(),
        shape = RoundedCornerShape(cornerS()),
        visualTransformation = transform,
        trailingIcon = {
            IconButton(onClick = onShowToggle) {
                Icon(
                    if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = visibilityCd,
                    tint = Color(0xFF888888),
                )
            }
        },
    )
    if (confirmVisible) {
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = confirm,
            onValueChange = onConfirm,
            label = {
                Text(
                    stringResource(R.string.settings_backup_passphrase_confirm),
                    color = Color(0xFF888888),
                )
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(confirmTestTag),
            colors = settingsTextFieldColors(),
            shape = RoundedCornerShape(cornerS()),
            visualTransformation = transform,
        )
    }
}

@Composable
private fun BackupSettingLine(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(label, color = LocalFtpColors.current.dimmed, fontSize = textLabelS())
        Text(value, color = LocalFtpColors.current.foreground, fontSize = textLabelM())
    }
}

@Composable
private fun PhoneCopyRow(
    copy: LocalBackupCopy,
    enabled: Boolean,
    onRestore: () -> Unit,
) {
    val whenLabel = formatBackupWhen(copy.epoch)
    val sizeLabel = Formatter.formatFileSize(LocalContext.current, copy.bytes)
    val restoreLabel = stringResource(R.string.settings_backup_restore_local, whenLabel)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(whenLabel, color = LocalFtpColors.current.foreground, fontSize = textLabelM())
            Text(
                stringResource(R.string.settings_backup_copy_details, sizeLabel),
                color = LocalFtpColors.current.dimmed,
                fontSize = textLabelS(),
            )
        }
        TextButton(
            onClick = onRestore,
            enabled = enabled,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = restoreLabel }
                .testTag("settings_backup_copy_${copy.epoch}"),
        ) {
            Text(stringResource(R.string.settings_backup_copy_restore), color = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun formatBackupWhen(epoch: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epoch))
