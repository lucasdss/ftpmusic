package com.lucasdss.ftpmusic.app.party

import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class PartyHostState(
    val active: Boolean = false,
    val sessionId: String? = null,
    val joinCode: String? = null,
    val spaUrl: String? = null,
    val memberId: String? = null,
    val error: String? = null,
)

/**
 * Host-facing Web Jam session lifecycle: create → register node → SSE → end.
 */
@Singleton
class PartySessionController @Inject constructor(
    private val api: PartyApiClient,
    private val health: PartyHealthProbe,
    private val node: PartyPlaybackNode,
    private val fence: PartyActiveFence,
    private val playbackManager: PlaybackManager,
) {
    private val _state = MutableStateFlow(PartyHostState())
    val state: StateFlow<PartyHostState> = _state.asStateFlow()

    private var memberToken: String? = null

    fun isPartyActive(): Boolean = fence.isActive()

    suspend fun startParty(displayName: String = "Host"): PartyHostState = withContext(Dispatchers.IO) {
        if (!health.isAvailable()) {
            health.probe()
        }
        if (!health.isAvailable()) {
            val err = PartyHostState(error = "Web Jam unavailable (party health missing)")
            _state.value = err
            return@withContext err
        }
        try {
            val seedIds = withContext(Dispatchers.Main) {
                playbackManager.currentQueueMediaIdList()
            }
            val created = api.createSession(displayName, seedTrackIds = seedIds)
            val deviceId = api.newDeviceId()
            api.registerPlaybackNode(created.session.id, created.memberToken, deviceId)
            memberToken = created.memberToken
            node.start(created.session.id, created.memberToken)
            val relative = created.spaUrl.ifBlank { "/party/${created.session.joinCode}" }
            val next = PartyHostState(
                active = true,
                sessionId = created.session.id,
                joinCode = created.session.joinCode,
                spaUrl = PartyApiClient.absoluteSpaUrl(relative),
                memberId = created.memberId,
            )
            _state.value = next
            next
        } catch (e: Exception) {
            node.stop()
            val err = PartyHostState(error = e.message ?: "Failed to start party")
            _state.value = err
            err
        }
    }

    suspend fun endParty() = withContext(Dispatchers.IO) {
        val sid = _state.value.sessionId
        val token = memberToken
        try {
            if (sid != null && token != null) {
                api.endSession(sid, token)
            }
        } finally {
            withContext(Dispatchers.Main) {
                playbackManager.clearPartyPlayback()
                node.stop()
            }
            memberToken = null
            _state.value = PartyHostState()
        }
    }
}
