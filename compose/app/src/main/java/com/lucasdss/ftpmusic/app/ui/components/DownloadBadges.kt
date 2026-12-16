package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.*

/**
 * Tint for quiet download statuses (cached / queued). Shared by [DownloadDot] and
 * [AlbumDownloadBadge] so list and cover overlay stay in token parity. Uses
 * [FtpColors.navUnselected] (idle chrome glyphs / UI ≥3:1 on translucent plates);
 * [FtpColors.muted] stays reserved for readable secondary text.
 */
internal fun quietDownloadStatusInk(colors: FtpColors): Color = colors.navUnselected

/** Inline download status indicator — design v3 DownloadDot component. */
@Composable
fun DownloadDot(status: String, modifier: Modifier = Modifier) {
    val quietInk = quietDownloadStatusInk(LocalFtpColors.current)
    when (status) {
        "downloaded" -> Icon(
            Icons.Filled.CheckCircle,
            "downloaded",
            tint = MaterialTheme.colorScheme.secondary,
            modifier = modifier.size(knobSize()),
        )

        "cached" -> Icon(Icons.Filled.Check, "cached", tint = quietInk, modifier = modifier.size(knobSize()))

        "queued" -> Icon(
            Icons.Filled.HourglassEmpty,
            "queued",
            tint = quietInk,
            modifier = modifier.size(knobSize()),
        )

        else -> { /* "none" — render nothing */ }
    }
}

/**
 * Fill + ink for the downloaded album badge. Fill stays opaque so [onAccentFor]
 * contrast is measured against the painted pixels (not an alpha-blended secondary).
 */
internal fun albumDownloadedBadgeColors(secondary: Color): Pair<Color, Color> {
    val fill = secondary
    return fill to onAccentFor(fill)
}

/** Overlay badge on album art — design v3 AlbumDownloadBadge. */
@Composable
fun AlbumDownloadBadge(status: String, modifier: Modifier = Modifier) {
    val colors = LocalFtpColors.current
    val quietInk = quietDownloadStatusInk(colors)
    when (status) {
        "downloaded" -> {
            val (fill, ink) = albumDownloadedBadgeColors(MaterialTheme.colorScheme.secondary)
            Box(
                modifier = modifier.size(iconSmall()).clip(CircleShape)
                    .background(fill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.CheckCircle,
                    null,
                    tint = ink,
                    modifier = Modifier.size(knobSize()),
                )
            }
        }

        // Translucent plate keeps status quiet on art; ink matches DownloadDot.
        "cached" -> Box(
            modifier = modifier.size(iconSmall()).clip(CircleShape)
                .background(colors.surface.copy(alpha = 0.88f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Check, null, tint = quietInk, modifier = Modifier.size(knobSize()))
        }

        "queued" -> Box(
            modifier = modifier.size(iconSmall()).clip(CircleShape)
                .background(colors.surface.copy(alpha = 0.88f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.HourglassEmpty, null, tint = quietInk, modifier = Modifier.size(knobSize()))
        }

        else -> { /* "none" — render nothing */ }
    }
}

/** Determines download status string from cached/downloaded/queued booleans. */
fun downloadStatus(isDownloaded: Boolean, isQueued: Boolean, isCached: Boolean): String = when {
    isDownloaded -> "downloaded"
    isQueued -> "queued"
    isCached -> "cached"
    else -> "none"
}
