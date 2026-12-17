package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController

/**
 * Monochrome EQ preset pictograms. Tint via [androidx.compose.material3.Icon]
 * so Classic/Noir (and other FTP palettes) recolor without per-theme bitmaps.
 */
object EqualizerPresetIcons {
    private val stroke = SolidColor(Color.Black)
    private const val strokeWidth = 1.75f

    val Flat: ImageVector by lazy {
        eqStrokeIcon("EqFlat") {
            moveTo(4f, 12f)
            horizontalLineTo(20f)
        }
    }

    val BassBoost: ImageVector by lazy {
        eqStrokeIcon("EqBassBoost") {
            moveTo(3f, 14f)
            curveTo(5f, 14f, 5f, 8f, 8f, 8f)
            curveTo(11f, 8f, 11f, 18f, 14f, 18f)
            curveTo(17f, 18f, 17f, 10f, 21f, 10f)
        }
    }

    val TrebleBoost: ImageVector by lazy {
        eqStrokeIcon("EqTrebleBoost") {
            moveTo(4f, 16f)
            lineTo(8f, 8f)
            lineTo(12f, 14f)
            lineTo(16f, 6f)
            lineTo(20f, 12f)
            moveTo(18f, 4f)
            lineTo(18f, 7f)
            moveTo(16.5f, 5.5f)
            lineTo(19.5f, 5.5f)
        }
    }

    val Vocal: ImageVector by lazy {
        eqStrokeIcon("EqVocal") {
            moveTo(12f, 3f)
            curveTo(10.3f, 3f, 9f, 4.3f, 9f, 6f)
            verticalLineTo(11f)
            curveTo(9f, 12.7f, 10.3f, 14f, 12f, 14f)
            curveTo(13.7f, 14f, 15f, 12.7f, 15f, 11f)
            verticalLineTo(6f)
            curveTo(15f, 4.3f, 13.7f, 3f, 12f, 3f)
            close()
            moveTo(7f, 11f)
            curveTo(7f, 14.3f, 9.2f, 17f, 12f, 17f)
            curveTo(14.8f, 17f, 17f, 14.3f, 17f, 11f)
            moveTo(12f, 17f)
            verticalLineTo(21f)
            moveTo(9f, 21f)
            horizontalLineTo(15f)
        }
    }

    val Pop: ImageVector by lazy {
        eqStrokeIcon("EqPop") {
            moveTo(10f, 5f)
            verticalLineTo(15.5f)
            curveTo(10f, 16.9f, 8.9f, 18f, 7.5f, 18f)
            curveTo(6.1f, 18f, 5f, 16.9f, 5f, 15.5f)
            curveTo(5f, 14.1f, 6.1f, 13f, 7.5f, 13f)
            curveTo(8.1f, 13f, 8.6f, 13.2f, 9f, 13.5f)
            verticalLineTo(5f)
            lineTo(18f, 3f)
            verticalLineTo(13.5f)
            curveTo(18f, 14.9f, 16.9f, 16f, 15.5f, 16f)
            curveTo(14.1f, 16f, 13f, 14.9f, 13f, 13.5f)
            curveTo(13f, 12.1f, 14.1f, 11f, 15.5f, 11f)
            curveTo(16.1f, 11f, 16.6f, 11.2f, 17f, 11.5f)
            verticalLineTo(3f)
            close()
        }
    }

    val Rock: ImageVector by lazy {
        eqStrokeIcon("EqRock") {
            moveTo(13f, 2f)
            lineTo(6f, 13f)
            horizontalLineTo(11f)
            lineTo(10f, 22f)
            lineTo(18f, 10f)
            horizontalLineTo(13f)
            close()
        }
    }

    val Jazz: ImageVector by lazy {
        eqStrokeIcon("EqJazz") {
            moveTo(5f, 8f)
            horizontalLineTo(19f)
            moveTo(8f, 8f)
            curveTo(8f, 8f, 7f, 14f, 10f, 17f)
            curveTo(12f, 19f, 16f, 18f, 18f, 15f)
            moveTo(10f, 17f)
            curveTo(9f, 19f, 8f, 20f, 7f, 21f)
        }
    }

    val Classical: ImageVector by lazy {
        eqStrokeIcon("EqClassical") {
            moveTo(12f, 21f)
            curveTo(10f, 21f, 9f, 19.5f, 9f, 18f)
            curveTo(9f, 16.5f, 10.2f, 15.5f, 12f, 15f)
            curveTo(14.5f, 14.3f, 16f, 12.5f, 16f, 10.5f)
            curveTo(16f, 8f, 14f, 6.5f, 12f, 6.5f)
            curveTo(10f, 6.5f, 8.5f, 7.8f, 8.5f, 9.5f)
            moveTo(12f, 6.5f)
            verticalLineTo(3f)
            moveTo(12f, 15f)
            verticalLineTo(21f)
        }
    }

