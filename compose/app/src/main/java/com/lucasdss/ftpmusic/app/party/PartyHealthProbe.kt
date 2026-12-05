package com.lucasdss.ftpmusic.app.party

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Feature-detects Web Jam sidecar via GET /rest/ext/party/health.
 * Call after successful server connect/save.
 */
@Singleton
class PartyHealthProbe @Inject constructor(
    private val api: PartyApiClient,
) {
    private val _available = MutableStateFlow(false)
    val available: StateFlow<Boolean> = _available.asStateFlow()

    private val _last = MutableStateFlow<PartyHealth?>(null)
    val last: StateFlow<PartyHealth?> = _last.asStateFlow()

    suspend fun probe(): PartyHealth? = withContext(Dispatchers.IO) {
        val health = api.probeHealth()
        _last.value = health
        _available.value = health?.isUsable() == true
        health
    }

    fun isAvailable(): Boolean = _available.value
}
