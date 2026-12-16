package com.lucasdss.ftpmusic.app.ui.settings

import androidx.compose.material3.MaterialTheme

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.ui.DestructiveRed
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.StatusWarn
import com.lucasdss.ftpmusic.app.ui.components.ConfirmationSheet
import com.lucasdss.ftpmusic.app.ui.components.SectionCard
import com.lucasdss.ftpmusic.app.ui.components.SectionLabel
import com.lucasdss.ftpmusic.app.ui.components.SettingsNavRow
import com.lucasdss.ftpmusic.app.ui.components.SettingsPageScaffold
import com.lucasdss.ftpmusic.app.ui.components.settingsTextFieldColors
import com.lucasdss.ftpmusic.app.ui.cornerS
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.textLabelM
import com.lucasdss.ftpmusic.app.ui.textLabelS

@Composable
fun ServerSettingsScreen(
    onBack: () -> Unit = {},
    onServerSettingsSaved: () -> Unit = {},
    onOpenCustomHeaders: () -> Unit = {},
    onDisconnected: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showDisconnect by remember { mutableStateOf(false) }

    SettingsPageScaffold(title = stringResource(R.string.settings_page_server), onBack = onBack) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            SectionLabel(stringResource(R.string.settings_server_connection_label))
            SectionCard {
                Column(Modifier.padding(16.dp)) {
                    OutlinedTextField(
                        value = state.serverUrl,
                        onValueChange = viewModel::setServerUrl,
                        label = { Text(stringResource(R.string.connect_field_url_label), color = LocalFtpColors.current.muted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_url"),
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(cornerS()),
                        placeholder = {
                            Text(
                                stringResource(R.string.connect_field_url_placeholder),
                                color = LocalFtpColors.current.navUnselected,
                            )
                        },
                    )
                    if (com.lucasdss.ftpmusic.app.di.isLoopbackUrl(state.serverUrl)) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.connect_warn_loopback),
                            color = StatusWarn,
                            fontSize = textLabelS(),
                        )
                    } else if (com.lucasdss.ftpmusic.app.ui.server.isCleartextServerUrl(state.serverUrl)) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.connect_warn_cleartext),
                            color = StatusWarn,
                            fontSize = textLabelS(),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.username,
                        onValueChange = viewModel::setUsername,
                        label = { Text(stringResource(R.string.connect_field_username_label), color = LocalFtpColors.current.muted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_username"),
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(cornerS()),
                    )
                    Spacer(Modifier.height(8.dp))
                    var showPassword by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        value = state.password,
                        onValueChange = viewModel::setPassword,
                        label = { Text(stringResource(R.string.connect_field_password_label), color = LocalFtpColors.current.muted) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_password"),
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(cornerS()),
                        visualTransformation = if (showPassword) {
                            androidx.compose.ui.text.input.VisualTransformation.None
                        } else {
                            androidx.compose.ui.text.input.PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showPassword) {
                                        stringResource(R.string.connect_password_hide)
                                    } else {
                                        stringResource(R.string.connect_password_show)
                                    },
                                    tint = LocalFtpColors.current.muted,
                                )
                            }
                        },
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacingS())) {
                        OutlinedButton(
                            onClick = { viewModel.testConnection() },
                            modifier = Modifier.weight(1f).testTag("settings_server_test"),
                            shape = RoundedCornerShape(cornerS()),
                        ) {
                            if (state.isTesting) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Text(stringResource(R.string.settings_server_test_label), color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Button(
                            onClick = {
                                if (viewModel.saveServerSettings()) onServerSettingsSaved()
                            },
                            modifier = Modifier.weight(1f).testTag("settings_server_save"),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(cornerS()),
                        ) { Text(stringResource(R.string.settings_server_save_label), color = Color.White) }
                    }
                    state.testResult?.let { result ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            result,
                            color = if (result.startsWith("✓")) MaterialTheme.colorScheme.primary else Color(0xFFFF6B6B),
                            fontSize = textLabelM(),
                            modifier = Modifier.testTag("settings_server_result"),
                        )
                    }
                }
            }

            Spacer(Modifier.height(spacingM()))
            SectionLabel(stringResource(R.string.settings_server_advanced_label))
            SectionCard {
                val headerCount = state.customHeaders.count { it.first.isNotBlank() && it.second.isNotBlank() }
                SettingsNavRow(
                    title = stringResource(R.string.settings_server_advanced_title),
                    summary = if (headerCount == 0) {
                        stringResource(R.string.settings_server_advanced_none)
                    } else {
                        stringResource(R.string.settings_server_advanced_n, headerCount)
                    },
                    icon = Icons.Default.Tune,
                    onClick = onOpenCustomHeaders,
                    testTag = "settings_server_advanced_headers",
                )
            }

            Spacer(Modifier.height(spacingM()))
            OutlinedButton(
                onClick = { showDisconnect = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .testTag("settings_server_disconnect"),
                shape = RoundedCornerShape(cornerS()),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = DestructiveRed),
            ) {
                Text(stringResource(R.string.settings_server_disconnect), color = DestructiveRed)
            }
        }
    }

    if (showDisconnect) {
        ConfirmationSheet(
            title = stringResource(R.string.settings_server_disconnect_title),
            message = stringResource(R.string.settings_server_disconnect_message),
            confirmLabel = stringResource(R.string.settings_server_disconnect),
            onConfirm = {
                showDisconnect = false
                viewModel.disconnectServer()
                onDisconnected()
            },
            onDismiss = { showDisconnect = false },
        )
    }
}
