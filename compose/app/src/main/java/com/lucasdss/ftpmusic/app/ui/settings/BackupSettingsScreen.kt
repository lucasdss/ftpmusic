package com.lucasdss.ftpmusic.app.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.backup.ConfigBackupService
import com.lucasdss.ftpmusic.app.ui.BrandTeal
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

@Composable
fun BackupSettingsScreen(
    onBack: () -> Unit = {},
    viewModel: BackupViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var pendingRestoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var showExportPassphrase by remember { mutableStateOf(false) }
    var showRestorePassphrase by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.toastEvents.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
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
                        colors = ButtonDefaults.buttonColors(containerColor = BrandTeal),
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
                        Text(stringResource(R.string.settings_backup_restore), color = BrandTeal)
                    }
                }
            }

            if (state.busy) {
                Spacer(Modifier.height(16.dp))
                CircularProgressIndicator(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = BrandTeal,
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
        ConfirmationSheet(
            title = stringResource(R.string.settings_backup_restore_confirm_title),
            message = stringResource(R.string.settings_backup_restore_confirm_body),
            confirmLabel = stringResource(R.string.settings_backup_restore),
            onConfirm = {
                showRestoreConfirm = false
                val uri = pendingRestoreUri
                pendingRestoreUri = null
                if (uri != null) viewModel.restoreFrom(uri)
            },
            onDismiss = {
                showRestoreConfirm = false
                pendingRestoreUri = null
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
