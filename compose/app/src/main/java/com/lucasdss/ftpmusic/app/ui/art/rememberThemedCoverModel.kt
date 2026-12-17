package com.lucasdss.ftpmusic.app.ui.art

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.lucasdss.ftpmusic.app.data.cover.ThemeArtFilterRecipe
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtCache
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtEntryPoint
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtKeys
import com.lucasdss.ftpmusic.app.ui.LocalThemeId
import com.lucasdss.ftpmusic.app.ui.LocalThemedCoverArtEnabled
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import dagger.hilt.android.EntryPointAccessors
import java.io.File

/**
 * Resolves the display model for album/artist art.
 *
 * When themed styling is on, prefers a **stable** [artKey] cache hit so scroll
 * reuse does not flash the original while [sourceUrl] churns between remote and
 * `file://` authentic-cache paths.
 *
 * Pref comes from [LocalThemedCoverArtEnabled] (hoisted at theme root) — Lazy
 * items must not each collect the preference Flow.
 */
@Composable
fun rememberThemedCoverModel(
    sourceUrl: String?,
    sizePx: Int,
    /** Stable art identity (coverArt id / artist|album). Prefer over URL. */
    artKey: String? = null,
    sourceKey: String? = null,
): String? {
    val context = LocalContext.current
    val themeId = ThemeCatalog.normalizeId(LocalThemeId.current)
    val enabled = LocalThemedCoverArtEnabled.current
    val entry = remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ThemedCoverArtEntryPoint::class.java,
            )
        }.getOrNull()
    }
    val cache = remember(entry, context) {
        entry?.themedCoverArtCache() ?: ThemedCoverArtCache.getInstance(context)
    }

    val key = remember(artKey, sourceKey, sourceUrl) {
        when {
            !artKey.isNullOrBlank() -> artKey
            !sourceKey.isNullOrBlank() -> sourceKey
            else -> ThemedCoverArtKeys.fromResolved(sourceUrl)
        }
    }
    val recipe = ThemeArtFilterRecipe.recipeFor(themeId)
    val bucket = ThemeArtFilterRecipe.sizeBucket(sizePx)
    val cacheKey = remember(themeId, key, bucket) {
        cache.cacheKey(themeId, key, bucket)
    }
    val version = cache.observeVersion(cacheKey)

    // Sticky across sourceUrl churn for the same logical art + theme + bucket.
    var stickyThemedPath by remember(themeId, key, bucket) { mutableStateOf<String?>(null) }

    val indexedPath = remember(themeId, key, bucket, version, enabled, recipe != null) {
        if (!enabled || recipe == null || key.isBlank() || key == "unknown") {
            null
        } else {
            cache.existingPath(themeId, key, bucket)
        }
    }

    // Drop sticky when clear/evict/corrupt deleted the file (version bump or miss).
    val liveSticky = stickyThemedPath?.takeIf { path ->
        val f = File(path)
        f.exists() && f.length() > 0L
    }

    SideEffect {
        when {
            indexedPath != null -> stickyThemedPath = indexedPath
            liveSticky == null && stickyThemedPath != null -> stickyThemedPath = null
            !enabled || recipe == null -> stickyThemedPath = null
        }
    }

    val themedPath = if (enabled && recipe != null) {
        indexedPath ?: liveSticky
    } else {
        null
    }

    LaunchedEffect(enabled, themeId, key, sourceUrl, sizePx, themedPath, recipe != null) {
        if (sourceUrl.isNullOrBlank()) return@LaunchedEffect
        if (!enabled || recipe == null) return@LaunchedEffect
        if (key.isBlank() || key == "unknown") return@LaunchedEffect
        if (themedPath != null) return@LaunchedEffect
        cache.requestThemed(themeId, key, sourceUrl, sizePx)
    }

    if (sourceUrl.isNullOrBlank() && themedPath == null) return null
    if (!enabled || recipe == null) return sourceUrl
    return themedPath ?: sourceUrl
}
