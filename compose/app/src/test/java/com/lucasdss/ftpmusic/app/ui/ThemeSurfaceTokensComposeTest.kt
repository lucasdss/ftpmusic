package com.lucasdss.ftpmusic.app.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import com.lucasdss.ftpmusic.app.ui.art.artBackdropFallback
import com.lucasdss.ftpmusic.app.ui.player.queueTrackRowIdleBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThemeSurfaceTokensComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `queue idle and art backdrop follow Classic then Noir`() {
        var themeId by mutableStateOf("classic")
        var idle: Color? = null
        var backdrop: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = themeId) {
                idle = queueTrackRowIdleBackground()
                backdrop = artBackdropFallback
            }
        }
        composeRule.waitForIdle()
        assertEquals(FtpColors.Classic.surfaceElevated, idle)
        assertEquals(FtpColors.Classic.background, backdrop)

        themeId = "noir"
        composeRule.waitForIdle()
        assertEquals(FtpColors.Noir.surfaceElevated, idle)
        assertEquals(FtpColors.Noir.background, backdrop)
        assertNotEquals(FtpColors.Classic.surfaceElevated, FtpColors.Noir.surfaceElevated)
        assertNotEquals(FtpColors.Classic.background, FtpColors.Noir.background)
    }

    @Test
    fun `queue idle and art backdrop follow Vintage then Watercolor`() {
        var themeId by mutableStateOf("vintage")
        var idle: Color? = null
        var backdrop: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = themeId) {
                idle = queueTrackRowIdleBackground()
                backdrop = artBackdropFallback
            }
        }
        composeRule.waitForIdle()
        assertEquals(FtpColors.Vintage.surfaceElevated, idle)
        assertEquals(FtpColors.Vintage.background, backdrop)

        themeId = "watercolor"
        composeRule.waitForIdle()
        assertEquals(FtpColors.Watercolor.surfaceElevated, idle)
        assertEquals(FtpColors.Watercolor.background, backdrop)
        assertNotEquals(FtpColors.Vintage.surfaceElevated, FtpColors.Watercolor.surfaceElevated)
        assertNotEquals(FtpColors.Vintage.background, FtpColors.Watercolor.background)
    }
}
