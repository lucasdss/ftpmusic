package com.lucasdss.ftpmusic.app.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Root-tab re-tap events (ADR-0062 / ADR-0173).
 * Emitted only when the user reselects an already-selected tab that is already
 * at that tab's root (never on nested pop-to-root).
 */
enum class TabReselect {
    Home,
    Search,
    Favorites,
}

/** Shell-scoped bus so collectors survive Nav saveState/restoreState. */
class TabReselectBus {
    private val _events = MutableSharedFlow<TabReselect>(
        extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<TabReselect> = _events.asSharedFlow()

    fun tryEmit(event: TabReselect): Boolean = _events.tryEmit(event)
}

val LocalTabReselectBus = staticCompositionLocalOf<TabReselectBus?> { null }
