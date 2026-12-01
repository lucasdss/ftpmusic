package com.lucasdss.ftpmusic.app.party

import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class PartyHostState(
    val active: Boolean = false,
    val starting: Boolean = false,
    val sessionId: String? = null,
    val joinCode: String? = null,
    val spaUrl: String? = null,
    val memberId: String? = null,
    val listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    val error: String? = null,
)

/**
 * Host-facing Web Jam session lifecycle: create → seat playhead → register node → SSE → end.
 */
@Singleton
class PartySessionController @Inject constructor(
    private val api: PartyApiClient,
    private val health: PartyHealthProbe,
    private val node: PartyPlaybackNode,
    private val fence: PartyActiveFence,
    private val playbackManager: PlaybackManager,
    private val mirror: PartySessionMirror,
) {
    private val _state = MutableStateFlow(PartyHostState())
    val state: StateFlow<PartyHostState> = _state.asStateFlow()

    private var memberToken: String? = null
    private val startInFlight = AtomicBoolean(false)

    fun isPartyActive(): Boolean = fence.isActive()

    suspend fun startParty(
        displayName: String = "Host",
        listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    ): PartyHostState = withContext(Dispatchers.IO) {
        if (_state.value.active) {
            return@withContext _state.value
        }
        if (!startInFlight.compareAndSet(false, true)) {
            return@withContext _state.value.copy(starting = true)
        }
        _state.value = PartyHostState(starting = true, listeningMode = listeningMode)
        try {
            if (!health.isAvailable()) {
                health.probe()
            }
            if (!health.isAvailable()) {
                val err = PartyHostState(error = "Web Jam unavailable (party health missing)")
                _state.value = err
                return@withContext err
            }
            val snap = withContext(Dispatchers.Main) {
                val ids = playbackManager.currentQueueMediaIdList()
                val idx = playbackManager.currentQueueIndex().coerceAtLeast(0)
                val player = PlayerHolder.player
                SeedSnap(
                    trackIds = ids,
                    startIndex = if (ids.isEmpty()) 0 else idx.coerceIn(0, ids.lastIndex),
                    positionMs = player?.currentPosition?.coerceAtLeast(0L) ?: 0L,
                    playing = player?.isPlaying == true,
                )
            }
            val created = api.createSession(
                displayName = displayName,
                seedTrackIds = snap.trackIds,
                seedStartIndex = snap.startIndex,
                seedPositionMs = snap.positionMs,
                seedPlaying = snap.playing,
                listeningMode = listeningMode,
            )
            val deviceId = api.newDeviceId()
            try {
                api.registerPlaybackNode(created.session.id, created.memberToken, deviceId)
                memberToken = created.memberToken
                mirror.setCreds(created.session.id, created.memberToken)
                mirror.updateSession(created.session)
                node.start(created.session.id, created.memberToken)
            } catch (e: Exception) {
                runCatching { api.endSession(created.session.id, created.memberToken) }
                node.stop()
                memberToken = null
                mirror.clear()
                throw e
            }
            val relative = created.spaUrl.ifBlank { "/party/${created.session.joinCode}" }
            val mode = created.session.listeningMode
            val next = PartyHostState(
                active = true,
                starting = false,
                sessionId = created.session.id,
                joinCode = created.session.joinCode,
                spaUrl = PartyApiClient.absoluteSpaUrl(relative),
                memberId = created.memberId,
                listeningMode = mode,
            )
            _state.value = next
            next
        } catch (e: Exception) {
            node.stop()
            memberToken = null
            mirror.clear()
            val err = PartyHostState(error = e.message ?: "Failed to start party")
            _state.value = err
            err
        } finally {
            startInFlight.set(false)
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
                // C1: reseed Dual from Room pre-party queue; never wipe persistence.
                playbackManager.clearPartyPlayback(restorePersistedQueue = true)
                node.stop()
            }
            memberToken = null
            mirror.clear()
            _state.value = PartyHostState()
        }
    }

    private data class SeedSnap(
        val trackIds: List<String>,
        val startIndex: Int,
        val positionMs: Long,
        val playing: Boolean,
    )
}
