package com.lucasdss.ftpmusic.app.ui.settings

import androidx.compose.material3.MaterialTheme

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.repository.ManagedShare
import com.lucasdss.ftpmusic.app.data.repository.ShareDeleteResult
import com.lucasdss.ftpmusic.app.data.repository.ShareListResult
import com.lucasdss.ftpmusic.app.data.repository.ShareRepository
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.LocalMiniPlayerBottomContentPadding
import com.lucasdss.ftpmusic.app.ui.components.DetailBackButton
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelM
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SharesLoadStatus {
    Loading,
    Ready,
    Offline,
    SharingDisabled,
    Failed,
}

data class SharesUiState(
    val shares: List<ManagedShare> = emptyList(),
    val status: SharesLoadStatus = SharesLoadStatus.Loading,
    val refreshing: Boolean = false,
    val errorMessage: String? = null,
)

@HiltViewModel
class SharesViewModel @Inject constructor(
    private val shareRepository: ShareRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(SharesUiState())
    val state: StateFlow<SharesUiState> = _state.asStateFlow()

    private val loadMutex = Mutex()
    private val deleteInFlight = AtomicBoolean(false)

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            loadMutex.withLock {
                val hadShares = _state.value.shares.isNotEmpty()
                _state.value = _state.value.copy(
                    status = if (hadShares) _state.value.status else SharesLoadStatus.Loading,
                    refreshing = hadShares,
                    errorMessage = null,
                )
                when (val result = shareRepository.listShares()) {
                    is ShareListResult.Success -> {
                        _state.value = SharesUiState(
                            shares = result.shares,
                            status = SharesLoadStatus.Ready,
                            refreshing = false,
                        )
                    }
                    ShareListResult.Offline -> {
                        _state.value = SharesUiState(
                            shares = emptyList(),
                            status = SharesLoadStatus.Offline,
                            refreshing = false,
                        )
                    }
                    ShareListResult.SharingDisabled -> {
                        _state.value = SharesUiState(
                            shares = emptyList(),
                            status = SharesLoadStatus.SharingDisabled,
                            refreshing = false,
                        )
                    }
                    is ShareListResult.Failed -> {
                        _state.value = SharesUiState(
                            shares = emptyList(),
                            status = SharesLoadStatus.Failed,
                            refreshing = false,
                            errorMessage = result.message,
                        )
                    }
                }
            }
        }
    }

    fun deleteShare(shareId: String, onDone: (ShareDeleteResult) -> Unit) {
        if (!deleteInFlight.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val result = shareRepository.deleteShare(shareId)
                if (result is ShareDeleteResult.Success) {
                    // Spec §4: refresh list after delete. Mutex serializes with refresh()
                    // so an in-flight load cannot resurrect the deleted row.
                    loadMutex.withLock {
                        when (val list = shareRepository.listShares()) {
                            is ShareListResult.Success -> {
                                _state.value = SharesUiState(
                                    shares = list.shares,
                                    status = SharesLoadStatus.Ready,
                                    refreshing = false,
                                )
                            }
                            else -> {
                                _state.value = _state.value.copy(
                                    shares = _state.value.shares.filterNot { it.id == shareId },
                                )
                            }
                        }
                    }
                }
                onDone(result)
            } finally {
                deleteInFlight.set(false)
            }
        }
    }
}

