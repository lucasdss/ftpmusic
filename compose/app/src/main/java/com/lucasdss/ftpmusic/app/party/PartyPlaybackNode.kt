package com.lucasdss.ftpmusic.app.party

import android.util.Log
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Android playback-node: SSE subscriber + Dual/player projector + heartbeat.
 *
 * Perf: queue identity changes rebuild Dual once; transport (skip/pause) uses
 * JumpTo/seek only. Heartbeat is ~1s while playing (SPA progress) and 15s paused,
 * with edge sends on transport changes.
 */
@Singleton
class PartyPlaybackNode @Inject constructor(
    private val api: PartyApiClient,
    private val fence: PartyActiveFence,
    private val playbackManager: PlaybackManager,
    private val storage: SecureStorage,
    private val auth: SubsonicAuthHelper,
    private val mirror: PartySessionMirror,
    private val commander: PartyHostCommander,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val applyMutex = Mutex()
    private var sseJob: Job? = null
    private var heartbeatJob: Job? = null
    private var sessionId: String? = null
    private var memberToken: String? = null
    private var lastSession: PartySessionDocument? = null
    @Volatile private var heartbeatNow: Boolean = false

    fun start(sessionId: String, memberToken: String) {
        stopInternal(clearFence = false)
        this.sessionId = sessionId
        this.memberToken = memberToken
        fence.setActive(true)
        // C6b: host NP CAS Ok → apply locally without waiting for SSE echo.
        commander.localTransportApplier = { session -> applyHostCasSession(session) }
        sseJob = scope.launch { runSseLoop(sessionId, memberToken) }
        heartbeatJob = scope.launch { runHeartbeatLoop(sessionId, memberToken) }
    }

    fun stop() {
        stopInternal(clearFence = true)
    }

    /**
     * Host-immediate transport apply after CAS (Main thread). Updates
     * [lastSession] so the SSE echo is a no-op when identical.
     *
     * Drops stale revisions: a late CAS Ok for N+1 must not overwrite an SSE
     * apply that already advanced to N+2 (wrong Dual seat / SoT rewind).
     */
    fun applyHostCasSession(session: PartySessionDocument) {
        val prev = lastSession
        if (!PartyApplyPolicy.shouldApplyHostCasSession(prev, session)) {
            if (prev != null && session.revision < prev.revision) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    TAG,
                    "drop stale host CAS rev=${session.revision} have=${prev.revision}",
                )
            }
            return
        }
        val queueChanged = PartyQueueApplier.queueChanged(prev, session)
        val transportChanged = PartyQueueApplier.transportChanged(prev, session)
        val intent = PartyQueueApplier.toIntent(session)
        // Apply Dual queue before publishing lastSession so SSE echo does not
        // see queueChanged=false while Exo still has the old order (Mode B resolve).
        fence.runAsNode {
            val dualIds = playbackManager.currentQueueMediaIdList()
            val localIndex = playbackManager.currentQueueIndex()
            val entryChanged = prev?.transport?.entryId != session.transport.entryId
            val startIndex = PartyApplyPolicy.effectiveStartIndex(
                localIndex = localIndex,
                intentStartIndex = intent.startIndex,
                transportEntryChanged = entryChanged,
            )
            val seated = if (startIndex == intent.startIndex) {
                intent
            } else {
                intent.copy(startIndex = startIndex)
            }
            val skipQueueRebuild = PartyApplyPolicy.shouldSkipQueueRebuild(
                queueChanged = queueChanged,
                dualTrackIds = dualIds,
                sessionTrackIds = seated.trackIds,
                prevEntryIds = prev?.queue?.map { it.entryId },
                sessionEntryIds = session.queue.map { it.entryId },
            )
            if (queueChanged && !skipQueueRebuild) {
                applyQueue(seated, session, prev)
                playbackManager.noteLocalQueueMutation(3_000L)
            }
            ensureDualMatchesSession(session, seated, prev)
            val player = PlayerHolder.player
            val sameEntry = prev?.transport?.entryId == session.transport.entryId
            val needTransport = PartyApplyPolicy.shouldApplyTransport(
                queueChanged = queueChanged,
                transportChanged = transportChanged,
                sameTransportEntry = sameEntry,
                skipQueueRebuild = skipQueueRebuild,
                localIndex = playbackManager.currentQueueIndex(),
                intentStartIndex = seated.startIndex,
                localPlaying = player?.isPlaying,
                intentPlaying = seated.playing,
                localPositionMs = player?.currentPosition,
                intentPositionMs = seated.positionMs,
            )
            if (needTransport) {
                applyTransport(seated)
                if (!queueChanged || skipQueueRebuild) {
                    playbackManager.noteLocalQueueMutation(500L)
                }
            }
        }
        lastSession = session
        mirror.updateSession(session)
        heartbeatNow = true
    }

    private fun stopInternal(clearFence: Boolean) {
        sseJob?.cancel()
        heartbeatJob?.cancel()
        sseJob = null
        heartbeatJob = null
        sessionId = null
        memberToken = null
        lastSession = null
        heartbeatNow = false
        commander.localTransportApplier = null
        if (clearFence) fence.setActive(false)
    }

    private suspend fun runSseLoop(sessionId: String, memberToken: String) {
        while (scope.isActive && this.sessionId == sessionId) {
            try {
                val req = Request.Builder()
                    .url(api.eventsUrl(sessionId))
                    .header("Authorization", "Bearer $memberToken")
                    .header("Accept", "text/event-stream")
                    .get()
                    .build()
                api.sseHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "SSE HTTP ${resp.code}")
                        delay(2_000)
                        return@use
                    }
                    val reader = BufferedReader(InputStreamReader(resp.body!!.byteStream(), StandardCharsets.UTF_8))
                    var eventName = "message"
                    val dataLines = StringBuilder()
                    while (scope.isActive && this.sessionId == sessionId) {
                        val line = reader.readLine() ?: break
                        when {
                            line.startsWith("event:") -> eventName = line.substring(6).trim()
                            line.startsWith("data:") -> {
                                if (dataLines.isNotEmpty()) dataLines.append('\n')
                                dataLines.append(line.substring(5).trim())
                            }
                            line.isEmpty() -> {
                                val data = dataLines.toString()
                                dataLines.clear()
                                handleEvent(eventName, data)
                                eventName = "message"
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (scope.isActive && this.sessionId == sessionId) {
                    Log.w(TAG, "SSE reconnect: ${e.message}")
                    delay(2_000)
                }
            }
        }
    }

    private suspend fun handleEvent(name: String, data: String) {
        when (name) {
            "welcome" -> {
                val session = PartyJson.sessionFromWelcomeOrDelta(data) ?: return
                applySession(session)
                resyncSuggestions()
            }
            "delta" -> {
                val sid = sessionId ?: return
                val token = memberToken ?: return
                // Mutator HTTP / prior SSE already at this revision — ignore echo.
                val deltaRev = runCatching {
                    org.json.JSONObject(data).optLong("revision", -1L)
                }.getOrDefault(-1L)
                val local = lastSession
                if (local != null && deltaRev >= 0L && deltaRev <= local.revision) return
                val applied = PartyJson.applyCompactDelta(lastSession, data)
                if (applied != null) {
                    applySession(applied)
                    return
                }
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    TAG,
                    "compactMiss rev=$deltaRev local=${local?.revision} → GET snapshot",
                )
                val snap = withContext(Dispatchers.IO) { api.getSession(sid, token) }
                if (snap == null) {
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        TAG,
                        "snapshotFail rev=$deltaRev sid=$sid",
                    )
                    return
                }
                applySession(snap)
            }
            "suggestion" -> {
                val sug = runCatching { PartyJson.parseSuggestion(data) }.getOrNull() ?: return
                mirror.offerSuggestion(sug)
            }
            "suggestion_resolved" -> {
                val o = runCatching { org.json.JSONObject(data) }.getOrNull() ?: return
                val id = o.optString("suggestionId")
                if (id.isBlank()) return
                mirror.markSuggestionStatus(
                    suggestionId = id,
                    status = o.optString("status", "accepted"),
                    action = o.optString("action"),
                )
            }
            "ended" -> {
                Log.i(TAG, "party ended remotely")
                withContext(Dispatchers.Main) {
                    fence.runAsNode { playbackManager.clearPartyPlayback() }
                    stop()
                }
            }
        }
    }

    private suspend fun resyncSuggestions() {
        val sid = sessionId ?: return
        val token = memberToken ?: return
        val list = withContext(Dispatchers.IO) { api.listSuggestions(sid, token) }
        if (list.isNotEmpty() || mirror.suggestions.value.isNotEmpty()) {
            mirror.replaceSuggestions(list)
        }
    }

    private suspend fun applySession(session: PartySessionDocument) = applyMutex.withLock {
        val prev = lastSession
        lastSession = session
        mirror.updateSession(session)
        val intent = PartyQueueApplier.toIntent(session)
        val queueChanged = PartyQueueApplier.queueChanged(prev, session)
        val transportChanged = PartyQueueApplier.transportChanged(prev, session)
        val volumeChanged = PartyQueueApplier.volumeChanged(prev, session)
        if (!queueChanged && !transportChanged && !volumeChanged) return

        withContext(Dispatchers.Main) {
            fence.runAsNode {
                val dualIds = playbackManager.currentQueueMediaIdList()
                val localIndex = playbackManager.currentQueueIndex()
                val entryChanged = prev?.transport?.entryId != session.transport.entryId
                val startIndex = PartyApplyPolicy.effectiveStartIndex(
                    localIndex = localIndex,
                    intentStartIndex = intent.startIndex,
                    transportEntryChanged = entryChanged,
                )
                if (startIndex != intent.startIndex) {
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "guard skipRegress local=$localIndex intent=${intent.startIndex} " +
                            "entryChanged=$entryChanged",
                    )
                }
                val seated = if (startIndex == intent.startIndex) {
                    intent
                } else {
                    intent.copy(startIndex = startIndex)
                }
                val skipQueueRebuild = PartyApplyPolicy.shouldSkipQueueRebuild(
                    queueChanged = queueChanged,
                    dualTrackIds = dualIds,
                    sessionTrackIds = seated.trackIds,
                    prevEntryIds = prev?.queue?.map { it.entryId },
                    sessionEntryIds = session.queue.map { it.entryId },
                )
                if (queueChanged && !skipQueueRebuild) {
                    applyQueue(seated, session, prev)
                    playbackManager.noteLocalQueueMutation(3_000L)
                }
                ensureDualMatchesSession(session, seated, prev)
                val player = PlayerHolder.player
                val sameEntry = prev?.transport?.entryId == session.transport.entryId
                val needTransport = PartyApplyPolicy.shouldApplyTransport(
                    queueChanged = queueChanged,
                    transportChanged = transportChanged,
                    sameTransportEntry = sameEntry,
                    skipQueueRebuild = skipQueueRebuild,
                    localIndex = playbackManager.currentQueueIndex(),
                    intentStartIndex = seated.startIndex,
                    localPlaying = player?.isPlaying,
                    intentPlaying = seated.playing,
                    localPositionMs = player?.currentPosition,
                    intentPositionMs = seated.positionMs,
                )
                if (needTransport) {
                    applyTransport(seated)
                    if (!queueChanged || skipQueueRebuild) {
                        playbackManager.noteLocalQueueMutation(500L)
                    }
                }
                if (volumeChanged) {
                    session.transport.volume?.let { playbackManager.setPartyVolume(it) }
                }
            }
        }
        if (transportChanged) {
            heartbeatNow = true
        }
    }

    private fun applyQueue(
        intent: PartyPlaybackIntent,
        session: PartySessionDocument,
        prev: PartySessionDocument?,
    ) {
        if (intent.trackIds.isEmpty()) {
            playbackManager.clearPartyPlayback()
            return
        }
        val base = DynamicBaseUrl.url.trimEnd('/')
        val user = storage.get(SecureStorage.KEY_USERNAME).orEmpty()
        val pass = storage.get(SecureStorage.KEY_PASSWORD).orEmpty()
        val tracks = session.queue.map { e ->
            Track(
                id = e.trackId,
                title = e.title.ifBlank { e.trackId },
                artist = e.artist.ifBlank { null },
                duration = e.duration.takeIf { it > 0 },
                coverArt = e.coverId.ifBlank { null },
            )
        }
        val urls = tracks.map { t ->
            auth.buildStreamUrlStable(base, t.id, user, pass)
        }
        playbackManager.applyPartyQueue(
            tracks = tracks,
            streamUrls = urls,
            startIndex = intent.startIndex,
            positionMs = intent.positionMs,
            playWhenReady = intent.playing,
            prevEntryIds = prev?.queue?.map { it.entryId },
            nextEntryIds = session.queue.map { it.entryId },
            prevTrackIds = prev?.queue?.map { it.trackId },
        )
    }

    /**
     * SoT invariant: Dual mediaId order must equal session trackIds. Force a
     * full rebuild when skip/incremental left Dual behind.
     */
    private fun ensureDualMatchesSession(
        session: PartySessionDocument,
        intent: PartyPlaybackIntent,
        prev: PartySessionDocument?,
    ) {
        val sessionIds = session.queue.map { it.trackId }
        val dualIds = playbackManager.currentQueueMediaIdList()
        if (PartyApplyPolicy.dualMatchesSessionTrackIds(dualIds, sessionIds)) return
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            TAG,
            "queueDesync dual=${dualIds.size} session=${sessionIds.size} rev=${session.revision} → full rebuild",
        )
        applyQueue(intent, session, prev)
        playbackManager.noteLocalQueueMutation(3_000L)
    }

    private fun applyTransport(intent: PartyPlaybackIntent) {
        playbackManager.applyPartyTransport(
            index = intent.startIndex,
            playing = intent.playing,
            positionMs = intent.positionMs,
        )
    }

    private suspend fun runHeartbeatLoop(sessionId: String, memberToken: String) {
        // Playing: ~1s so SPA progress can resync; paused: 15s lease keepalive.
        var nextIntervalMs = HEARTBEAT_PAUSED_INTERVAL_MS
        while (scope.isActive && this.sessionId == sessionId) {
            var waited = 0L
            while (waited < nextIntervalMs && scope.isActive && this.sessionId == sessionId) {
                if (heartbeatNow) break
                delay(HEARTBEAT_POLL_MS)
                waited += HEARTBEAT_POLL_MS
            }
            heartbeatNow = false
            if (!scope.isActive || this.sessionId != sessionId) break
            try {
                val snap = withContext(Dispatchers.Main) {
                    val p = PlayerHolder.player
                    val sid = lastSession
                    val dualIds = playbackManager.currentQueueMediaIdList()
                    val idx = playbackManager.currentQueueIndex()
                    val liveTrackId = p?.currentMediaItem?.mediaId
                    val liveEntryId = mirror.entryIdAtDualIndex(dualIds, idx)
                        ?: sid?.queue?.getOrNull(idx)?.entryId
                    HeartbeatSnap(
                        positionMs = p?.currentPosition ?: sid?.transport?.positionMs ?: 0L,
                        state = when {
                            p == null -> sid?.transport?.state ?: "stopped"
                            p.isPlaying -> "playing"
                            else -> "paused"
                        },
                        trackId = liveTrackId ?: sid?.transport?.trackId.orEmpty(),
                        entryId = liveEntryId ?: sid?.transport?.entryId.orEmpty(),
                    )
                }
                nextIntervalMs = if (snap.state == "playing") {
                    HEARTBEAT_PLAYING_INTERVAL_MS
                } else {
                    HEARTBEAT_PAUSED_INTERVAL_MS
                }
                api.heartbeat(
                    sessionId = sessionId,
                    memberToken = memberToken,
                    positionMs = snap.positionMs,
                    transportState = snap.state,
                    trackId = snap.trackId,
                    entryId = snap.entryId,
                )
            } catch (e: Exception) {
                Log.w(TAG, "heartbeat: ${e.message}")
            }
        }
    }

    private data class HeartbeatSnap(
        val positionMs: Long,
        val state: String,
        val trackId: String,
        val entryId: String,
    )

    companion object {
        private const val TAG = "PartyPlaybackNode"
        private const val HEARTBEAT_PLAYING_INTERVAL_MS = 1_000L
        private const val HEARTBEAT_PAUSED_INTERVAL_MS = 15_000L
        private const val HEARTBEAT_POLL_MS = 500L
    }
}