    val Dance: ImageVector by lazy {
        eqStrokeIcon("EqDance") {
            moveTo(5f, 18f)
            verticalLineTo(10f)
            moveTo(9f, 18f)
            verticalLineTo(6f)
            moveTo(13f, 18f)
            verticalLineTo(12f)
            moveTo(17f, 18f)
            verticalLineTo(4f)
            moveTo(21f, 18f)
            verticalLineTo(9f)
        }
    }

    val HipHop: ImageVector by lazy {
        eqStrokeIcon("EqHipHop") {
            moveTo(5f, 13f)
            verticalLineTo(16f)
            curveTo(5f, 17.1f, 5.9f, 18f, 7f, 18f)
            horizontalLineTo(8f)
            verticalLineTo(13f)
            horizontalLineTo(5f)
            close()
            moveTo(19f, 13f)
            verticalLineTo(16f)
            curveTo(19f, 17.1f, 18.1f, 18f, 17f, 18f)
            horizontalLineTo(16f)
            verticalLineTo(13f)
            horizontalLineTo(19f)
            close()
            moveTo(5f, 13f)
            curveTo(5f, 8.6f, 8.1f, 5f, 12f, 5f)
            curveTo(15.9f, 5f, 19f, 8.6f, 19f, 13f)
        }
    }

    val Electronic: ImageVector by lazy {
        eqStrokeIcon("EqElectronic") {
            moveTo(3f, 12f)
            horizontalLineTo(7f)
            lineTo(9f, 7f)
            lineTo(12f, 17f)
            lineTo(15f, 9f)
            lineTo(17f, 12f)
            horizontalLineTo(21f)
            moveTo(6.2f, 12f)
            horizontalLineTo(7.8f)
            moveTo(11.2f, 17f)
            horizontalLineTo(12.8f)
            moveTo(16.2f, 12f)
            horizontalLineTo(17.8f)
        }
    }

    val Acoustic: ImageVector by lazy {
        eqStrokeIcon("EqAcoustic") {
            moveTo(9f, 14f)
            curveTo(9f, 16.8f, 10.8f, 19f, 13.5f, 19f)
            curveTo(16.2f, 19f, 18f, 16.8f, 18f, 14f)
            curveTo(18f, 11.2f, 16.2f, 9f, 13.5f, 9f)
            curveTo(12.2f, 9f, 11.1f, 9.5f, 10.3f, 10.3f)
            moveTo(10.3f, 10.3f)
            lineTo(5f, 5f)
            moveTo(6.5f, 6.5f)
            lineTo(8f, 5f)
            moveTo(12.5f, 14f)
            horizontalLineTo(14.5f)
            moveTo(13.5f, 13f)
            verticalLineTo(15f)
        }
    }

    val Custom: ImageVector by lazy {
        eqStrokeIcon("EqCustom") {
            moveTo(7f, 5f)
            verticalLineTo(19f)
            moveTo(12f, 5f)
            verticalLineTo(19f)
            moveTo(17f, 5f)
            verticalLineTo(19f)
            moveTo(5f, 9f)
            horizontalLineTo(9f)
            moveTo(10f, 14f)
            horizontalLineTo(14f)
            moveTo(15f, 8f)
            horizontalLineTo(19f)
        }
    }

    fun forPreset(preset: EqualizerController.Preset): ImageVector =
        when (preset) {
            EqualizerController.Preset.FLAT -> Flat
            EqualizerController.Preset.BASS_BOOST -> BassBoost
            EqualizerController.Preset.TREBLE_BOOST -> TrebleBoost
            EqualizerController.Preset.VOCAL -> Vocal
            EqualizerController.Preset.POP -> Pop
            EqualizerController.Preset.ROCK -> Rock
            EqualizerController.Preset.JAZZ -> Jazz
            EqualizerController.Preset.CLASSICAL -> Classical
            EqualizerController.Preset.DANCE -> Dance
            EqualizerController.Preset.HIP_HOP -> HipHop
            EqualizerController.Preset.ELECTRONIC -> Electronic
            EqualizerController.Preset.ACOUSTIC -> Acoustic
        }

    private fun eqStrokeIcon(
        name: String,
        block: PathBuilder.() -> Unit,
    ): ImageVector =
        ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
            name = name,
        ).apply {
            path(
                fill = null,
                stroke = stroke,
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                block()
            }
        }.build()
}
