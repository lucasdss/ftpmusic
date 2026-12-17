package com.lucasdss.ftpmusic.app.ui.art

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.data.cover.ThemeArtFilterRecipe
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtCache
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtEntryPoint
import com.lucasdss.ftpmusic.app.ui.LocalThemeId
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Resolves the display model for album/artist art.
 * When themed styling is off or theme is classic, returns [sourceUrl] unchanged.
 * Otherwise returns a themed file path when ready, keeping [sourceUrl] until then.
 */
@Composable
fun rememberThemedCoverModel(
    sourceUrl: String?,
    sizePx: Int,
    sourceKey: String? = sourceUrl,
): String? {
    val context = LocalContext.current
    val themeId = ThemeCatalog.normalizeId(LocalThemeId.current)
    val entry = remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ThemedCoverArtEntryPoint::class.java,
            )
        }.getOrNull()
    }
    val preferenceFlow = remember(entry) {
        entry?.themedCoverArtPreference()?.enabled ?: MutableStateFlow(false)
    }
    val enabled by preferenceFlow.collectAsStateWithLifecycle(false)
    val cache = remember(entry, context) {
        entry?.themedCoverArtCache() ?: ThemedCoverArtCache.getInstance(context)
    }

    val key = sourceKey ?: sourceUrl.orEmpty()
    val recipe = ThemeArtFilterRecipe.recipeFor(themeId)
    val bucket = ThemeArtFilterRecipe.sizeBucket(sizePx)
    val cacheKey = remember(themeId, key, bucket) {
        cache.cacheKey(themeId, key, bucket)
    }
    // Always observe so enable/theme flips recompose (hooks must stay unconditional).
    val version = cache.observeVersion(cacheKey)
    val themedPath = remember(themeId, key, bucket, version, enabled, recipe != null) {
        if (!enabled || recipe == null || key.isBlank()) {
            null
        } else {
            cache.existingPath(themeId, key, bucket)
        }
    }

    LaunchedEffect(enabled, themeId, key, sourceUrl, sizePx, themedPath, recipe != null) {
        if (sourceUrl.isNullOrBlank()) return@LaunchedEffect
        if (!enabled || recipe == null) return@LaunchedEffect
        if (themedPath != null) return@LaunchedEffect
        cache.requestThemed(themeId, key, sourceUrl, sizePx)
    }

    if (sourceUrl.isNullOrBlank()) return null
    if (!enabled || recipe == null) return sourceUrl
    return themedPath ?: sourceUrl
}
