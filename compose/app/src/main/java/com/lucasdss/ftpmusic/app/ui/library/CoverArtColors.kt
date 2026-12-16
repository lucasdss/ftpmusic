package com.lucasdss.ftpmusic.app.ui.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.lucasdss.ftpmusic.app.data.cover.ArtSeedExtractor
import com.lucasdss.ftpmusic.app.ui.art.CoverScheme
import com.lucasdss.ftpmusic.app.ui.art.PlayerCoverScheme

/**
 * Player mini / now-playing palette derived from cover art via Coil + Palette.
 * Detail screens use [com.lucasdss.ftpmusic.app.ui.art.rememberCoverScheme] instead.
 */
data class CoverArtColors(
    val vibrant: Color = Color.Unspecified,
    val darkMuted: Color = Color.Unspecified,
    /** Standard NP/detail backdrop scheme (Y≤0.04). Mini gradient still uses vibrant/darkMuted. */
    val scheme: CoverScheme = CoverScheme.neutral(),
) {
    /** True only when a usable (non-transparent) vibrant seed was extracted. */
    val hasColors: Boolean
        get() = vibrant != Color.Unspecified && vibrant.alpha > 0.01f
}

@Composable
fun rememberCoverArtColors(coverArtUrl: String?): CoverArtColors {
    val accentFallback = MaterialTheme.colorScheme.primary
    var colors by remember(coverArtUrl, accentFallback) {
        mutableStateOf(CoverArtColors(scheme = CoverScheme.neutral(accentFallback)))
    }
    val context = LocalContext.current

    LaunchedEffect(coverArtUrl, accentFallback) {
        if (coverArtUrl.isNullOrBlank()) {
            colors = CoverArtColors(scheme = CoverScheme.neutral(accentFallback))
            return@LaunchedEffect
        }
        val artKey = "player|$coverArtUrl"
        val sourceVersion = coverArtUrl
        ArtSeedExtractor.peekMemory(artKey, sourceVersion)?.let { hit ->
            if (!hit.softFailure) {
                colors = hit.toCoverArtColors(accentFallback)
                return@LaunchedEffect
            }
        }
        val result = ArtSeedExtractor.extractFromModel(
            context = context,
            imageModel = coverArtUrl,
            artKey = artKey,
            sourceVersion = sourceVersion,
        )
        colors = result.toCoverArtColors(accentFallback)
    }
    return colors
}

private fun ArtSeedExtractor.SeedResult.toCoverArtColors(accentFallback: Color): CoverArtColors {
    val seed = color ?: return CoverArtColors(scheme = CoverScheme.neutral(accentFallback))
    if (!CoverScheme.isUsableSeed(seed)) {
        return CoverArtColors(scheme = CoverScheme.neutral(accentFallback))
    }
    val scheme = PlayerCoverScheme.fromSeed(seed, accentFallback)
    // Player mini keeps a brighter mid stop than detail backdrops (Y≤0.15) so the
    // mini gradient stays colorful while darkMuted / scheme.bgTop stay readable.
    return CoverArtColors(
        vibrant = CoverScheme.darkenToMaxLuminance(seed, 0.15f),
        darkMuted = scheme.bgTop,
        scheme = scheme,
    )
}
