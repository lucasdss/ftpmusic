package com.lucasdss.ftpmusic.app.ui.components

import com.lucasdss.ftpmusic.app.ui.LocalFtpColors

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.repository.ShareExpiryPreset
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelM

/** Confirm payload for [ShareTrackSheet] (ADR-0167 + ADR-0170). */
sealed class ShareTrackAction {
    data class Link(val expiresAtMs: Long) : ShareTrackAction()
    data object ShareFile : ShareTrackAction()
    data object SaveToDownloads : ShareTrackAction()
}

private enum class ShareSheetMode { LINK, FILE, DOWNLOADS }

/**
 * Mode picker + confirm for track share (link / file / Downloads).
 * [onConfirm] receives the action; for file/Downloads call [onComplete] when
 * materialize finishes so the sheet can dismiss after preparing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareTrackSheet(
    title: String,
    artist: String?,
    onConfirm: (action: ShareTrackAction, onComplete: () -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by remember { mutableStateOf(ShareSheetMode.LINK) }
    var preset by remember { mutableStateOf(ShareExpiryPreset.DEFAULT) }
    var preparing by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = { if (!preparing) onDismiss() },
        sheetState = sheetState,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .verticalScroll(rememberScrollState())
                .testTag("share_track_sheet"),
        ) {
            // Single M3 dragHandle (default) — no duplicate custom handle bar.
            Column(Modifier.padding(horizontal = spacingXL(), vertical = spacingL())) {
                Text(
                    stringResource(R.string.player_share_track_title),
                    color = Color.White,
                    fontSize = textHeadingS(),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    title,
                    color = Color.White,
                    fontSize = textBodyM(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = spacingS()),
                )
                val subtitleArtist = artist?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.player_share_track_unknown_artist)
                Text(
                    subtitleArtist,
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelM(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when (mode) {
                        ShareSheetMode.LINK -> stringResource(R.string.player_share_track_subtitle)
                        ShareSheetMode.FILE -> stringResource(R.string.player_share_track_subtitle_file)
                        ShareSheetMode.DOWNLOADS -> stringResource(R.string.player_share_track_subtitle_downloads)
                    },
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelM(),
                    modifier = Modifier.padding(top = spacingS()),
                )
            }
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )
            Text(
                stringResource(R.string.player_share_track_mode),
                color = Color(0xFFAAAAAA),
                fontSize = textLabelM(),
                modifier = Modifier.padding(horizontal = spacingXL(), vertical = spacingS()),
            )
            SegmentedChipRow {
                SegmentedChip(
                    label = stringResource(R.string.player_share_track_mode_link),
                    selected = mode == ShareSheetMode.LINK,
                    onClick = { if (!preparing) mode = ShareSheetMode.LINK },
                    modifier = Modifier.weight(1f).testTag("share_mode_link"),
                )
                SegmentedChip(
                    label = stringResource(R.string.player_share_track_mode_file),
                    selected = mode == ShareSheetMode.FILE,
                    onClick = { if (!preparing) mode = ShareSheetMode.FILE },
                    modifier = Modifier.weight(1f).testTag("share_mode_file"),
                )
                SegmentedChip(
                    label = stringResource(R.string.player_share_track_mode_downloads),
                    selected = mode == ShareSheetMode.DOWNLOADS,
                    onClick = { if (!preparing) mode = ShareSheetMode.DOWNLOADS },
                    modifier = Modifier.weight(1f).testTag("share_mode_downloads"),
                )
            }
            if (mode == ShareSheetMode.LINK) {
                Text(
                    stringResource(R.string.player_share_track_expires),
                    color = Color(0xFFAAAAAA),
                    fontSize = textLabelM(),
                    modifier = Modifier.padding(horizontal = spacingXL(), vertical = spacingS()),
                )
                SegmentedChipRow {
                    ExpiryChip(
                        label = stringResource(R.string.player_share_track_expiry_1d),
                        selected = preset == ShareExpiryPreset.ONE_DAY,
                        onClick = { if (!preparing) preset = ShareExpiryPreset.ONE_DAY },
                        modifier = Modifier.weight(1f).testTag("share_expiry_1d"),
                    )
                    ExpiryChip(
                        label = stringResource(R.string.player_share_track_expiry_7d),
                        selected = preset == ShareExpiryPreset.SEVEN_DAYS,
                        onClick = { if (!preparing) preset = ShareExpiryPreset.SEVEN_DAYS },
                        modifier = Modifier.weight(1f).testTag("share_expiry_7d"),
                    )
                    ExpiryChip(
                        label = stringResource(R.string.player_share_track_expiry_30d),
                        selected = preset == ShareExpiryPreset.THIRTY_DAYS,
                        onClick = { if (!preparing) preset = ShareExpiryPreset.THIRTY_DAYS },
                        modifier = Modifier.weight(1f).testTag("share_expiry_30d"),
                    )
                    ExpiryChip(
                        label = stringResource(R.string.player_share_track_expiry_1y),
                        selected = preset == ShareExpiryPreset.ONE_YEAR,
                        onClick = { if (!preparing) preset = ShareExpiryPreset.ONE_YEAR },
                        modifier = Modifier.weight(1f).testTag("share_expiry_1y"),
                    )
                }
            }
            Spacer(Modifier.height(spacingL()))
            Button(
                onClick = {
                    if (preparing) return@Button
                    when (mode) {
                        ShareSheetMode.LINK -> {
                            onConfirm(ShareTrackAction.Link(preset.expiresAtMs())) { }
                            onDismiss()
                        }
                        ShareSheetMode.FILE -> {
                            preparing = true
                            onConfirm(ShareTrackAction.ShareFile) {
                                preparing = false
                                onDismiss()
                            }
                        }
                        ShareSheetMode.DOWNLOADS -> {
                            preparing = true
                            onConfirm(ShareTrackAction.SaveToDownloads) {
                                preparing = false
                                onDismiss()
                            }
                        }
                    }
                },
                enabled = !preparing,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacingXL())
                    .testTag("share_track_confirm"),
            ) {
                Text(
                    when {
                        preparing -> stringResource(R.string.player_share_track_preparing)
                        mode == ShareSheetMode.FILE -> stringResource(R.string.player_share_track_confirm_file)
                        mode == ShareSheetMode.DOWNLOADS ->
                            stringResource(R.string.player_share_track_confirm_downloads)
                        else -> stringResource(R.string.player_share_track_confirm)
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun ExpiryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SegmentedChip(label = label, selected = selected, onClick = onClick, modifier = modifier)
}
