package com.lucasdss.ftpmusic.app.ui.player

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import com.lucasdss.ftpmusic.app.ui.adp
import com.lucasdss.ftpmusic.app.ui.theme.LocalReduceMotion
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

/**
 * Full-screen drag-to-dismiss wrapper. Finger-follow translate; release past
 * threshold calls [onDismiss] (same path as ↓ chrome). Disabled when
 * [enabled] is false (e.g. nested sheet/lyrics open).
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
    var dismissOffset by remember { mutableFloatStateOf(0f) }
    val dismissAnim = remember { Animatable(0f) }
    val dismissScope = rememberCoroutineScope()

    Box(
        modifier
            .graphicsLayer {
                translationY = if (dismissAnim.isRunning) dismissAnim.value else dismissOffset
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (shouldDismissVerticalDrag(dismissOffset, dismissThresholdPx)) {
                            onDismiss()
                        }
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
                    },
                    onDragCancel = {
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
                    },
                    onVerticalDrag = { _, dragAmount ->
                        if (dragAmount > 0) {
                            dismissOffset = (dismissOffset + dragAmount).coerceIn(0f, maxDismissPx)
                        }
                    },
                )
            },
        content = content,
    )
}
