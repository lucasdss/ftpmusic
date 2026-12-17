package com.lucasdss.ftpmusic.app.data.cover

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import kotlin.math.min
import kotlin.random.Random

/**
 * Deterministic per-theme bitmap recipes for in-app album/artist art.
 * Bump [ALGORITHM_VERSION] when matrix/vignette/grain change so disk keys rotate.
 */
object ThemeArtFilterRecipe {
    const val ALGORITHM_VERSION = 1

    data class Recipe(
        val themeId: String,
        /** Android 4×5 color matrix (20 floats). */
        val colorMatrix: FloatArray,
        /** 0f = none, 1f = heavy edge darkening. */
        val vignetteStrength: Float,
        /** 0f = none, ~0.12f = visible film grain. */
        val grainStrength: Float,
        /** Optional wash color ARGB; alpha in [washAlpha]. */
        val washColor: Int = Color.TRANSPARENT,
        val washAlpha: Float = 0f,
    ) {
        init {
            require(colorMatrix.size == 20) { "ColorMatrix needs 20 floats" }
        }
    }

    fun recipeFor(themeId: String): Recipe? {
        val id = ThemeCatalog.normalizeId(themeId)
        if (id == ThemeCatalog.DEFAULT_ID) return null
        return when (id) {
            "anime" -> Recipe(
                themeId = id,
                colorMatrix = saturationContrast(sat = 1.18f, contrast = 1.06f),
                vignetteStrength = 0.18f,
                grainStrength = 0.04f,
                washColor = 0xFFE040C0.toInt(),
                washAlpha = 0.08f,
            )
            "futuristic" -> Recipe(
                themeId = id,
                colorMatrix = coolCast(sat = 1.1f, contrast = 1.08f),
                vignetteStrength = 0.35f,
                grainStrength = 0.03f,
                washColor = 0xFF00E5FF.toInt(),
                washAlpha = 0.10f,
            )
            "vintage" -> Recipe(
                themeId = id,
                colorMatrix = sepiaWarm(),
                vignetteStrength = 0.42f,
                grainStrength = 0.12f,
            )
            "watercolor" -> Recipe(
                themeId = id,
                colorMatrix = saturationContrast(sat = 0.88f, contrast = 0.96f),
                vignetteStrength = 0.22f,
                grainStrength = 0.10f,
                washColor = 0xFF7EB8C8.toInt(),
                washAlpha = 0.10f,
            )
            "noir" -> Recipe(
                themeId = id,
                colorMatrix = saturationContrast(sat = 0f, contrast = 1.22f),
                vignetteStrength = 0.55f,
                grainStrength = 0.08f,
            )
            else -> null
        }
    }

    /** Apply [recipe] on a copy; never mutates [source]. */
    fun apply(source: Bitmap, recipe: Recipe): Bitmap {
        val w = source.width.coerceAtLeast(1)
        val h = source.height.coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(recipe.colorMatrix))
        canvas.drawBitmap(source, 0f, 0f, paint)
        paint.colorFilter = null

        if (recipe.washAlpha > 0.001f && recipe.washColor != Color.TRANSPARENT) {
            paint.color = recipe.washColor
            paint.alpha = (recipe.washAlpha.coerceIn(0f, 1f) * 255f).toInt()
            paint.style = Paint.Style.FILL
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.alpha = 255
        }

        if (recipe.vignetteStrength > 0.001f) {
            val cx = w / 2f
            val cy = h / 2f
            val radius = min(w, h) * 0.72f
            val edgeAlpha = (recipe.vignetteStrength.coerceIn(0f, 1f) * 200f).toInt()
            paint.shader = RadialGradient(
                cx,
                cy,
                radius,
                intArrayOf(Color.TRANSPARENT, Color.argb(edgeAlpha, 0, 0, 0)),
                floatArrayOf(0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null
        }

        if (recipe.grainStrength > 0.001f) {
            drawGrain(canvas, w, h, recipe.grainStrength, seed = recipe.themeId.hashCode() xor w xor h)
        }

        return out
    }

    fun sizeBucket(sizePx: Int): Int = when {
        sizePx <= 128 -> 128
        sizePx <= 256 -> 256
        sizePx <= 512 -> 512
        else -> 1024
    }

    private fun drawGrain(canvas: Canvas, w: Int, h: Int, strength: Float, seed: Int) {
        val paint = Paint()
        val rnd = Random(seed)
        val alpha = (strength.coerceIn(0f, 1f) * 48f).toInt().coerceAtLeast(1)
        val step = (min(w, h) / 64).coerceAtLeast(2)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val v = rnd.nextInt(256)
                paint.color = Color.argb(alpha, v, v, v)
                canvas.drawRect(
                    x.toFloat(),
                    y.toFloat(),
                    (x + step).toFloat().coerceAtMost(w.toFloat()),
                    (y + step).toFloat().coerceAtMost(h.toFloat()),
                    paint,
                )
                x += step
            }
            y += step
        }
    }

    private fun saturationContrast(sat: Float, contrast: Float): FloatArray {
        val cm = ColorMatrix()
        cm.setSaturation(sat)
        val scale = contrast
        val translate = (1f - scale) * 128f
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                scale, 0f, 0f, 0f, translate,
                0f, scale, 0f, 0f, translate,
                0f, 0f, scale, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        cm.postConcat(contrastMatrix)
        return cm.array.copyOf()
    }

    private fun coolCast(sat: Float, contrast: Float): FloatArray {
        val base = saturationContrast(sat, contrast)
        val cm = ColorMatrix(base)
        // Push cyan/magenta: boost B and G slightly, nudge R down.
        cm.postConcat(
            ColorMatrix(
                floatArrayOf(
                    0.92f, 0f, 0.05f, 0f, 0f,
                    0f, 1.02f, 0.04f, 0f, 0f,
                    0.02f, 0.04f, 1.12f, 0f, 8f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
        return cm.array.copyOf()
    }

    private fun sepiaWarm(): FloatArray {
        // Classic sepia + slight warmth.
        return floatArrayOf(
            0.393f, 0.769f, 0.189f, 0f, 12f,
            0.349f, 0.686f, 0.168f, 0f, 6f,
            0.272f, 0.534f, 0.131f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
    }
}
