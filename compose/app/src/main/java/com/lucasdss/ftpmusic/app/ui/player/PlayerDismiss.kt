package com.lucasdss.ftpmusic.app.ui.player

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import com.lucasdss.ftpmusic.app.ui.adp
import com.lucasdss.ftpmusic.app.ui.theme.LocalReduceMotion
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.launch

/**
 * Shared dismiss contract for player surfaces (ADR-0063).
 *
 * Chrome click, vertical drag past threshold, and system back (when this
 * surface is topmost) must all invoke the same [onDismiss] lambda.
 */

/** NP / overlay drag: release past [thresholdPx] counts as dismiss. */
@VisibleForTesting
internal fun shouldDismissVerticalDrag(offsetPx: Float, thresholdPx: Float): Boolean =
    offsetPx > thresholdPx

/** Queue-style sheet: fraction below midpoint closes. */
@VisibleForTesting
internal fun shouldCloseSheetFraction(openFraction: Float): Boolean =
    openFraction < 0.5f

/** NP vertical dismiss only when no nested sheet/overlay owns the gesture. */
@VisibleForTesting
internal fun npDragDismissEnabled(
    showQueue: Boolean,
    showLyrics: Boolean,
    showShareTrack: Boolean,
    showOverflow: Boolean = false,
    showAbout: Boolean = false,
): Boolean = !showQueue && !showLyrics && !showShareTrack && !showOverflow && !showAbout

/**
 * After touch-slop, lock to the dominant axis so horizontal art skip and
 * vertical NP minimize do not fight on diagonal drags.
 */
@VisibleForTesting
internal fun dominantAxisIsVertical(totalX: Float, totalY: Float): Boolean =
    abs(totalY) > abs(totalX)

@VisibleForTesting
internal fun pastTouchSlop(totalX: Float, totalY: Float, touchSlop: Float): Boolean =
    hypot(totalX.toDouble(), totalY.toDouble()) > touchSlop

/**
 * Full-screen drag-to-dismiss wrapper. Axis-locks to vertical after touch
 * slop; release past threshold calls [onDismiss] (same path as ↓ chrome).
 * Disabled when [enabled] is false (nested sheet/lyrics/share open).
 */
@Composable
internal fun PlayerDragDismissBox(
    enabled: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    thresholdDp: Float = 48f,
    maxDragDp: Float = 200f,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { adp(thresholdDp).toPx() }
    val maxDismissPx = with(density) { adp(maxDragDp).toPx() }
    val reduceMotion = LocalReduceMotion.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    var dismissOffset by remember { mutableFloatStateOf(0f) }
    val dismissAnim = remember { Animatable(0f) }
    val dismissScope = rememberCoroutineScope()

    fun settleBack() {
        dismissScope.launch {
            dismissAnim.snapTo(dismissOffset)
            dismissOffset = 0f
            if (!reduceMotion) {
                dismissAnim.animateTo(
                    0f,
                    spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
                )
            }
        }
    }

    Box(
        modifier
            .graphicsLayer {
                translationY = if (dismissAnim.isRunning) dismissAnim.value else dismissOffset
            }
            .pointerInput(enabled, touchSlop, dismissThresholdPx, maxDismissPx) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var totalX = 0f
                    var totalY = 0f
                    var lockedVertical: Boolean? = null
                    var dragging = true
                    while (dragging) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            dragging = false
                            break
                        }
                        val delta = change.positionChange()
                        when (lockedVertical) {
                            null -> {
                                totalX += delta.x
                                totalY += delta.y
                                if (pastTouchSlop(totalX, totalY, touchSlop)) {
                                    lockedVertical = dominantAxisIsVertical(totalX, totalY)
                                    if (lockedVertical == true) {
                                        change.consume()
                                        val downAmount = totalY.coerceAtLeast(0f)
                                        dismissOffset = downAmount.coerceIn(0f, maxDismissPx)
                                    } else {
                                        // Horizontal wins — leave events for album-art skip.
                                        dragging = false
                                        break
                                    }
                                }
                            }
                            true -> {
                                change.consume()
                                if (delta.y != 0f) {
                                    dismissOffset =
                                        (dismissOffset + delta.y).coerceIn(0f, maxDismissPx)
                                }
                            }
                            false -> {
                                dragging = false
                                break
                            }
                        }
                    }
                    if (lockedVertical == true) {
                        if (shouldDismissVerticalDrag(dismissOffset, dismissThresholdPx)) {
                            onDismiss()
                        }
                        settleBack()
                    }
                }
            },
        content = content,
    )
}

/** Pure helper for tests — vertical lock decision after accumulated deltas. */
@VisibleForTesting
internal fun shouldClaimVerticalDismiss(
    totalDelta: Offset,
    touchSlop: Float,
): Boolean? {
    if (!pastTouchSlop(totalDelta.x, totalDelta.y, touchSlop)) return null
    return dominantAxisIsVertical(totalDelta.x, totalDelta.y)
}
