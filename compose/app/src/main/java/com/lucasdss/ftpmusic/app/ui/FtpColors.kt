package com.lucasdss.ftpmusic.app.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * App chrome color tokens for a coupled theme (ADR-0194).
 * Classic matches the pre-theme [BrandTeal] / [BrandPurple] / surface literals.
 */
@Immutable
data class FtpColors(
    val primary: Color,
    val secondary: Color,
    val brandBg: Color,
    val background: Color,
    val surface: Color,
    val surface2: Color,
    val surfaceElevated: Color,
    val surfaceChip: Color,
    val surfaceChipIdle: Color,
    val navUnselected: Color,
    val foreground: Color,
    val muted: Color,
    val dimmed: Color,
    val offlineYellow: Color = Color(0xFFFFC800),
    val destructiveRed: Color = Color(0xFFE84040),
    val statusWarn: Color = Color(0xFFFFB74D),
    val statusOk: Color = Color(0xFF66BB6A),
) {
    val castActive: Color get() = primary
    val castIdle: Color get() = dimmed

    companion object {
        val Classic = FtpColors(
            primary = Color(0xFF00C8B4),
            secondary = Color(0xFFB040E8),
            brandBg = Color(0xFF101018),
            background = Color(0xFF12121E),
            surface = Color(0xFF1C1C2E),
            surface2 = Color(0xFF252538),
            surfaceElevated = Color(0xFF161622),
            surfaceChip = Color(0xFF1A1A24),
            surfaceChipIdle = Color(0xFF1C1C1C),
            // ≥4.5:1 vs background so unselected nav labels stay AA (ADR-0194).
            navUnselected = Color(0xFF888888),
            foreground = Color(0xFFE8E8F0),
            // ≥4.5:1 vs background for secondary labels (empty states, section hints).
            muted = Color(0xFF7C7C9C),
            dimmed = Color(0xFF666666),
        )

        /** Saturated teal + magenta — anime key-visual energy. */
        val Anime = Classic.copy(
            primary = Color(0xFF00E0C8),
            secondary = Color(0xFFE040C0),
        )

        /** Cool cyan / magenta-violet on deep navy. */
        val Futuristic = Classic.copy(
            primary = Color(0xFF00E5FF),
            secondary = Color(0xFFE040FF),
            brandBg = Color(0xFF080818),
            background = Color(0xFF0A0A1C),
            surface = Color(0xFF12122A),
            surface2 = Color(0xFF1A1A38),
            surfaceElevated = Color(0xFF0E0E22),
            surfaceChip = Color(0xFF141428),
            surfaceChipIdle = Color(0xFF121220),
        )

        /** Warm ochre / faded red / muted teal. */
        val Vintage = Classic.copy(
            primary = Color(0xFFC4A35A),
            secondary = Color(0xFFC45C48),
            brandBg = Color(0xFF14110E),
            background = Color(0xFF16120F),
            surface = Color(0xFF221C18),
            surface2 = Color(0xFF2C241E),
            surfaceElevated = Color(0xFF1A1512),
            surfaceChip = Color(0xFF1E1814),
            surfaceChipIdle = Color(0xFF1C1814),
            muted = Color(0xFF9A8A78),
        )

        /** Soft translucent accents on dark-tinted paper. */
        val Watercolor = Classic.copy(
            primary = Color(0xFF7EB8C8),
            secondary = Color(0xFFB890D0),
            brandBg = Color(0xFF101418),
            background = Color(0xFF12161A),
            surface = Color(0xFF1A2026),
            surface2 = Color(0xFF222830),
            surfaceElevated = Color(0xFF161A1E),
            surfaceChip = Color(0xFF181E24),
            surfaceChipIdle = Color(0xFF161C22),
            muted = Color(0xFF8898A8),
        )

        /** Grayscale film-noir — near-white primary for chrome contrast. */
        val Noir = Classic.copy(
            primary = Color(0xFFE8E8F0),
            secondary = Color(0xFFAAAAAA),
            brandBg = Color(0xFF080808),
            background = Color(0xFF0C0C0C),
            surface = Color(0xFF161616),
            surface2 = Color(0xFF222222),
            surfaceElevated = Color(0xFF101010),
            surfaceChip = Color(0xFF141414),
            surfaceChipIdle = Color(0xFF121212),
            // ≥4.5:1 vs background so unselected nav labels stay AA.
            navUnselected = Color(0xFF888888),
            // Quieter than navUnselected so Noir still has a subtitle rung (≥4.5:1).
            muted = Color(0xFF7A7A7A),
            // ≥3:1 vs background for decorative borders / disabled chrome.
            dimmed = Color(0xFF666666),
        )
    }
}

val LocalFtpColors = staticCompositionLocalOf { FtpColors.Classic }

/** Active theme pack id (ADR-0194); drives chrome assets via [com.lucasdss.ftpmusic.app.data.cover.ThemeChromeCatalog]. */
val LocalThemeId = staticCompositionLocalOf { ThemeCatalog.DEFAULT_ID }

/**
 * Whether theme filter recipes apply to in-app album/artist art.
 * Provided once at [FtpmusicTheme] so LazyGrid items do not each collect the pref Flow.
 */
val LocalThemedCoverArtEnabled = staticCompositionLocalOf { false }

/** Resolves coupled theme colors for a pack/theme id (ADR-0194). */
object ThemeCatalog {
    const val DEFAULT_ID = "classic"

    fun normalizeId(themeId: String): String {
        val id = themeId.trim().lowercase()
        return if (id in knownIds()) id else DEFAULT_ID
    }

    fun colors(themeId: String): FtpColors = when (normalizeId(themeId)) {
        "anime" -> FtpColors.Anime
        "futuristic" -> FtpColors.Futuristic
        "vintage" -> FtpColors.Vintage
        "watercolor" -> FtpColors.Watercolor
        "noir" -> FtpColors.Noir
        else -> FtpColors.Classic
    }

    fun knownIds(): Set<String> = setOf(
        "classic",
        "anime",
        "futuristic",
        "vintage",
        "watercolor",
        "noir",
    )
}
