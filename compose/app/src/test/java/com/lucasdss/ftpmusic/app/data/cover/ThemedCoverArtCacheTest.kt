package com.lucasdss.ftpmusic.app.data.cover

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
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
    fun `classic theme ensure returns null`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = ThemedCoverArtCache(context)
        val src = writeTempJpeg(context)
        assertNull(cache.ensureThemed("classic", "album|x", src.absolutePath, 256))
    }

    @Test
    fun `noir ensure writes themed file`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = ThemedCoverArtCache(context)
        val src = writeTempJpeg(context)
        val path = cache.ensureThemed("noir", "album|demo", src.absolutePath, 256)
        assertNotNull(path)
        assertTrue(File(path!!).exists())
        assertTrue(File(path).length() > 0L)
        // Second call hits disk.
        val again = cache.existingPath("noir", "album|demo", ThemeArtFilterRecipe.sizeBucket(256))
        assertNotNull(again)
        cache.clearCache()
        assertNull(cache.existingPath("noir", "album|demo", ThemeArtFilterRecipe.sizeBucket(256)))
    }

    private fun writeTempJpeg(context: android.content.Context): File {
        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(30, 180, 90))
        val file = File(context.cacheDir, "themed-src-${System.nanoTime()}.jpg")
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()
        return file
    }
}
