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
import org.junit.Assert.assertEquals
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

    private val writtenFiles = mutableListOf<File>()

    @After
    fun tearDown() {
        writtenFiles.forEach { it.delete() }
        writtenFiles.clear()
        ServerConfigState.value = ServerConfig()
    }

    @Test
    fun `navidrome fixed cover ignores unrelated artist disk cache`() {
        ServerConfigState.value = ServerConfig("https://music.example", "user", "pass")
        val artistFile = writeCacheFile("artist|first artist")

        val model = resolveModel(
            fixedCoverKind = CollectionCoverKind.NAVIDROME,
            fixedCoverValue = "al-picked",
            primaryArtist = "First Artist",
            primaryAlbum = null,
        )

        assertPinnedNavidrome(model, "al-picked")
        assertFalse(
            "pinned album cover must not use the first-track artist cache file",
            model.contains(artistFile.absolutePath),
        )
    }

    @Test
    fun `navidrome fixed cover ignores unrelated artist and album disk cache`() {
        ServerConfigState.value = ServerConfig("https://music.example", "user", "pass")
        val artistFile = writeCacheFile("artist|first artist")
        val albumFile = writeCacheFile("first artist|first album")

        val model = resolveModel(
            fixedCoverKind = CollectionCoverKind.NAVIDROME,
            fixedCoverValue = "al-picked",
            primaryArtist = "First Artist",
            primaryAlbum = "First Album",
        )

        assertPinnedNavidrome(model, "al-picked")
        assertFalse(
            "Home mix cards pass both names; pinned cover must ignore artist cache",
            model.contains(artistFile.absolutePath),
        )
        assertFalse(
            "Home mix cards pass both names; pinned cover must ignore album cache",
            model.contains(albumFile.absolutePath),
        )
    }

    @Test
    fun `navidrome fixed cover uses navidrome disk cache for the pinned id`() {
        ServerConfigState.value = ServerConfig("https://music.example", "user", "pass")
        val artistFile = writeCacheFile("artist|first artist")
        val navFile = writeNavidromeCacheFile("al-picked")

        val model = resolveModel(
            fixedCoverKind = CollectionCoverKind.NAVIDROME,
            fixedCoverValue = "al-picked",
            primaryArtist = "First Artist",
            primaryAlbum = "First Album",
        )

        assertTrue(
            "pinned cover should use the navidrome disk file for that id",
            model.contains(navFile.absolutePath),
        )
        assertFalse(model.contains(artistFile.absolutePath))
    }

    @Test
    fun `derived cover still uses artist disk cache fallback`() {
        ServerConfigState.value = ServerConfig("https://music.example", "user", "pass")
        val artistFile = writeCacheFile("artist|first artist")

        val model = resolveModel(
            fixedCoverKind = CollectionCoverKind.DERIVED,
            fixedCoverValue = null,
            primaryArtist = "First Artist",
            primaryAlbum = null,
            skipDerived = false,
        )

        assertEquals("file://${artistFile.absolutePath}", model)
    }

    private fun resolveModel(
        fixedCoverKind: String?,
        fixedCoverValue: String?,
        primaryArtist: String?,
        primaryAlbum: String?,
        skipDerived: Boolean = true,
    ): String {
        var result: ResolvedCover? = null
        composeRule.setContent {
            result = rememberResolvedCollectionCover(
                name = "Rock Mix",
                fixedCoverKind = fixedCoverKind,
                fixedCoverValue = fixedCoverValue,
                derivedCoverArtIds = listOf("ca-first"),
                primaryArtist = primaryArtist,
                primaryAlbum = primaryAlbum,
                skipDerived = skipDerived,
            )
        }
        composeRule.waitForIdle()
        val model = result?.imageModel?.toString()
        assertNotNull(model)
        return model!!
    }

    private fun writeCacheFile(cacheKey: String): File = writeNamedCacheFile("${cacheKey.lowercase().hashCode()}.jpg")

    private fun writeNavidromeCacheFile(coverArtId: String): File =
        writeNamedCacheFile("navidrome|${coverArtId.hashCode()}.jpg")

    private fun writeNamedCacheFile(fileName: String): File {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val service = CoverArtFallbackService.getInstance(context)
        val file = File(service.cacheDir, fileName)
        file.parentFile?.mkdirs()
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
            compress(Bitmap.CompressFormat.PNG, 100, file.outputStream())
            recycle()
        }
        assertTrue(file.exists())
        assertTrue("decoy cache file must be non-empty", file.length() > 0L)
        writtenFiles += file
        return file
    }

    private fun assertPinnedNavidrome(model: String, coverArtId: String) {
        assertTrue(
            "pinned album cover must resolve the selected coverArtId",
            model.contains(coverArtId) || model.contains("navidrome|${coverArtId.hashCode()}"),
        )
    }
}
