package com.lucasdss.ftpmusic.app.party

import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Blocks native Dual/queue mutations while a Web Jam party is live.
 * Playback-node applies use [runAsNode] to bypass the fence.
 */
@Singleton
class PartyActiveFence @Inject constructor() {
    private val active = AtomicBoolean(false)
    private val applying = AtomicBoolean(false)
    private val _activeFlow = MutableStateFlow(false)
    val activeFlow: StateFlow<Boolean> = _activeFlow.asStateFlow()

    fun isActive(): Boolean = active.get()

    fun setActive(value: Boolean) {
        active.set(value)
        _activeFlow.value = value
    }

    /** Native UI may mutate Dual only when party is inactive or node is applying. */
    fun allowNativeMutation(): Boolean = !active.get() || applying.get()

    /** True while [runAsNode] is projecting an SSE delta onto Dual/player. */
    fun isApplying(): Boolean = applying.get()

    fun <T> runAsNode(block: () -> T): T {
        applying.set(true)
        return try {
            block()
        } finally {
            applying.set(false)
        }
    }
}
