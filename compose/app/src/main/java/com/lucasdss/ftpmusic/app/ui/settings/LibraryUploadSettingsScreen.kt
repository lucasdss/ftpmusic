package com.lucasdss.ftpmusic.app.ui.settings

import androidx.compose.material3.MaterialTheme

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.library.LibraryPairSession
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.components.ConfirmationSheet
import com.lucasdss.ftpmusic.app.ui.components.SectionCard
import com.lucasdss.ftpmusic.app.ui.components.SectionLabel
import com.lucasdss.ftpmusic.app.ui.components.SettingsPageScaffold
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingL
import com.lucasdss.ftpmusic.app.ui.textLabelM
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun LibraryUploadSettingsRoute(
    onBack: () -> Unit = {},
    viewModel: LibraryUploadViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.signedIn) {
        if (!state.signedIn) return@LaunchedEffect
        while (true) {
            delay(4_000)
            viewModel.refresh()
        }
    }
    LibraryUploadSettingsScreen(
        state = state,
        onBack = onBack,
        onStart = viewModel::start,
        onRevoke = viewModel::revoke,
        onStopAll = viewModel::stopAll,
    )
}

@Composable
fun LibraryUploadSettingsScreen(
    state: LibraryUploadUiState,
    onBack: () -> Unit = {},
    onStart: () -> Unit = {},
    onRevoke: (String) -> Unit = {},
    onStopAll: () -> Unit = {},
) {
    val context = LocalContext.current
    var confirmStop by remember { mutableStateOf(false) }

    SettingsPageScaffold(
        title = stringResource(R.string.settings_page_library_upload),
        onBack = onBack,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                stringResource(R.string.settings_library_upload_hint),
                color = LocalFtpColors.current.muted,
                fontSize = textBodyM(),
                modifier = Modifier.padding(bottom = 16.dp),
            )
            if (!state.uploadAvailable) {
                Text(
                    stringResource(R.string.settings_library_upload_unavailable),
                    color = Color.White,
                    fontSize = textBodyM(),
                    modifier = Modifier.testTag("library_upload_unavailable"),
                )
                return@Column
            }
            if (!state.signedIn) {
                Text(
                    stringResource(R.string.settings_library_upload_offline),
                    color = Color.White,
                    fontSize = textBodyM(),
                    modifier = Modifier.testTag("library_upload_offline"),
                )
                return@Column
            }
            val code = state.pendingCode
            if (!code.isNullOrBlank()) {
                PairingCodeHero(
                    code = code,
                    expiresAtMillis = state.pendingExpiresAtMillis,
                    pageUrl = state.pageUrl,
                    onCopyUrl = {
                        copyText(context, state.pageUrl.orEmpty())
                    },
                )
                Spacer(Modifier.height(20.dp))
            }
            Button(
                onClick = onStart,
                enabled = !state.loading,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("library_upload_start"),
            ) {
                if (state.loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.height(18.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(stringResource(R.string.settings_library_upload_start))
                }
            }
            state.errorRes?.let { res ->
                Text(
                    stringResource(res),
                    color = Color.White,
                    fontSize = textLabelM(),
                    modifier = Modifier.padding(top = spacingS()),
                )
            }
            Spacer(Modifier.height(24.dp))
            SectionLabel(stringResource(R.string.settings_library_upload_sessions))
            if (state.sessions.isEmpty()) {
                Text(
                    stringResource(R.string.settings_library_upload_empty),
                    color = LocalFtpColors.current.muted,
                    fontSize = textBodyM(),
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .testTag("library_upload_empty"),
                )
            } else {
                state.sessions.forEach { row ->
                    SessionRow(row = row, onRevoke = { onRevoke(row.id) })
                    Spacer(Modifier.height(8.dp))
                }
                TextButton(
                    onClick = { confirmStop = true },
                    modifier = Modifier.testTag("library_upload_stop_all"),
                ) {
                    Text(stringResource(R.string.settings_library_upload_stop_all), color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
    if (confirmStop) {
        ConfirmationSheet(
            title = stringResource(R.string.settings_library_upload_stop_title),
            message = stringResource(R.string.settings_library_upload_stop_body),
            confirmLabel = stringResource(R.string.settings_library_upload_stop_all),
            onConfirm = {
                confirmStop = false
                onStopAll()
            },
            onDismiss = { confirmStop = false },
        )
    }
}

@Composable
private fun PairingCodeHero(
    code: String,
    expiresAtMillis: Long,
    pageUrl: String?,
    onCopyUrl: () -> Unit,
) {
    SectionCard {
        Text(
            text = code,
            color = Color.White,
            fontSize = textHeadingL(),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 3.sp,
            modifier = Modifier
                .testTag("library_upload_code")
                .semantics { contentDescription = code },
        )
        PairCountdown(expiresAtMillis = expiresAtMillis)
        if (!pageUrl.isNullOrBlank()) {
            Text(
                pageUrl,
                color = LocalFtpColors.current.muted,
                fontSize = textLabelM(),
                modifier = Modifier.padding(top = 8.dp),
            )
            TextButton(
                onClick = onCopyUrl,
                modifier = Modifier.testTag("library_upload_copy_url"),
            ) {
                Text(stringResource(R.string.settings_library_upload_copy_url), color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun PairCountdown(expiresAtMillis: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(expiresAtMillis) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val remain = ((expiresAtMillis - now) / 1000L).coerceAtLeast(0L)
    Text(
        stringResource(R.string.settings_library_upload_expires, remain),
        color = LocalFtpColors.current.muted,
        fontSize = textLabelM(),
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun SessionRow(row: LibraryPairSession, onRevoke: () -> Unit) {
    SectionCard {
        Row(
            Modifier
                .fillMaxWidth()
                .testTag("library_upload_session_${row.id}"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    row.label.ifBlank { stringResource(R.string.settings_library_upload_unnamed) },
                    color = Color.White,
                    fontSize = textBodyM(),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    sessionStatusLine(row),
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelM(),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            TextButton(
                onClick = onRevoke,
                modifier = Modifier.testTag("library_upload_revoke_${row.id}"),
            ) {
                Text(stringResource(R.string.settings_library_upload_revoke), color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun sessionStatusLine(row: LibraryPairSession): String {
    val status = when (row.status) {
        "pending" -> stringResource(R.string.settings_library_upload_status_pending)
        else -> stringResource(R.string.settings_library_upload_status_active)
    }
    val seen = formatLastSeen(row.lastSeen)
    return if (seen == null) status else "$status · $seen"
}

private fun formatLastSeen(raw: String): String? {
    if (raw.isBlank()) return null
    return try {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date.from(Instant.parse(raw)))
    } catch (_: Exception) {
        raw.take(19)
    }
}

private fun copyText(context: android.content.Context, value: String) {
    if (value.isBlank()) return
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("library", value))
    Toast.makeText(context, context.getString(R.string.settings_library_upload_copied), Toast.LENGTH_SHORT).show()
}
