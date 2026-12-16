package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.material3.MaterialTheme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle
import com.lucasdss.ftpmusic.app.ui.adp
import com.lucasdss.ftpmusic.app.ui.interFontFamily
import com.lucasdss.ftpmusic.app.ui.knobSize
import com.lucasdss.ftpmusic.app.ui.spacingXS
import com.lucasdss.ftpmusic.app.ui.textBodyM

/**
 * Resolves the interactive NP seek style. Waveform with empty peaks falls back
 * to [PlayerSeekStyle.GradientLinear] so the scrubber is never blank (ADR-0183).
 */
fun resolveEffectiveSeekStyle(
    style: PlayerSeekStyle,
    waveformBars: List<Float>,
): PlayerSeekStyle =
    if (style == PlayerSeekStyle.Waveform && waveformBars.isEmpty()) {
        PlayerSeekStyle.GradientLinear
    } else {
        style
    }

/**
 * Now Playing seek control for the selected [PlayerSeekStyle].
 * Waveform uses [WaveformScrubber]; other styles share tap/drag + a11y setProgress.
 */
@Composable
fun PlayerSeekBar(
    style: PlayerSeekStyle,
    waveformBars: List<Float>,
    position: Long,
    duration: Long,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
    playedEnd: Color = MaterialTheme.colorScheme.secondary,
    hapticsEnabled: Boolean = true,
) {
    if (duration <= 0L) return
    val effective = resolveEffectiveSeekStyle(style, waveformBars)
    when (effective) {
        PlayerSeekStyle.Waveform -> WaveformScrubber(
            bars = waveformBars,
            fraction = (position.toFloat() / duration).coerceIn(0f, 1f),
            position = position,
            duration = duration,
            onSeek = onSeek,
            modifier = modifier.testTag("player_seek_waveform"),
            playedStart = accent,
            playedEnd = playedEnd,
            hapticsEnabled = hapticsEnabled,
        )
        PlayerSeekStyle.GradientLinear -> LinearSeekTrack(
            position = position,
            duration = duration,
            onSeek = onSeek,
            modifier = modifier.testTag("player_seek_gradient"),
            trackHeight = 4.dp,
            showKnob = true,
            fillBrush = Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)),
            trackColor = Color.White.copy(alpha = 0.15f),
            fillColor = null,
            hapticsEnabled = hapticsEnabled,
        )
        PlayerSeekStyle.CapsuleThin -> LinearSeekTrack(
            position = position,
            duration = duration,
            onSeek = onSeek,
            modifier = modifier.testTag("player_seek_capsule_thin"),
            trackHeight = adp(3.5f),
            showKnob = false,
            fillBrush = Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)),
            trackColor = Color.White.copy(alpha = 0.18f),
            fillColor = null,
            hapticsEnabled = hapticsEnabled,
        )
        PlayerSeekStyle.AppleCapsule -> LinearSeekTrack(
            position = position,
            duration = duration,
            onSeek = onSeek,
            modifier = modifier.testTag("player_seek_apple"),
            trackHeight = adp(7f),
            showKnob = false,
            fillBrush = null,
            trackColor = Color.White.copy(alpha = 0.22f),
            fillColor = accent.copy(alpha = 0.95f).takeIf { accent != MaterialTheme.colorScheme.primary }
                ?: Color.White.copy(alpha = 0.85f),
            hapticsEnabled = hapticsEnabled,
        )
    }
}

/**
 * Display-only mini progress strip mirroring [style] thickness/fill (never seeks).
 */
@Composable
fun MiniProgressStrip(
    style: PlayerSeekStyle,
    fraction: Float,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val animated by animateFloatAsState(
        clamped,
        tween(200, easing = LinearEasing),
        label = "miniFrac",
    )
    val height: Dp = when (style) {
        PlayerSeekStyle.AppleCapsule -> adp(3.5f)
        PlayerSeekStyle.CapsuleThin -> adp(2.5f)
        PlayerSeekStyle.Waveform,
        PlayerSeekStyle.GradientLinear,
        -> 2.dp
    }
    val trackColor = when (style) {
        PlayerSeekStyle.AppleCapsule -> Color.White.copy(alpha = 0.18f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val fillBrush = when (style) {
        PlayerSeekStyle.AppleCapsule -> null
        else -> Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary))
    }
    val fillSolid = when (style) {
        PlayerSeekStyle.AppleCapsule ->
            if (accent != MaterialTheme.colorScheme.primary) accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.75f)
        else -> null
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(50))
            .testTag("mini_progress_strip"),
    ) {
        if (animated > 0f) {
            Box(
                Modifier
                    .weight(animated)
                    .fillMaxHeight()
                    .then(
                        if (fillSolid != null) {
                            Modifier.background(fillSolid)
                        } else {
                            Modifier.background(fillBrush!!)
                        },
                    ),
            )
        }
        if (animated < 1f) {
            Box(
                Modifier
                    .weight((1f - animated).coerceAtLeast(0.001f))
                    .fillMaxHeight()
                    .background(trackColor),
            )
        }
    }
}

