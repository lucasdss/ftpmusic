package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors

/**
 * In-app FTP Music mark tinted from [LocalFtpColors] (ADR-0194).
 * Store / launcher assets stay on play_store_icon_512.
 */
@Composable
fun FtpMusicLogo(
    modifier: Modifier = Modifier,
    contentDescription: String? = "FTP Music",
) {
    val colors = LocalFtpColors.current
    FtpMusicLogoMark(
        primary = colors.primary,
        secondary = colors.secondary,
        plate = colors.brandBg,
        modifier = modifier.then(
            if (contentDescription != null) {
                Modifier.semantics { this.contentDescription = contentDescription }
            } else {
                Modifier
            },
        ),
    )
}

/**
 * Pure draw helper for tests — same geometry as [FtpMusicLogo], explicit colors.
 */
@Composable
fun FtpMusicLogoMark(
    primary: Color,
    secondary: Color,
    plate: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val pad = w * 0.14f
        drawRoundRect(
            color = plate,
            cornerRadius = CornerRadius(w * 0.18f, w * 0.18f),
        )

        // Soft secondary orbit ring (pulse)
        val cx = w / 2f
        val cy = h / 2f
        val ringR = w * 0.32f
        drawCircle(
            color = secondary.copy(alpha = 0.35f),
            radius = ringR,
            center = Offset(cx, cy),
            style = Stroke(width = w * 0.035f),
        )

        // Three equalizer bars — Flow Tempo Pulse
        val barW = w * 0.09f
        val gap = w * 0.07f
        val totalBars = 3 * barW + 2 * gap
        var x = (w - totalBars) / 2f
        val heights = floatArrayOf(0.38f, 0.62f, 0.48f)
        val fills = arrayOf(primary, secondary, primary)
        heights.forEachIndexed { i, frac ->
            val barH = (h - 2 * pad) * frac
            val top = cy - barH / 2f
            drawRoundRect(
                color = fills[i],
                topLeft = Offset(x, top),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
            x += barW + gap
        }

        // Accent tick at top of center bar (tempo pulse)
        val tickPath = Path().apply {
            val midX = w / 2f
            val tipY = pad * 0.85f
            moveTo(midX, tipY)
            lineTo(midX - w * 0.04f, tipY + w * 0.07f)
            lineTo(midX + w * 0.04f, tipY + w * 0.07f)
            close()
        }
        drawPath(tickPath, color = primary)

        // Baseline arc under bars
        drawArc(
            color = primary.copy(alpha = 0.45f),
            startAngle = 20f,
            sweepAngle = 140f,
            useCenter = false,
            topLeft = Offset(pad * 1.2f, h * 0.55f),
            size = Size(w - pad * 2.4f, h * 0.38f),
            style = Stroke(width = w * 0.03f, cap = StrokeCap.Round),
        )
    }
}
