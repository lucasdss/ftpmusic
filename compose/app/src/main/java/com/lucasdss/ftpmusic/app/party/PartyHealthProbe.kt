package com.lucasdss.ftpmusic.app.party

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Feature-detects the session sidecar via GET /rest/ext/party/health.
 * Call after successful server connect/save (and on Settings refresh).
 * Missing/404 health ⇒ empty capabilities (ND-only Subsonic still works).
 */
@Singleton
class PartyHealthProbe @Inject constructor(
    private val api: PartyApiClient,
) {
    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()

    private val _libraryUploadAvailable = MutableStateFlow(false)
    val libraryUploadAvailable: StateFlow<Boolean> = _libraryUploadAvailable.asStateFlow()

    private val _last = MutableStateFlow<PartyHealth?>(null)
    val last: StateFlow<PartyHealth?> = _last.asStateFlow()

    suspend fun probe(): PartyHealth? = withContext(Dispatchers.IO) {
        val health = api.probeHealth()
        _last.value = health
        _available.value = health?.isUsable() == true
        _libraryUploadAvailable.value = health?.isLibraryUploadAvailable() == true
        health
    }

    fun isAvailable(): Boolean = _available.value

    fun isLibraryUploadAvailable(): Boolean = _libraryUploadAvailable.value
}
