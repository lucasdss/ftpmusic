package com.lucasdss.ftpmusic.app.data.cover

import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Toggle: apply active theme filter recipes to in-app album/artist art.
 * Default off — originals unchanged until the user enables styling.
 */
@Singleton
class ThemedCoverArtPreference @Inject constructor(
    private val storage: SecureStorage,
) {
    private val _enabled = MutableStateFlow(read())
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun current(): Boolean = _enabled.value

    /** @return false when durable write failed (in-memory state unchanged). */
    fun set(enabled: Boolean): Boolean {
        val value = enabled.toString()
        if (storage.get(SecureStorage.KEY_THEMED_COVER_ART) != value) {
            if (!storage.put(SecureStorage.KEY_THEMED_COVER_ART, value)) return false
        }
        _enabled.value = enabled
        return true
    }

    private fun read(): Boolean =
        storage.get(SecureStorage.KEY_THEMED_COVER_ART)?.toBooleanStrictOrNull() ?: false
}
