package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import com.lucasdss.ftpmusic.app.ui.theme.LocalReduceMotion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Discrete mini-player hide while shell lists scroll (ADR-0114 / ADR-0187).
 *
 * Vertical nested-scroll activity hides immediately; [idleDelayMs] after the
 * last activity reveals again. Horizontal deltas ignored (Search chips).
 * Route changes call [forceVisible].
 */
@Stable
class MiniPlayerScrollVisibility internal constructor(
    private val scope: CoroutineScope,
    private val idleDelayMs: Long = IDLE_DELAY_MS,
) {
    var visible by mutableStateOf(true)
        private set

    private var revealJob: Job? = null

    /** Pure helper for unit tests — same idle rule as [onVerticalScrollActivity]. */
    fun onVerticalScrollActivity() {
        if (visible) visible = false
        scheduleReveal()
    }

    fun onScrollSettled() {
        scheduleReveal()
    }

    fun forceVisible() {
        revealJob?.cancel()
        revealJob = null
        visible = true
    }

    private fun scheduleReveal() {
        revealJob?.cancel()
        revealJob = scope.launch {
            delay(idleDelayMs)
            visible = true
            revealJob = null
        }
    }

    companion object {
        const val IDLE_DELAY_MS = 200L
    }
}

/**
 * Slide the mini player off the list without changing its layout height.
 * [travelPx] is the bar height. The fraction is read in layout and draw, so a
 * fling does not remeasure the list. Parent must clip, or the bar draws over the nav.
 */
@Composable
fun Modifier.miniPlayerScrollSlide(visible: Boolean, travelPx: Int): Modifier {
    val reduceMotion = LocalReduceMotion.current
    val hidden = remember { Animatable(if (visible) 0f else 1f) }
    LaunchedEffect(visible, reduceMotion, travelPx) {
        val target = if (visible) 0f else 1f
        if (reduceMotion || travelPx <= 0) {
            hidden.snapTo(target)
        } else {
            hidden.animateTo(target, tween(durationMillis = 180))
        }
    }
    return this
        .offset { IntOffset(0, (hidden.value * travelPx).roundToInt()) }
        .graphicsLayer { alpha = 1f - hidden.value }
}

@Composable
fun rememberMiniPlayerScrollVisibility(
    idleDelayMs: Long = MiniPlayerScrollVisibility.IDLE_DELAY_MS,
): MiniPlayerScrollVisibility {
    val scope = rememberCoroutineScope()
    return remember(idleDelayMs) { MiniPlayerScrollVisibility(scope, idleDelayMs) }
}

/**
 * Wraps [inner] so vertical nested-scroll activity drives [mini] hide/reveal
 * without changing header enterAlways math.
 */
fun NestedScrollConnection.withMiniPlayerScrollVisibility(mini: MiniPlayerScrollVisibility): NestedScrollConnection {
    val inner = this
    return object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (abs(available.y) > abs(available.x) && available.y != 0f) {
                mini.onVerticalScrollActivity()
            }
            return inner.onPreScroll(available, source)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            val result = inner.onPostScroll(consumed, available, source)
            if (abs(consumed.y) > 0.5f) {
                mini.onVerticalScrollActivity()
            } else if (!mini.visible &&
                abs(consumed.y) <= 0.5f && abs(available.y) <= 0.5f
            ) {
                // Idle nested-scroll frame while hidden (drag ended without fling).
                mini.onScrollSettled()
            }
            return result
        }

        override suspend fun onPreFling(available: Velocity): Velocity = inner.onPreFling(available)

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            val result = inner.onPostFling(consumed, available)
            mini.onScrollSettled()
            return result
        }
    }
}
