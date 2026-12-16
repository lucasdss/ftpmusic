package com.lucasdss.ftpmusic.app.ui.library

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.cornerM
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXS
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelL

/**
 * Ambient first-login sync status on Home (Substreamer-style).
 * Hidden when [FirstSyncBannerState.Hidden].
 */
@Composable
fun FirstSyncBanner(
    state: FirstSyncBannerState,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state is FirstSyncBannerState.Hidden) return

    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = spacingL(), vertical = spacingS())
            .clip(RoundedCornerShape(cornerM()))
            .background(LocalFtpColors.current.surface)
            .padding(spacingM())
            .testTag("first_sync_banner"),
    ) {
        when (state) {
            FirstSyncBannerState.Hidden -> Unit
            is FirstSyncBannerState.Running -> {
                val display = state.toDisplay()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(spacingS()))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.sync_banner_running_title),
                            color = Color.White,
                            fontSize = textHeadingS(),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(spacingXS()))
                        Text(
                            runningSubtitle(display.subtitle),
                            color = LocalFtpColors.current.dimmed,
                            fontSize = textBodyM(),
                        )
                    }
                }
                val bar = display.barFraction
                if (bar != null) {
                    Spacer(Modifier.height(spacingS()))
                    LinearProgressIndicator(
                        progress = { bar },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color(0xFF2A2A3A),
                    )
                }
            }
            is FirstSyncBannerState.Done -> {
                Text(
                    stringResource(R.string.sync_banner_done_title),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = textHeadingS(),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(spacingXS()))
                Text(
                    stringResource(
                        R.string.sync_banner_done_body,
                        state.albums,
                        state.tracks,
                    ),
                    color = LocalFtpColors.current.dimmed,
                    fontSize = textBodyM(),
                )
            }
            FirstSyncBannerState.Error -> {
                Text(
                    stringResource(R.string.sync_banner_error_title),
                    color = Color(0xFFE84040),
                    fontSize = textHeadingS(),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(spacingXS()))
                Text(
                    stringResource(R.string.sync_banner_error_body),
                    color = LocalFtpColors.current.dimmed,
                    fontSize = textBodyM(),
                )
                Spacer(Modifier.height(spacingS()))
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(cornerM()),
                    modifier = Modifier.testTag("first_sync_banner_retry"),
                ) {
                    Text(
                        stringResource(R.string.sync_banner_retry),
                        color = Color.White,
                        fontSize = textLabelL(),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            is FirstSyncBannerState.PausedCellular -> {
                Text(
                    stringResource(
                        if (state.hardLocal) {
                            R.string.sync_banner_paused_wifi_title
                        } else {
                            R.string.sync_banner_paused_cellular_title
                        },
                    ),
                    color = Color(0xFFFFA726),
                    fontSize = textHeadingS(),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(spacingXS()))
                Text(
                    stringResource(
                        if (state.hardLocal) {
                            R.string.sync_banner_paused_wifi_body
                        } else {
                            R.string.sync_banner_paused_cellular_body
                        },
                    ),
                    color = LocalFtpColors.current.dimmed,
                    fontSize = textBodyM(),
                )
                Spacer(Modifier.height(spacingS()))
                Row(horizontalArrangement = Arrangement.spacedBy(spacingS())) {
                    if (state.hardLocal) {
                        OutlinedButton(
                            onClick = onOpenSettings,
                            shape = RoundedCornerShape(cornerM()),
                        ) {
                            Text(
                                stringResource(R.string.sync_banner_open_settings),
                                fontSize = textLabelL(),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        TextButton(onClick = onRetry) {
                            Text(
                                stringResource(R.string.sync_banner_check_wifi),
                                fontSize = textLabelL(),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else {
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(cornerM()),
                        ) {
                            Text(
                                stringResource(R.string.sync_banner_start),
                                color = Color.White,
                                fontSize = textLabelL(),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        TextButton(onClick = onOpenSettings) {
                            Text(
                                stringResource(R.string.sync_banner_open_settings),
                                fontSize = textLabelL(),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun runningSubtitle(subtitle: FirstSyncRunningSubtitle): String = when (subtitle) {
    FirstSyncRunningSubtitle.Working ->
        stringResource(R.string.sync_banner_running_body)
    is FirstSyncRunningSubtitle.AlbumsSoFar ->
        stringResource(R.string.sync_banner_running_albums, subtitle.count)
    is FirstSyncRunningSubtitle.AlbumsOfTotal ->
        stringResource(R.string.sync_banner_running_progress, subtitle.current, subtitle.total)
    is FirstSyncRunningSubtitle.TrackDrain ->
        stringResource(R.string.sync_banner_running_track_drain, subtitle.current, subtitle.total)
    is FirstSyncRunningSubtitle.TracksSoFar ->
        stringResource(R.string.sync_banner_running_tracks, subtitle.count)
    is FirstSyncRunningSubtitle.Phase ->
        stringResource(R.string.sync_banner_running_phase, subtitle.phase)
}

/** Shimmer-ish placeholders while first sync runs and Home has no catalog yet. */
@Composable
fun FirstSyncEmptySkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = spacingL(), vertical = spacingM())
            .testTag("first_sync_skeleton"),
    ) {
        Text(
            stringResource(R.string.sync_banner_skeleton_title),
            color = LocalFtpColors.current.dimmed,
            fontSize = textBodyM(),
            modifier = Modifier.padding(bottom = spacingM()),
        )
        repeat(4) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = spacingS()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(cornerM()))
                        .background(Color(0xFF1E1E2E)),
                )
                Spacer(Modifier.width(spacingM()))
                Column(Modifier.weight(1f)) {
                    Box(
                        Modifier
                            .fillMaxWidth(0.55f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF252535)),
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier
                            .fillMaxWidth(0.35f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF1E1E2E)),
                    )
                }
            }
        }
    }
}
