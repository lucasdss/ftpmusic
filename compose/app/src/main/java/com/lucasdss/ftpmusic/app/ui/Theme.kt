package com.lucasdss.ftpmusic.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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

/** Dark text on light fills (e.g. Noir near-white primary); else white. */
internal fun onAccentFor(fill: Color): Color =
    if (fill.luminance() > 0.4f) Color(0xFF101010) else Color.White

@Composable
fun FtpmusicTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    themeId: String = ThemeCatalog.DEFAULT_ID,
    typographyPrefs: TypographyPrefs = TypographyPrefs.DEFAULT,
    listChromePrefs: ListChromePrefs = ListChromePrefs.DEFAULT,
    playerChromePrefs: PlayerChromePrefs = PlayerChromePrefs.DEFAULT,
    content: @Composable () -> Unit,
) {
    val colors = remember(themeId) { ThemeCatalog.colors(themeId) }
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
