package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.cornerM
import com.lucasdss.ftpmusic.app.ui.detailActionHeight
import com.lucasdss.ftpmusic.app.ui.knobSize
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingXL
import com.lucasdss.ftpmusic.app.ui.textBodyM

/**
 * Shared Play | Shuffle | More chrome for Album / Artist / Playlist / Mix (ADR-0069 / ADR-0173).
 * Artist may omit Shuffle ([onShuffle] null) — Play All order is Settings-driven (ADR-0141).
 *
 * Pad: spacingXL × spacingL. Height: detailActionHeight. Icon–label: 8dp.
 * More hit box ≥ [minTouchTarget]; More stays enabled when [enabled] is false.
 */
@Composable
fun DetailActionRow(
    playLabel: String,
    onPlay: () -> Unit,
    onShuffle: (() -> Unit)?,
    onMore: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    playTestTag: String? = null,
    shuffleTestTag: String? = null,
    moreTestTag: String? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = spacingXL(), vertical = spacingL()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .height(detailActionHeight())
                .clip(RoundedCornerShape(cornerM()))
                .background(
                    Brush.linearGradient(
                        listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary),
                        start = Offset(0f, 0f),
                        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                    ),
                )
                .clickable(enabled = enabled, onClick = onPlay)
                .then(
                    if (playTestTag != null) Modifier.semantics { testTag = playTestTag } else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            val playAlpha = if (enabled) 1f else 0.45f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = playAlpha),
                    modifier = Modifier.size(knobSize()),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    playLabel,
                    color = Color.White.copy(alpha = playAlpha),
                    fontSize = textBodyM(),
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        if (onShuffle != null) {
            Box(
                Modifier
                    .weight(1f)
                    .height(detailActionHeight())
                    .clip(RoundedCornerShape(cornerM()))
                    .background(Color(0xFF252538))
                    .border(
                        1.dp,
                        Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)),
                        RoundedCornerShape(cornerM()),
                    )
                    .clickable(enabled = enabled, onClick = onShuffle)
                    .then(
                        if (shuffleTestTag != null) {
                            Modifier.semantics { testTag = shuffleTestTag }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val shuffleAlpha = if (enabled) 1f else 0.45f
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = null,
                        tint = Color(0xFFCCCCCC).copy(alpha = shuffleAlpha),
                        modifier = Modifier.size(knobSize()),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Shuffle",
                        color = Color(0xFFCCCCCC).copy(alpha = shuffleAlpha),
                        fontSize = textBodyM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        // More stays enabled so empty playlists/mixes can still open overflow (ADR-0173).
        Box(
            Modifier
                .size(minTouchTarget())
                .clip(RoundedCornerShape(cornerM()))
                .background(Color(0xFF252538))
                .clickable(onClick = onMore)
                .then(
                    if (moreTestTag != null) Modifier.semantics { testTag = moreTestTag } else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = "More",
                tint = Color(0xFFAAAAAA),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
