package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lucasdss.ftpmusic.app.ui.*

/**
 * Overwrite protection dialog per design spec.
 * Shown when user plays a new album/playlist while priority queue has items.
 *
 * Hosted in a [Dialog] window so callers cannot accidentally bury the overlay
 * under a Column sibling of a fillMaxSize content pane (Mix detail Ask-mode noop).
 *
 * - "Clear & Play": teal→purple gradient button — clears priority queue, starts new context
 * - "Keep Queue": grey #252538 button — aborts context start, keeps priority queue intact
 */
@Composable
fun OverwriteModal(contextName: String, onKeepQueue: () -> Unit, onClearAndPlay: () -> Unit) {
    Dialog(
        onDismissRequest = onKeepQueue,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.75f))
                .semantics { testTag = "overwrite_modal" },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = spacing2XL())
                    .clip(RoundedCornerShape(cornerL()))
                    .background(LocalFtpColors.current.surface)
                    .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(cornerL()))
                    .padding(spacing2XL()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Default.QueueMusic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp),
                )

                Spacer(Modifier.height(spacingS()))

                Text(
                    "Tracks in your queue",
                    color = Color.White,
                    fontSize = textHeadingS(),
                    fontWeight = FontWeight.Bold,
                )

                Spacer(Modifier.height(spacingXS()))

                FittingText(
                    text = "You have tracks in your Priority Queue from \"$contextName\". " +
                        "Do you want to clear them and play this, or keep them?",
                    color = Color(0xFF888888),
                    fontSize = textBodyM(),
                    minFontSize = textMicro(),
                    maxLines = 4,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(spacingL()))

                // Keep Queue button
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(cornerM()))
                        .background(Color(0xFF252538))
                        .clickable { onKeepQueue() }
                        .padding(vertical = spacingM())
                        .semantics { testTag = "overwrite_keep_queue" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Keep Queue",
                        color = Color.White,
                        fontSize = textBodyM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Spacer(Modifier.height(spacingS()))

                // Clear & Play button — teal→purple gradient
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(cornerM()))
                        .background(
                            Brush.linearGradient(
                                listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary),
                            ),
                        )
                        .clickable { onClearAndPlay() }
                        .padding(vertical = spacingM())
                        .semantics { testTag = "overwrite_clear_and_play" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Clear & Play",
                        color = Color.White,
                        fontSize = textBodyM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
