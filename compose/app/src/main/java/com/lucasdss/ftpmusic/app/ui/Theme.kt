package com.lucasdss.ftpmusic.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.lucasdss.ftpmusic.app.ui.art.CoverScheme
import com.lucasdss.ftpmusic.app.ui.theme.ProvideReduceMotion

/**
 * Design system color tokens (Classic theme literals).
 * Prefer [LocalFtpColors] / [ftpColors] for theme-aware chrome (ADR-0194).
 * Top-level vals remain Classic for tests and non-composable defaults.
 */

// ── Brand colors (Classic) ───────────────────────────────────────
val BrandTeal = FtpColors.Classic.primary
val BrandPurple = FtpColors.Classic.secondary
val BrandBg = FtpColors.Classic.brandBg

// ── Surface colors (Classic) ─────────────────────────────────────
val Background = FtpColors.Classic.background
val Surface = FtpColors.Classic.surface
val Surface2 = FtpColors.Classic.surface2
val SurfaceElevated = FtpColors.Classic.surfaceElevated
val SurfaceChip = FtpColors.Classic.surfaceChip
val SurfaceChipIdle = FtpColors.Classic.surfaceChipIdle
val NavUnselected = FtpColors.Classic.navUnselected

// ── Text colors (Classic) ────────────────────────────────────────
val Foreground = FtpColors.Classic.foreground
val Muted = FtpColors.Classic.muted
val Dimmed = FtpColors.Classic.dimmed

// ── Semantic colors (shared across themes) ───────────────────────
val OfflineYellow = Color(0xFFFFC800)
val DestructiveRed = Color(0xFFE84040)
val StatusWarn = Color(0xFFFFB74D)
val StatusOk = Color(0xFF66BB6A)
/** @deprecated Prefer [ftpColors].castActive — Classic-only. */
val CastActive = BrandTeal
val CastIdle = Dimmed

/** Theme-aware colors; call from @Composable chrome. */
val ftpColors: FtpColors
    @Composable
    @ReadOnlyComposable
    get() = LocalFtpColors.current

/**
 * Ink on accent fills (Material onPrimary / onSecondary). Prefers white when it
 * clears WCAG AA (4.5:1); else near-dark `#101010`; else black for mid-luminance
 * accents (Classic purple secondary) where both lighter inks fail (ADR-0194).
 */
internal fun onAccentFor(fill: Color): Color {
    val light = Color.White
    val dark = Color(0xFF101010)
    val black = Color.Black
    if (CoverScheme.contrastRatio(light, fill) >= 4.5f) return light
    if (CoverScheme.contrastRatio(dark, fill) >= 4.5f) return dark
    return black
}

@Composable
fun FtpmusicTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    themeId: String = ThemeCatalog.DEFAULT_ID,
    typographyPrefs: TypographyPrefs = TypographyPrefs.DEFAULT,
    listChromePrefs: ListChromePrefs = ListChromePrefs.DEFAULT,
    playerChromePrefs: PlayerChromePrefs = PlayerChromePrefs.DEFAULT,
    /** Hoisted Appearance → Style album/artist art toggle (default off). */
    themedCoverArt: Boolean = false,
    content: @Composable () -> Unit,
) {
    val resolvedThemeId = remember(themeId) { ThemeCatalog.normalizeId(themeId) }
    val colors = remember(resolvedThemeId) { ThemeCatalog.colors(resolvedThemeId) }
    val colorScheme = remember(colors) {
        darkColorScheme(
            primary = colors.primary,
            secondary = colors.secondary,
            background = colors.background,
            surface = colors.surface,
            onPrimary = onAccentFor(colors.primary),
            onSecondary = onAccentFor(colors.secondary),
            onBackground = colors.foreground,
            onSurface = colors.foreground,
        )
    }
    CompositionLocalProvider(
        LocalFtpColors provides colors,
        LocalThemeId provides resolvedThemeId,
        LocalThemedCoverArtEnabled provides themedCoverArt,
        LocalTypographyPrefs provides typographyPrefs,
        LocalListChromePrefs provides listChromePrefs,
        LocalPlayerChromePrefs provides playerChromePrefs,
    ) {
        val typography = ftpTypography()
        ProvideReduceMotion {
            MaterialTheme(
                colorScheme = colorScheme,
                typography = typography,
                content = content,
            )
        }
    }
}
