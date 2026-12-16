package com.lucasdss.ftpmusic.app.ui.server

import androidx.compose.material3.MaterialTheme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.di.isLoopbackUrl
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.StatusWarn
import com.lucasdss.ftpmusic.app.ui.components.CustomHeadersSection
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.SectionCard
import com.lucasdss.ftpmusic.app.ui.components.settingsTextFieldColors
import com.lucasdss.ftpmusic.app.ui.cornerS
import com.lucasdss.ftpmusic.app.ui.iconSmall
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelL
import com.lucasdss.ftpmusic.app.ui.textMicro

@Composable
fun ServerConnectScreen(
    onConnected: () -> Unit = {},
    viewModel: ServerConnectViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val urlFocus = remember { FocusRequester() }
    var passwordVisible by remember { mutableStateOf(false) }

    LaunchedEffect(state.connected) {
        if (state.connected) onConnected()
    }

    val canConnect = state.serverUrl.isNotBlank() &&
        state.username.isNotBlank() &&
        state.password.isNotEmpty() &&
        !state.isConnecting

    Scaffold(containerColor = LocalFtpColors.current.brandBg) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                stringResource(R.string.connect_screen_title),
                color = Color.White,
                style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag("connect_title"),
            )
            Spacer(Modifier.height(20.dp))

            SectionCard {
                Column(Modifier.padding(16.dp)) {
                    OutlinedTextField(
                        value = state.serverUrl,
                        onValueChange = viewModel::onUrlChanged,
                        label = { Text(stringResource(R.string.connect_field_url_label)) },
                        placeholder = { Text(stringResource(R.string.connect_field_url_placeholder)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(urlFocus)
                            .testTag("connect_url"),
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(cornerS()),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                        ),
                    )
                    if (isLoopbackUrl(state.serverUrl)) {
                        Spacer(Modifier.height(8.dp))
                        FittingText(
                            text = stringResource(R.string.connect_warn_loopback),
                            color = StatusWarn,
                            fontSize = textLabelL(),
                            minFontSize = textMicro(),
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else if (isCleartextServerUrl(state.serverUrl)) {
                        Spacer(Modifier.height(8.dp))
                        FittingText(
                            text = stringResource(R.string.connect_warn_cleartext),
                            color = StatusWarn,
                            fontSize = textLabelL(),
                            minFontSize = textMicro(),
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.username,
                        onValueChange = viewModel::onUsernameChanged,
                        label = { Text(stringResource(R.string.connect_field_username_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("connect_username"),
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(cornerS()),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                        ),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = state.password,
                        onValueChange = viewModel::onPasswordChanged,
                        label = { Text(stringResource(R.string.connect_field_password_label)) },
                        singleLine = true,
                        visualTransformation =
                            if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    if (passwordVisible) {
                                        stringResource(R.string.connect_password_hide)
                                    } else {
                                        stringResource(R.string.connect_password_show)
                                    },
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("connect_password"),
                        colors = settingsTextFieldColors(),
                        shape = RoundedCornerShape(cornerS()),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                focusManager.clearFocus()
                                if (canConnect) viewModel.connect()
                            },
                        ),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            val activeHeaders = state.customHeaders.count { it.first.isNotBlank() && it.second.isNotBlank() }
            val advancedCd = if (state.advancedExpanded) {
                stringResource(R.string.connect_advanced_hide)
            } else {
                stringResource(R.string.connect_advanced_show)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = viewModel::toggleAdvanced)
                    .semantics { contentDescription = advancedCd }
                    .testTag("connect_advanced_toggle")
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(R.string.connect_advanced_toggle),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = textHeadingS(),
                )
                Spacer(Modifier.weight(1f))
                if (activeHeaders > 0) {
                    Text(
                        stringResource(R.string.connect_advanced_badge, activeHeaders),
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = textMicro(),
                    )
                    Spacer(Modifier.size(8.dp))
                }
                Icon(
                    if (state.advancedExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = LocalFtpColors.current.muted,
                    modifier = Modifier.size(iconSmall()),
                )
            }
            AnimatedVisibility(visible = state.advancedExpanded) {
                SectionCard(Modifier.padding(top = 4.dp)) {
                    CustomHeadersSection(
                        headers = state.customHeaders,
                        onHeadersChanged = viewModel::onHeadersChanged,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            val connectCd = if (state.isConnecting) {
                stringResource(R.string.connect_button_connecting_cd)
            } else {
                stringResource(R.string.connect_button_idle_cd)
            }
            Button(
                onClick = { viewModel.connect() },
                enabled = canConnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("connect_button")
                    .semantics { contentDescription = connectCd },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                shape = RoundedCornerShape(cornerS()),
            ) {
                if (state.isConnecting) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.connect_button_connecting), color = Color.White)
                    }
                } else {
                    Text(stringResource(R.string.connect_button_idle), color = Color.White)
                }
            }

            state.error?.let {
                Spacer(Modifier.height(12.dp))
                FittingText(
                    text = it,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    fontSize = textLabelL(),
                    minFontSize = textMicro(),
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("connect_error"),
                )
            }
        }
    }
}
