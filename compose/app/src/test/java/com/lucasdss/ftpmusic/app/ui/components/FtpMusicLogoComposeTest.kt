package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.FtpmusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FtpMusicLogoComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `logo announces FTP Music under classic theme`() {
        composeRule.setContent {
            FtpmusicTheme(themeId = "classic") {
                FtpMusicLogo(modifier = Modifier.size(48.dp))
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("FTP Music").assertIsDisplayed()
    }

    @Test
    fun `logo announces under noir`() {
        composeRule.setContent {
            FtpmusicTheme(themeId = "noir") {
                FtpMusicLogo(modifier = Modifier.size(48.dp))
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("FTP Music").assertIsDisplayed()
    }

    @Test
    fun `logo announces under futuristic`() {
        composeRule.setContent {
            FtpmusicTheme(themeId = "futuristic") {
                FtpMusicLogo(modifier = Modifier.size(48.dp))
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("FTP Music").assertIsDisplayed()
    }

    @Test
    fun `app header logo is decorative beside title`() {
        composeRule.setContent {
            FtpmusicTheme(themeId = "futuristic") {
                AppHeader()
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_header_logo").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("FTP Music").assertDoesNotExist()
    }

    @Test
    fun `standalone splash-style logo announces FTP Music`() {
        // NavHost splash uses default CD (no adjacent title).
        composeRule.setContent {
            FtpmusicTheme(themeId = "vintage") {
                FtpMusicLogo(modifier = Modifier.size(120.dp))
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("FTP Music").assertIsDisplayed()
    }
}
