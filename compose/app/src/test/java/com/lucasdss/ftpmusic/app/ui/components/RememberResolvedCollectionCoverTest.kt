package com.lucasdss.ftpmusic.app.ui.components

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverKind
import com.lucasdss.ftpmusic.app.data.cover.ResolvedCover
import com.lucasdss.ftpmusic.app.di.ServerConfig
import com.lucasdss.ftpmusic.app.di.ServerConfigState
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp")
class RememberResolvedCollectionCoverTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        ServerConfigState.value = ServerConfig()
    }

    @Test
    fun `navidrome fixed cover ignores unrelated artist disk cache`() {
        ServerConfigState.value = ServerConfig("https://music.example", "user", "pass")
        val context = ApplicationProvider.getApplicationContext<Application>()
        val service = CoverArtFallbackService.getInstance(context)
        val artistFile = File(service.cacheDir, "${"artist|first artist".hashCode()}.jpg")
        artistFile.parentFile?.mkdirs()
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
            compress(Bitmap.CompressFormat.PNG, 100, artistFile.outputStream())
            recycle()
        }

        var result: ResolvedCover? = null
        composeRule.setContent {
            result = rememberResolvedCollectionCover(
                name = "Rock Mix",
                fixedCoverKind = CollectionCoverKind.NAVIDROME,
                fixedCoverValue = "al-picked",
                derivedCoverArtIds = listOf("ca-first"),
                primaryArtist = "First Artist",
                primaryAlbum = null,
            )
        }
        composeRule.waitForIdle()

        val model = result?.imageModel?.toString()
        assertNotNull(model)
        assertFalse(
            "pinned album cover must not use the first-track artist cache file",
            model!!.contains(artistFile.absolutePath),
        )
        assertTrue(
            "pinned album cover must resolve the selected coverArtId",
            model.contains("al-picked") || model.contains("navidrome|${"al-picked".hashCode()}"),
        )
    }
}
