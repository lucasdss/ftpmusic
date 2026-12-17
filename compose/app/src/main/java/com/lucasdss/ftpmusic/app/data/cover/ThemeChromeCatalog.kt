package com.lucasdss.ftpmusic.app.data.cover

import android.content.Context
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog

/**
 * Bundled theme chrome under `assets/theme_chrome/<packId>/` (ADR-0194).
 * Logo + Surprise Me art — **not** remapped through classic→anime cover alias.
 */
object ThemeChromeCatalog {
    const val ROOT = "theme_chrome"
    private const val LOGO = "logo.webp"
    private const val SURPRISE_ME = "surprise_me.webp"

    fun normalizePackId(packId: String): String {
        val id = packId.trim().lowercase()
        return if (id in ThemeCatalog.knownIds()) id else ThemeCatalog.DEFAULT_ID
    }

    fun logoPath(packId: String): String =
        "$ROOT/${normalizePackId(packId)}/$LOGO"

    fun surpriseMePath(packId: String): String =
        "$ROOT/${normalizePackId(packId)}/$SURPRISE_ME"

    fun assetUri(assetPath: String): String = "file:///android_asset/$assetPath"

    fun logoUri(packId: String): String = assetUri(logoPath(packId))

    fun surpriseMeUri(packId: String): String = assetUri(surpriseMePath(packId))

    /** True when both chrome files exist for [packId] (after normalize). */
    fun hasChromeAssets(context: Context, packId: String): Boolean {
        val id = normalizePackId(packId)
        return assetExists(context, logoPath(id)) && assetExists(context, surpriseMePath(id))
    }

    private fun assetExists(context: Context, path: String): Boolean =
        try {
            context.assets.open(path).use { /* exists */ }
            true
        } catch (_: Exception) {
            false
        }
}
