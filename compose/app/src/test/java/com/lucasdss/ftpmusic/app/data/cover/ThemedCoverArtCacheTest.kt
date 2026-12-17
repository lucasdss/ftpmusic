package com.lucasdss.ftpmusic.app.data.cover

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemedCoverArtCacheTest {

    @Test
    fun `classic theme ensure returns null`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val src = writeTempJpeg()
        assertNull(cache.ensureThemed("classic", "album|x", src.absolutePath, 256))
    }

    @Test
    fun `noir ensure writes themed file under covers_themed only`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val src = writeTempJpeg()
        val path = cache.ensureThemed("noir", "album|demo", src.absolutePath, 256)
        assertNotNull(path)
        val file = File(path!!)
        assertTrue(file.exists())
        assertTrue(file.length() > 0L)
        assertTrue(file.absolutePath.contains("covers_themed"))
        assertFalse(file.absolutePath.contains("${File.separator}covers${File.separator}"))
        // Authentic source untouched.
        assertTrue(src.exists())
        assertTrue(src.length() > 0L)

        val again = cache.existingPath("noir", "album|demo", ThemeArtFilterRecipe.sizeBucket(256))
        assertNotNull(again)
        cache.clearCache()
        assertNull(cache.existingPath("noir", "album|demo", ThemeArtFilterRecipe.sizeBucket(256)))
        assertFalse(file.exists())
    }

    @Test
    fun `missing source returns null`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val missing = File(context().cacheDir, "no-such-${System.nanoTime()}.jpg")
        assertNull(cache.ensureThemed("noir", "album|missing", missing.absolutePath, 256))
        assertNull(cache.existingPath("noir", "album|missing", 256))
    }

    @Test
    fun `empty source file returns null`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val empty = File(context().cacheDir, "empty-${System.nanoTime()}.jpg")
        empty.writeBytes(ByteArray(0))
        assertNull(cache.ensureThemed("anime", "album|empty", empty.absolutePath, 256))
    }

    @Test
    fun `corrupt non-image bytes return null`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val junk = File(context().cacheDir, "junk-${System.nanoTime()}.jpg")
        junk.writeText("not-a-jpeg")
        assertNull(cache.ensureThemed("watercolor", "album|junk", junk.absolutePath, 256))
    }

    @Test
    fun `invalidatePath drops index so existingPath misses`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val src = writeTempJpeg()
        val path = cache.ensureThemed("anime", "album|inv", src.absolutePath, 256)
        assertNotNull(path)
        assertNotNull(cache.existingPath("anime", "album|inv", 256))

        cache.invalidatePath(path)
        assertFalse(File(path!!).exists())
        assertNull(cache.existingPath("anime", "album|inv", 256))
    }

    @Test
    fun `invalidatePath accepts file uri prefix`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val src = writeTempJpeg()
        val path = cache.ensureThemed("vintage", "album|uri", src.absolutePath, 256)
        assertNotNull(path)
        cache.invalidatePath("file://$path")
        assertNull(cache.existingPath("vintage", "album|uri", 256))
    }

    @Test
    fun `stable art key survives source path churn`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val srcA = writeTempJpeg()
        val srcB = writeTempJpeg()
        val artKey = "nav|stable-1"
        val first = cache.ensureThemed("futuristic", artKey, srcA.absolutePath, 256)
        assertNotNull(first)
        val hit = cache.existingPath("futuristic", artKey, 256)
        assertNotNull(hit)
        assertTrue(File(hit!!).exists())
        val again = cache.ensureThemed("futuristic", artKey, srcB.absolutePath, 256)
        assertNotNull(again)
        assertEquals(File(first!!).absolutePath, File(again!!).absolutePath)
    }

    @Test
    fun `different themes write different files`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val src = writeTempJpeg()
        val noir = cache.ensureThemed("noir", "album|multi", src.absolutePath, 256)
        val anime = cache.ensureThemed("anime", "album|multi", src.absolutePath, 256)
        assertNotNull(noir)
        assertNotNull(anime)
        assertNotEquals(noir, anime)
        assertTrue(File(noir!!).exists())
        assertTrue(File(anime!!).exists())
    }

    @Test
    fun `different size buckets write different files`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val src = writeTempJpeg(size = 512)
        val small = cache.ensureThemed("noir", "album|bucket", src.absolutePath, 100)
        val large = cache.ensureThemed("noir", "album|bucket", src.absolutePath, 400)
        assertNotNull(small)
        assertNotNull(large)
        assertNotEquals(small, large)
        assertEquals(128, ThemeArtFilterRecipe.sizeBucket(100))
        assertEquals(512, ThemeArtFilterRecipe.sizeBucket(400))
    }

    @Test
    fun `bumpVersion increments observeVersion`() {
        val cache = newCache()
        val key = cache.cacheKey("noir", "album|ver", 256)
        val before = cache.observeVersion(key)
        cache.bumpVersion(key)
        assertEquals(before + 1, cache.observeVersion(key))
    }

    @Test
    fun `algorithm version is part of cache key`() {
        val cache = newCache()
        val key = cache.cacheKey("noir", "album|x", 256)
        assertTrue(key.startsWith("v${ThemeArtFilterRecipe.ALGORITHM_VERSION}|"))
        assertTrue(key.contains("|noir|256|album|x"))
    }

    @Test
    fun `File source type works`() = runBlocking(Dispatchers.IO) {
        val cache = newCache()
        val src = writeTempJpeg()
        val path = cache.ensureThemed("noir", "album|fileobj", src, 256)
        assertNotNull(path)
        assertTrue(File(path!!).exists())
    }

    private fun context(): android.content.Context =
        ApplicationProvider.getApplicationContext()

    private fun newCache(): ThemedCoverArtCache = ThemedCoverArtCache(context())

    private fun writeTempJpeg(size: Int = 48): File {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(30, 180, 90))
        val file = File(context().cacheDir, "themed-src-${System.nanoTime()}.jpg")
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()
        return file
    }
}
