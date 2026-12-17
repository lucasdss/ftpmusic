package com.lucasdss.ftpmusic.app.data.cover

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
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
        assertEquals(0.55f, recipe.vignetteStrength, 0.001f)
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
    fun `v2 anime and futuristic washes are stronger`() {
        val anime = ThemeArtFilterRecipe.recipeFor("anime")!!
        val futuristic = ThemeArtFilterRecipe.recipeFor("futuristic")!!
        assertTrue(anime.washAlpha >= 0.15f)
        assertTrue(futuristic.washAlpha >= 0.15f)
        assertTrue(anime.secondaryWashAlpha > 0f)
        assertTrue(futuristic.neonVignette)
    }

    @Test
    fun `v2 vintage bumped slightly noir unchanged`() {
        val vintage = ThemeArtFilterRecipe.recipeFor("vintage")!!
        val noir = ThemeArtFilterRecipe.recipeFor("noir")!!
        assertTrue(vintage.vignetteStrength >= 0.48f)
        assertTrue(vintage.grainStrength >= 0.15f)
        assertEquals(0.55f, noir.vignetteStrength, 0.001f)
        assertEquals(0.08f, noir.grainStrength, 0.001f)
    }

    @Test
    fun `watercolor apply changes pixels vs source`() {
        val src = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.rgb(40, 180, 90))
        val before = src.getPixel(8, 8)
        val recipe = ThemeArtFilterRecipe.recipeFor("watercolor")!!
        assertTrue(recipe.bloomWash)
        assertTrue(recipe.washAlpha >= 0.15f)
        val out = ThemeArtFilterRecipe.apply(src, recipe)
        assertNotEquals(before, out.getPixel(8, 8))
        src.recycle()
        out.recycle()
    }

    @Test
    fun `algorithm version is 2`() {
        assertEquals(2, ThemeArtFilterRecipe.ALGORITHM_VERSION)
    }

    @Test
    fun `apply does not mutate source bitmap`() {
        val src = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.rgb(10, 200, 30))
        val before = src.getPixel(4, 4)
        val recipe = ThemeArtFilterRecipe.recipeFor("anime")!!
        val out = ThemeArtFilterRecipe.apply(src, recipe)
        assertEquals(before, src.getPixel(4, 4))
        assertTrue(out !== src)
        src.recycle()
        out.recycle()
    }

    @Test
    fun `futuristic apply keeps size and changes pixels`() {
        val src = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.rgb(220, 40, 40))
        val before = src.getPixel(12, 12)
        val recipe = ThemeArtFilterRecipe.recipeFor("futuristic")!!
        assertTrue(recipe.neonVignette)
        val out = ThemeArtFilterRecipe.apply(src, recipe)
        assertEquals(24, out.width)
        assertNotEquals(before, out.getPixel(12, 12))
        src.recycle()
        out.recycle()
    }
}
