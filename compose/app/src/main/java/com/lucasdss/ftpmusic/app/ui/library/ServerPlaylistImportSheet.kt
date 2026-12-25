package com.lucasdss.ftpmusic.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingM
import com.lucasdss.ftpmusic.app.ui.textLabelM

/** UI state for the server playlist import picker. */
sealed interface ServerPlaylistPickerState {
    data object Idle : ServerPlaylistPickerState
    data object Loading : ServerPlaylistPickerState
    data class Ready(val playlists: List<PlaylistView>) : ServerPlaylistPickerState
    data class Failed(val message: String) : ServerPlaylistPickerState
}

/**
 * Shared Add from Server picker used by Library and Album detail.
 *
 * The body is a plain [Column] with `verticalScroll`; rows are emitted with
 * `forEach` (not a nested `LazyColumn`, which Compose measures with infinite
 * height and rejects at runtime).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerPlaylistImportSheet(
    state: ServerPlaylistPickerState,
    onImport: (PlaylistView) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    emptyMessage: String = "No playlists found on server",
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .verticalScroll(rememberScrollState())
                .testTag("server_playlist_import_sheet"),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFF444444)),
                )
            }
            Text(
                "Add from Server",
                color = Color.White,
                fontSize = textHeadingM(),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
            )
            Spacer(Modifier.height(spacingS()))
            when (state) {
                ServerPlaylistPickerState.Idle,
                ServerPlaylistPickerState.Loading -> {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = spacingXL()),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                is ServerPlaylistPickerState.Failed -> {
                    Text(
                        state.message,
                        color = LocalFtpColors.current.muted,
                        fontSize = textBodyM(),
                        modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
                    )
                    TextButton(
                        onClick = onRetry,
                        modifier = Modifier.padding(horizontal = spacingS()),
                    ) {
                        Text("Retry", color = MaterialTheme.colorScheme.primary)
                    }
                }

                is ServerPlaylistPickerState.Ready -> {
                    if (state.playlists.isEmpty()) {
                        Text(
                            emptyMessage,
                            color = Color(0xFF888888),
                            modifier = Modifier
                                .padding(horizontal = spacingL(), vertical = spacingS()),
                        )
                    } else {
                        state.playlists.forEach { pl ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onImport(pl) }
                                    .padding(horizontal = spacingL(), vertical = spacingM()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.CloudDownload,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(spacingM()))
                                Text(
                                    pl.name,
                                    color = Color.White,
                                    fontSize = textBodyM(),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${pl.trackCount} tracks",
                                    color = Color(0xFF888888),
                                    fontSize = textLabelM(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
