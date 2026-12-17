package com.lucasdss.ftpmusic.app.ui.art

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtCache
import com.lucasdss.ftpmusic.app.ui.FtpmusicTheme
import com.lucasdss.ftpmusic.app.ui.LocalThemedCoverArtEnabled
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RememberThemedCoverModelTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `disabled returns original source`() {
        var result: String? = "unset"
        composeRule.setContent {
            FtpmusicTheme(themeId = "noir", themedCoverArt = false) {
                result = rememberThemedCoverModel(
                    sourceUrl = "file:///cache/covers/demo.jpg",
                    sizePx = 256,
                    artKey = "nav|demo",
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("file:///cache/covers/demo.jpg", result)
    }

    @Test
    fun `classic theme is no-op even when enabled`() {
        var result: String? = "unset"
        composeRule.setContent {
            FtpmusicTheme(themeId = "classic", themedCoverArt = true) {
                result = rememberThemedCoverModel(
                    sourceUrl = "file:///cache/covers/demo.jpg",
                    sizePx = 256,
                    artKey = "nav|demo",
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("file:///cache/covers/demo.jpg", result)
    }

    @Test
    fun `enabled with cache hit returns themed path`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = ThemedCoverArtCache(context)
        val src = writeTempJpeg(context)
        val artKey = "nav|compose-hit"
        val themed = runBlocking(Dispatchers.IO) {
            cache.ensureThemed("noir", artKey, src.absolutePath, 256)
        }
        assertNotNull(themed)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        var result: String? = null
        var localEnabled: Boolean? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "noir", themedCoverArt = true) {
                localEnabled = LocalThemedCoverArtEnabled.current
                result = rememberThemedCoverModel(
                    sourceUrl = src.absolutePath,
                    sizePx = 256,
                    artKey = artKey,
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(true, localEnabled)
        assertEquals(themed, result)
        assertNotEquals(src.absolutePath, result)
        assertTrue(result!!.contains("covers_themed"))
    }

    @Test
    fun `toggle off keeps original when no themed file`() {
        var enabled by mutableStateOf(true)
        var result: String? = null
        composeRule.setContent {
            FtpmusicTheme(themeId = "noir", themedCoverArt = enabled) {
                result = rememberThemedCoverModel(
                    sourceUrl = "file:///cache/covers/demo.jpg",
                    sizePx = 256,
                    artKey = "nav|toggle",
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("file:///cache/covers/demo.jpg", result)

        enabled = false
        composeRule.waitForIdle()
        assertEquals("file:///cache/covers/demo.jpg", result)
    }

    private fun writeTempJpeg(context: android.content.Context): File {
        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(30, 180, 90))
        val file = File(context.cacheDir, "compose-src-${System.nanoTime()}.jpg")
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()
        return file
    }
}
