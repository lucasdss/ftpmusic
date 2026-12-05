package com.lucasdss.ftpmusic.app.party

import android.util.Log
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 *
 * Persists host creds so process death can rebind the playback node (or clear orphans).
 */
@Singleton
class PartySessionController @Inject constructor(
    private val api: PartyApiClient,
    private val health: PartyHealthProbe,
    private val node: PartyPlaybackNode,
    private val fence: PartyActiveFence,
    private val playbackManager: PlaybackManager,
    private val mirror: PartySessionMirror,
    private val creds: PartyCredentialStore,
) {
    private val _state = MutableStateFlow(PartyHostState())
    val state: StateFlow<PartyHostState> = _state.asStateFlow()

    private var memberToken: String? = null
    private val startInFlight = AtomicBoolean(false)
    private val restoreMutex = Mutex()

    fun isPartyActive(): Boolean = fence.isActive()

    /**
     * Cold-start: if durable party creds exist, re-register the playback node and
     * resume SSE/heartbeat. Gone sessions clear storage; transient errors leave
     * creds for a later retry.
     */
    suspend fun tryRestoreParty(): Boolean = withContext(Dispatchers.IO) {
        restoreMutex.withLock {
            if (_state.value.active || fence.isActive()) return@withLock true
            val persisted = creds.load() ?: return@withLock false
            when (val fetch = api.fetchSession(persisted.sessionId, persisted.memberToken)) {
                is PartySessionFetch.Gone -> {
                    Log.i(TAG, "party restore gone sid=${persisted.sessionId}")
                    runCatching { api.endSession(persisted.sessionId, persisted.memberToken) }
                    abandonLocal(restorePersistedQueue = true)
                    false
                }
                PartySessionFetch.Transient -> {
                    Log.w(TAG, "party restore transient sid=${persisted.sessionId}")
                    false
                }
                is PartySessionFetch.Ok -> {
                    try {
                        api.registerPlaybackNode(
                            persisted.sessionId,
                            persisted.memberToken,
                            persisted.deviceId,
                        )
                        memberToken = persisted.memberToken
                        mirror.setCreds(persisted.sessionId, persisted.memberToken)
                        mirror.updateSession(fetch.session)
                        node.start(
                            sessionId = persisted.sessionId,
                            memberToken = persisted.memberToken,
                            deviceId = persisted.deviceId,
                        )
                        val relative = fetch.session.spaUrl.ifBlank {
                            "/party/${fetch.session.joinCode}"
                        }
                        _state.value = PartyHostState(
                            active = true,
                            sessionId = fetch.session.id,
                            joinCode = fetch.session.joinCode,
                            spaUrl = PartyApiClient.absoluteSpaUrl(relative),
                            listeningMode = fetch.session.listeningMode,
                        )
                        Log.i(TAG, "party restored sid=${persisted.sessionId}")
                        true
                    } catch (e: Exception) {
                        Log.w(TAG, "party restore register failed: ${e.message}")
                        // Auth-ish failures → orphan clear; others keep creds.
                        val msg = e.message.orEmpty()
                        if (msg.contains("401") || msg.contains("403") || msg.contains("404")) {
                            runCatching { api.endSession(persisted.sessionId, persisted.memberToken) }
                            abandonLocal(restorePersistedQueue = true)
                        }
                        false
                    }
                }
            }
        }
    }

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
                val last = health.last.value
                val msg = when {
                    last?.isProtocolOutdated() == true ->
                        "Web Jam server outdated (protocol ${last.protocolVersion}; need ${PartyHealth.EXPECTED_PROTOCOL_VERSION})"
                    else -> "Web Jam unavailable (party health missing)"
                }
                val err = PartyHostState(error = msg)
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
            val deviceId = creds.stableDeviceId()
            try {
                api.registerPlaybackNode(created.session.id, created.memberToken, deviceId)
                memberToken = created.memberToken
                creds.save(created.session.id, created.memberToken, deviceId)
                mirror.setCreds(created.session.id, created.memberToken)
                mirror.updateSession(created.session)
                node.start(created.session.id, created.memberToken, deviceId)
            } catch (e: Exception) {
                runCatching { api.endSession(created.session.id, created.memberToken) }
                node.stop()
                memberToken = null
                creds.clearSession()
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
            creds.clearSession()
            mirror.clear()
            val err = PartyHostState(error = e.message ?: "Failed to start party")
            _state.value = err
            err
        } finally {
            startInFlight.set(false)
        }
    }

    suspend fun endParty() = withContext(Dispatchers.IO) {
        val sid = _state.value.sessionId ?: creds.load()?.sessionId
        val token = memberToken ?: creds.load()?.memberToken
        try {
            if (sid != null && token != null) {
                api.endSession(sid, token)
            }
        } finally {
            abandonLocal(restorePersistedQueue = true)
        }
    }

    /**
     * Server credentials changed — abandon any live or persisted party so the
     * old token cannot outlive the account bind.
     */
    suspend fun endPartyForCredentialChange() = withContext(Dispatchers.IO) {
        val sid = _state.value.sessionId ?: creds.load()?.sessionId
        val token = memberToken ?: creds.load()?.memberToken
        try {
            if (sid != null && token != null) {
                runCatching { api.endSession(sid, token) }
            }
        } finally {
            abandonLocal(restorePersistedQueue = true)
            creds.clearAll()
        }
    }

    private suspend fun abandonLocal(restorePersistedQueue: Boolean) {
        withContext(Dispatchers.Main) {
            playbackManager.clearPartyPlayback(restorePersistedQueue = restorePersistedQueue)
            node.stop()
        }
        memberToken = null
        creds.clearSession()
        mirror.clear()
        _state.value = PartyHostState()
    }

    private data class SeedSnap(
        val trackIds: List<String>,
        val startIndex: Int,
        val positionMs: Long,
        val playing: Boolean,
    )

    companion object {
        private const val TAG = "PartySessionController"
    }
}
