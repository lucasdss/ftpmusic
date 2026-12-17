package com.lucasdss.ftpmusic.app.data.cover

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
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
class ThemeArtFilterRecipeTest {

    @Test
    fun `classic returns null recipe`() {
        assertNull(ThemeArtFilterRecipe.recipeFor("classic"))
        assertNull(ThemeArtFilterRecipe.recipeFor(""))
        assertNull(ThemeArtFilterRecipe.recipeFor("unknown-pack"))
    }

    @Test
    fun `known themes expose recipes`() {
        for (id in listOf("anime", "futuristic", "vintage", "watercolor", "noir")) {
            val recipe = ThemeArtFilterRecipe.recipeFor(id)
            assertNotNull(id, recipe)
            assertEquals(20, recipe!!.colorMatrix.size)
        }
    }

    @Test
    fun `size buckets`() {
        assertEquals(128, ThemeArtFilterRecipe.sizeBucket(64))
        assertEquals(128, ThemeArtFilterRecipe.sizeBucket(128))
        assertEquals(256, ThemeArtFilterRecipe.sizeBucket(200))
        assertEquals(512, ThemeArtFilterRecipe.sizeBucket(400))
        assertEquals(1024, ThemeArtFilterRecipe.sizeBucket(900))
    }

    @Test
    fun `noir apply desaturates without changing size`() {
        val src = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.rgb(200, 40, 40))
        val recipe = ThemeArtFilterRecipe.recipeFor("noir")!!
        val out = ThemeArtFilterRecipe.apply(src, recipe)
        assertEquals(32, out.width)
        assertEquals(32, out.height)
        val px = out.getPixel(16, 16)
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        // Near-greyscale after noir recipe.
        assertTrue(kotlin.math.abs(r - g) < 40)
        assertTrue(kotlin.math.abs(g - b) < 40)
        src.recycle()
        out.recycle()
    }

    @Test
    fun `cache key components stay stable`() {
        assertEquals(1, ThemeArtFilterRecipe.ALGORITHM_VERSION)
    }
}