@Composable
fun SharesScreen(
    onBack: () -> Unit,
    viewModel: SharesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<ManagedShare?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .background(LocalFtpColors.current.background)
            .testTag("shares_screen"),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DetailBackButton(onBack = onBack, inset = false)
            FittingText(
                text = stringResource(R.string.settings_shares_title),
                color = Color.White,
                fontSize = textHeadingS(),
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            if (state.refreshing) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(18.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp,
                )
            } else {
                TextButton(
                    onClick = { viewModel.refresh() },
                    modifier = Modifier.testTag("shares_refresh"),
                ) {
                    Text("Refresh", color = MaterialTheme.colorScheme.primary, fontSize = textLabelM())
                }
            }
        }

        Text(
            text = stringResource(R.string.settings_shares_hint),
            color = LocalFtpColors.current.navUnselected,
            fontSize = textBodyM(),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        Box(Modifier.fillMaxSize()) {
            when (state.status) {
                SharesLoadStatus.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.settings_shares_loading),
                            color = LocalFtpColors.current.navUnselected,
                        )
                    }
                }
                SharesLoadStatus.Offline -> {
                    SharesMessageBody(stringResource(R.string.settings_shares_offline))
                }
                SharesLoadStatus.SharingDisabled -> {
                    SharesMessageBody(stringResource(R.string.settings_shares_disabled))
                }
                SharesLoadStatus.Failed -> {
                    SharesMessageBody(
                        state.errorMessage
                            ?: stringResource(R.string.settings_shares_failed),
                    )
                }
                SharesLoadStatus.Ready -> {
                    if (state.shares.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.Share,
                                    contentDescription = null,
                                    tint = LocalFtpColors.current.navUnselected,
                                    modifier = Modifier.size(48.dp),
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.settings_shares_empty),
                                    color = Color.White,
                                    fontSize = textHeadingS(),
                                )
                                Text(
                                    stringResource(R.string.settings_shares_empty_hint),
                                    color = LocalFtpColors.current.navUnselected,
                                    fontSize = textBodyM(),
                                    modifier = Modifier.padding(top = 8.dp, start = 32.dp, end = 32.dp),
                                )
                            }
                        }
                    } else {
                        val miniBottomPad = LocalMiniPlayerBottomContentPadding.current
                        LazyColumn(
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                top = 8.dp,
                                end = 16.dp,
                                bottom = 8.dp + miniBottomPad,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(state.shares, key = { it.id }) { share ->
                                ShareRow(
                                    share = share,
                                    onShareAgain = { reShareUrl(context, share.url) },
                                    onDelete = { pendingDelete = share },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { share ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.settings_shares_delete_title)) },
            text = { Text(stringResource(R.string.settings_shares_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        viewModel.deleteShare(share.id) { result ->
                            if (result !is ShareDeleteResult.Success) {
                                val msg = when (result) {
                                    ShareDeleteResult.Offline ->
                                        context.getString(R.string.settings_shares_offline)
                                    ShareDeleteResult.SharingDisabled ->
                                        context.getString(R.string.settings_shares_disabled)
                                    else ->
                                        context.getString(R.string.settings_shares_delete_failed)
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.testTag("shares_delete_confirm"),
                ) {
                    Text(
                        stringResource(R.string.settings_shares_delete_confirm),
                        color = Color(0xFFE84040),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.settings_shares_delete_cancel))
                }
            },
        )
    }
}

@Composable
private fun SharesMessageBody(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            message,
            color = LocalFtpColors.current.navUnselected,
            fontSize = textBodyM(),
            modifier = Modifier.padding(horizontal = 32.dp),
        )
    }
}

@Composable
private fun ShareRow(
    share: ManagedShare,
    onShareAgain: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val subtitle = buildShareSubtitle(context, share)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(LocalFtpColors.current.surfaceElevated)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("shares_row_${share.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                share.title,
                color = Color.White,
                fontSize = textBodyM(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                color = LocalFtpColors.current.navUnselected,
                fontSize = textLabelM(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        IconButton(
            onClick = onShareAgain,
            modifier = Modifier.testTag("shares_row_share_${share.id}"),
        ) {
            Icon(
                Icons.Default.Share,
                contentDescription = stringResource(R.string.settings_shares_reshare),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.testTag("shares_row_delete_${share.id}"),
        ) {
            Icon(
                Icons.Default.Delete,
                contentDescription = stringResource(R.string.settings_shares_delete_confirm),
                tint = Color(0xFFE84040),
            )
        }
    }
}

internal fun buildShareSubtitle(context: Context, share: ManagedShare): String {
    val expiry = share.expiresAtMs?.let { ms ->
        val formatted = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
        context.getString(R.string.settings_shares_expires, formatted)
    } ?: context.getString(R.string.settings_shares_no_expiry)
    val visits = context.getString(R.string.settings_shares_visits, share.visitCount)
    return "$expiry · $visits"
}

private fun reShareUrl(context: Context, url: String) {
    val scheme = Uri.parse(url).scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return
    if (url.any { it == '\n' || it == '\r' || it == '\u0000' }) return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val chooser = Intent.createChooser(
        intent,
        context.getString(R.string.settings_shares_chooser_title),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
        // No share target installed — no-op.
    }
}
