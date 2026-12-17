package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.lucasdss.ftpmusic.app.data.cover.ThemeChromeCatalog
import com.lucasdss.ftpmusic.app.ui.LocalThemeId

/**
 * In-app FTP Music wordmark from themed `theme_chrome` assets (ADR-0194).
 * Store / launcher assets stay on play_store_icon_512.
 */
@Composable
fun FtpMusicLogo(
    modifier: Modifier = Modifier,
    contentDescription: String? = "FTP Music",
) {
    val themeId = LocalThemeId.current
    AsyncImage(
        model = ThemeChromeCatalog.logoUri(themeId),
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize(),
    )
}
