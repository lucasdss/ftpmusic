package com.lucasdss.ftpmusic.app.data.cache

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Offline Mode: user toggle that blocks all network calls to the Subsonic server.
 * When enabled, playback is restricted to Downloads + Auto-cache only.
 *
 * Components that make network requests should check [isOffline] before calling out.
 * The PlaybackManager skips proxy URL generation and falls back to cache-only play.
 */
@Singleton
class OfflineModeManager @Inject constructor(private val storage: SecureStorage) {
    private val _isOffline = MutableStateFlow(false)
    val isOffline: StateFlow<Boolean> = _isOffline

    /**
     * Fired when the user turns offline mode off so outbox workers can flush
     * (ADR-0166 scrobble drain, playlist pending, etc.).
     */
    @Volatile
    var onOnlineListeners: List<() -> Unit> = emptyList()
        private set

    fun addOnOnlineListener(listener: () -> Unit) {
        onOnlineListeners = onOnlineListeners + listener
    }

    /** Direct Boolean read for synchronous gate checks (workers, download
     *  constraints, scrobble). Also mock-friendly: relaxed mocks return false
     *  without needing a stubbed StateFlow. */
    fun isOfflineEnabled(): Boolean = _isOffline.value

    /** Alias used across workers/scrobble/download — same as [isOfflineEnabled]. */
    fun isQueueEnabled(): Boolean = isOfflineEnabled()

    /** Restore the persisted toggle. MUST run at app startup before any worker
     *  (download manager, sync workers, scrobble service) can make network calls —
     *  otherwise the user believes they are offline while the app streams. */
    fun initialize() {
        val persisted = storage.get(SecureStorage.KEY_OFFLINE_MODE)?.toBooleanStrictOrNull() ?: false
        // Restore in-memory only — value is already durable; do not re-put.
        _isOffline.value = persisted
        android.util.Log.i("ftpmusic-offline", "Offline mode restored: $persisted")
    }

    /** @return false when durable write failed (in-memory state unchanged). */
    fun enable(): Boolean {
        if (!storage.put(SecureStorage.KEY_OFFLINE_MODE, "true")) return false
        _isOffline.value = true
        android.util.Log.i("ftpmusic-offline", "Offline mode ENABLED — network blocked")
        return true
    }

    /** @return false when durable write failed (in-memory state unchanged). */
    fun disable(): Boolean {
        if (!storage.put(SecureStorage.KEY_OFFLINE_MODE, "false")) return false
        _isOffline.value = false
        android.util.Log.i("ftpmusic-offline", "Offline mode DISABLED — network available")
        onOnlineListeners.forEach { listener ->
            try {
                listener()
            } catch (e: Exception) {
                android.util.Log.w("ftpmusic-offline", "onOnline listener failed: ${e.message}")
            }
        }
        return true
    }

    fun toggle() {
        if (_isOffline.value) disable() else enable()
    }
}