@Composable
private fun LinearSeekTrack(
    position: Long,
    duration: Long,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    trackHeight: Dp,
    showKnob: Boolean,
    fillBrush: Brush?,
    trackColor: Color,
    fillColor: Color?,
    hapticsEnabled: Boolean = true,
) {
    val view = LocalView.current
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val rawFraction = if (isDragging) {
        dragFraction
    } else {
        (position.toFloat() / duration).coerceIn(0f, 1f)
    }
    val displayFraction by animateFloatAsState(
        rawFraction,
        tween(200, easing = LinearEasing),
        label = "barFrac",
    )
    val shownPos = if (isDragging) {
        (dragFraction.coerceIn(0f, 1f) * duration).toLong()
    } else {
        position
    }
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(adp(24f))
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = displayFraction.coerceIn(0f, 1f),
                        range = 0f..1f,
                        steps = 0,
                    )
                    setProgress { value ->
                        onSeek(value.coerceIn(0f, 1f))
                        true
                    }
                }
                .pointerInput(duration) {
                    detectTapGestures { offset ->
                        if (duration > 0) {
                            val frac = (offset.x / size.width).coerceIn(0f, 1f)
                            onSeek(frac)
                        }
                    }
                }
                .pointerInput(duration, hapticsEnabled) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (duration > 0) {
                                isDragging = true
                                dragFraction = (offset.x / size.width).coerceIn(0f, 1f)
                            }
                        },
                        onDragEnd = {
                            if (isDragging && duration > 0) onSeek(dragFraction)
                            isDragging = false
                        },
                        onDragCancel = { isDragging = false },
                        onHorizontalDrag = { _, dragAmount ->
                            if (duration > 0 && isDragging) {
                                val next = (dragFraction + dragAmount / size.width).coerceIn(0f, 1f)
                                PlayerHaptics.fire(
                                    view,
                                    hapticsEnabled,
                                    PlayerHapticsPolicy.dragKind(dragFraction, next, duration),
                                )
                                dragFraction = next
                            }
                        },
                    )
                },
        ) {
            Box(Modifier.fillMaxWidth().height(adp(16f)).align(Alignment.Center)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(trackHeight)
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(50))
                        .background(trackColor),
                )
                val clampedFraction = displayFraction.coerceIn(0.001f, 0.999f)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(trackHeight)
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(50)),
                ) {
                    Box(
                        Modifier
                            .weight(clampedFraction)
                            .fillMaxHeight()
                            .then(
                                when {
                                    fillColor != null -> Modifier.background(fillColor)
                                    fillBrush != null -> Modifier.background(fillBrush)
                                    else -> Modifier.background(MaterialTheme.colorScheme.primary)
                                },
                            ),
                    )
                    Box(Modifier.weight(1f - clampedFraction).fillMaxHeight())
                }
                if (showKnob) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val knobX = (maxWidth - 14.dp) * displayFraction.coerceIn(0f, 1f)
                        Box(
                            Modifier
                                .offset(x = knobX, y = 1.dp)
                                .size(knobSize())
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(spacingXS()))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                formatPlayerBarTime(shownPos),
                color = LocalFtpColors.current.navUnselected,
                fontSize = textBodyM(),
                fontFamily = interFontFamily(),
            )
            Text(
                "-${formatPlayerBarTime((duration - shownPos).coerceAtLeast(0))}",
                color = LocalFtpColors.current.navUnselected,
                fontSize = textBodyM(),
                fontFamily = interFontFamily(),
            )
        }
    }
}
