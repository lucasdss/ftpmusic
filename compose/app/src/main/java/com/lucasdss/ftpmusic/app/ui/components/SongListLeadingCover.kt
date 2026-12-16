package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.material3.MaterialTheme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.cornerS
import com.lucasdss.ftpmusic.app.ui.iconLarge
import com.lucasdss.ftpmusic.app.ui.iconSmall

/**
 * Leading chrome for mixed song lists (ADR-0189): cover thumb, or EQ when
 * [isActive]. Album detail keeps metadata track numbers instead.
 */
@Composable
fun SongListLeadingCover(
    coverUrl: String?,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = iconLarge(),
    contentDescription: String? = null,
) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(cornerS()))
            .background(Color(0xFF1E1E1E))
            .testTag("song_list_leading_cover"),
        contentAlignment = Alignment.Center,
    ) {
        if (isActive) {
            SongListLeadingEqBars()
        } else if (coverUrl != null) {
            CoverArtImage(
                url = coverUrl,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                decodeSize = size,
            )
        } else {
            // Decorative: song title in the row already announces the track.
            Icon(
                Icons.Default.MusicNote,
                contentDescription = null,
                tint = LocalFtpColors.current.navUnselected,
                modifier = Modifier
                    .size(iconSmall())
                    .testTag("song_list_leading_fallback"),
            )
        }
    }
}

/** Compact teal EQ bars for the active-row leading slot. */
@Composable
fun SongListLeadingEqBars() {
    val transition = rememberInfiniteTransition(label = "songListEq")
    val bars = listOf(
        transition.animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            "b1",
        ),
        transition.animateFloat(
            0f,
            1f,
            infiniteRepeatable(
                tween(400, easing = FastOutSlowInEasing, delayMillis = 100),
                RepeatMode.Reverse,
            ),
            "b2",
        ),
        transition.animateFloat(
            0f,
            1f,
            infiniteRepeatable(
                tween(550, easing = FastOutSlowInEasing, delayMillis = 200),
                RepeatMode.Reverse,
            ),
            "b3",
        ),
    )
    Row(
        Modifier
            .width(12.dp)
            .height(16.dp)
            .testTag("song_list_leading_eq"),
        horizontalArrangement = Arrangement.spacedBy(1.5.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        bars.forEach { anim ->
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(fraction = 0.35f + anim.value * 0.65f)
                    .clip(RoundedCornerShape(1.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}
