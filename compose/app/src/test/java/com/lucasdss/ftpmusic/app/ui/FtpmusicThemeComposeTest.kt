package com.lucasdss.ftpmusic.app.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FtpmusicThemeComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `classic theme exposes classic primary on Material and LocalFtpColors`() {
        var materialPrimary: Color? = null
        var localPrimary: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "classic") {
                CaptureColors { material, local ->
                    materialPrimary = material
                    localPrimary = local
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(FtpColors.Classic.primary, materialPrimary)
        assertEquals(FtpColors.Classic.primary, localPrimary)
    }

    @Test
    fun `futuristic theme changes primary from classic`() {
        var futuristicPrimary: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "futuristic") {
                CaptureColors { material, _ ->
                    futuristicPrimary = material
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(FtpColors.Futuristic.primary, futuristicPrimary)
        assertNotEquals(FtpColors.Classic.primary, futuristicPrimary)
    }

    @Test
    fun `noir theme uses near-white primary`() {
        var noirPrimary: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "noir") {
                CaptureColors { material, local ->
                    noirPrimary = material
                    assertEquals(local, material)
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(FtpColors.Noir.primary, noirPrimary)
    }

    @Test
    fun `noir Material onPrimary is dark for contrast`() {
        var onPrimary: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "noir") {
                onPrimary = MaterialTheme.colorScheme.onPrimary
            }
        }
        composeRule.waitForIdle()
        assertEquals(Color(0xFF101010), onPrimary)
    }

    @Test
    fun `live themeId flip recomposes Material and LocalFtpColors`() {
        var themeId by mutableStateOf("classic")
        var materialPrimary: Color? = null
        var localPrimary: Color? = null
        var surface: Color? = null
        var brandBg: Color? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = themeId) {
                CaptureColors { material, local ->
                    materialPrimary = material
                    localPrimary = local
                }
                surface = MaterialTheme.colorScheme.surface
                brandBg = LocalFtpColors.current.brandBg
            }
        }
        composeRule.waitForIdle()
        assertEquals(FtpColors.Classic.primary, materialPrimary)
        assertEquals(FtpColors.Classic.primary, localPrimary)
        assertEquals(FtpColors.Classic.surface, surface)
        assertEquals(FtpColors.Classic.brandBg, brandBg)

        themeId = "futuristic"
        composeRule.waitForIdle()
        assertEquals(FtpColors.Futuristic.primary, materialPrimary)
        assertEquals(FtpColors.Futuristic.primary, localPrimary)
        assertEquals(FtpColors.Futuristic.surface, surface)
        assertEquals(FtpColors.Futuristic.brandBg, brandBg)
    }
}

@Composable
private fun CaptureColors(onColors: (material: Color, local: Color) -> Unit) {
    onColors(MaterialTheme.colorScheme.primary, LocalFtpColors.current.primary)
}
