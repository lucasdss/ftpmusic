package com.lucasdss.ftpmusic.app.party

import android.os.SystemClock
import android.util.Log
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.playback.LoudnessTrackEnricher
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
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
    private val trackDao: TrackDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val applyMutex = Mutex()
    private var sseJob: Job? = null
    private var heartbeatJob: Job? = null
    private var sessionId: String? = null
    private var memberToken: String? = null
    private var deviceId: String? = null
    private var lastSession: PartySessionDocument? = null

    @Volatile private var heartbeatNow: Boolean = false

    @Volatile private var settleUntilElapsedMs: Long = 0L

    fun start(sessionId: String, memberToken: String, deviceId: String? = null) {
        stopInternal(clearFence = false)
        this.sessionId = sessionId
        this.memberToken = memberToken
        this.deviceId = deviceId
        fence.setActive(true)
        // C6b: host NP CAS Ok → apply locally without waiting for SSE echo.
        // Applier is suspend + mutex-serialized with SSE apply (off-Main).
        commander.localTransportApplier = { session -> applyHostCasSession(session) }
        sseJob = scope.launch { runSseLoop(sessionId, memberToken) }
        heartbeatJob = scope.launch { runHeartbeatLoop(sessionId, memberToken) }
    }

    fun stop() {
        stopInternal(clearFence = true)
    }

    /**
     * Host-immediate transport/queue apply after CAS. Serialized with SSE
     * [applySession] via [applyMutex] on IO; Dual/player mutations hop to Main.
     *
     * Drops stale revisions after wait: a late CAS Ok for N+1 must not overwrite
     * an SSE apply that already advanced to N+2.
     */
    suspend fun applyHostCasSession(session: PartySessionDocument) = applyMutex.withLock {
        val prev = lastSession
        if (!PartyApplyPolicy.shouldApplyHostCasSession(prev, session)) {
            if (prev != null && session.revision < prev.revision) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    TAG,
                    "drop stale host CAS rev=${session.revision} have=${prev.revision}",
                )
            }
            return@withLock
        }
        val queueChanged = PartyQueueApplier.queueChanged(prev, session)
        val transportChanged = PartyQueueApplier.transportChanged(prev, session)
        val intent = PartyQueueApplier.toIntent(session)
        // Party wire has no ReplayGain. Room lookup only when the queue may rebuild
        // (transport-only SSE must not hit Room on the apply mutex).
        val playbackTracks = if (queueChanged) sessionPlaybackTracks(session) else emptyList()
        // Apply Dual queue before publishing lastSession so SSE echo does not
        // see queueChanged=false while Exo still has the old order (Mode B resolve).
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
                    applyQueue(seated, session, prev, playbackTracks)
                    playbackManager.noteLocalQueueMutation(3_000L)
                }
                ensureDualMatchesSession(session, seated, prev, playbackTracks)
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
                    val pureSeek = PartyApplyPolicy.isPurePositionSeek(
                        prev?.transport,
                        session.transport,
                    )
                    // Host scrub only — pause/play/volume must not yank playhead.
                    applyTransport(
                        intent = seated,
                        pureSeek = pureSeek,
                        allowCommandSeek = pureSeek,
                        armSettleOnEntryChange = entryChanged,
                    )
                    if (!queueChanged || skipQueueRebuild) {
                        playbackManager.noteLocalQueueMutation(500L)
                    }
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
        deviceId = null
        lastSession = null
        heartbeatNow = false
        settleUntilElapsedMs = 0L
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
                // Never sync-seek from welcome (incl. SSE reconnect / higher rev).
                applySession(session, allowCommandSeek = false)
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
                    val allowSeek = PartyApplyPolicy.allowSseCompactDeltaCommandSeek(
                        prev = lastSession,
                        session = applied,
                    )
                    applySession(applied, allowCommandSeek = allowSeek)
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
                // Full snapshot is not a guest scrub command — never sync-seek.
                applySession(snap, allowCommandSeek = false)
            }

            "projection" -> {
                val updated = PartyProjectionApplier.apply(
                    session = lastSession,
                    projection = runCatching { PartyJson.parseProjection(data) }.getOrNull() ?: return,
                ) ?: return
                lastSession = updated
                mirror.updateSession(updated)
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

    private suspend fun applySession(
        session: PartySessionDocument,
        allowCommandSeek: Boolean,
    ) = applyMutex.withLock {
        val prev = lastSession
        val intent = PartyQueueApplier.toIntent(session)
        val queueChanged = PartyQueueApplier.queueChanged(prev, session)
        val transportChanged = PartyQueueApplier.transportChanged(prev, session)
        val volumeChanged = PartyQueueApplier.volumeChanged(prev, session)
        if (!queueChanged && !transportChanged && !volumeChanged) {
            // Mirror-only: keep lastSession/mirror in sync when nothing to apply.
            lastSession = session
            mirror.updateSession(session)
            return
        }

        // Party wire has no ReplayGain. Room lookup only when the queue may rebuild.
        val playbackTracks = if (queueChanged) sessionPlaybackTracks(session) else emptyList()
        // Apply Dual/player before publishing lastSession so heartbeat/echo
        // paths do not see session state ahead of Exo (match host-CAS order).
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
                    applyQueue(seated, session, prev, playbackTracks)
                    playbackManager.noteLocalQueueMutation(3_000L)
                }
                ensureDualMatchesSession(session, seated, prev, playbackTracks)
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
                    val pureSeek = PartyApplyPolicy.isPurePositionSeek(
                        prev?.transport,
                        session.transport,
                    )
                    applyTransport(
                        intent = seated,
                        pureSeek = pureSeek,
                        allowCommandSeek = allowCommandSeek,
                        armSettleOnEntryChange = entryChanged,
                    )
                    if (!queueChanged || skipQueueRebuild) {
                        playbackManager.noteLocalQueueMutation(500L)
                    }
                }
                if (volumeChanged) {
                    session.transport.volume?.let { playbackManager.setPartyVolume(it) }
                }
            }
        }
        lastSession = session
        mirror.updateSession(session)
        if (transportChanged) {
            heartbeatNow = true
        }
    }

    /** Session display fields only. Party wire has no ReplayGain. */
    private fun sessionQueueTracks(session: PartySessionDocument): List<Track> =
        session.queue.map { e ->
            Track(
                id = e.trackId,
                title = e.title.ifBlank { e.trackId },
                artist = e.artist.ifBlank { null },
                duration = e.duration.takeIf { it > 0 },
                coverArt = e.coverId.ifBlank { null },
            )
        }

    /**
     * Session queue display fields, with Room ReplayGain / local LUFS overlaid.
     * The party wire does not carry gain; a miss leaves the track untagged.
     */
    private suspend fun sessionPlaybackTracks(session: PartySessionDocument): List<Track> {
        if (session.queue.isEmpty()) return emptyList()
        val base = sessionQueueTracks(session)
        return try {
            withContext(Dispatchers.IO) {
                LoudnessTrackEnricher.enrich(trackDao, base)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            base
        }
    }

    private fun applyQueue(
        intent: PartyPlaybackIntent,
        session: PartySessionDocument,
        prev: PartySessionDocument?,
        tracks: List<Track>,
    ) {
        if (intent.trackIds.isEmpty()) {
            playbackManager.clearPartyPlayback()
            return
        }
        val base = DynamicBaseUrl.url.trimEnd('/')
        val user = storage.get(SecureStorage.KEY_USERNAME).orEmpty()
        val pass = storage.get(SecureStorage.KEY_PASSWORD).orEmpty()
        // Desync rebuild without a prior lookup: session display fields, no gain.
        val playable = if (tracks.size == session.queue.size) tracks else sessionQueueTracks(session)
        val urls = playable.map { t ->
            auth.buildStreamUrlStable(base, t.id, user, pass)
        }
        playbackManager.applyPartyQueue(
            tracks = playable,
            streamUrls = urls,
            startIndex = intent.startIndex,
            positionMs = intent.positionMs,
            playWhenReady = intent.playing,
            prevEntryIds = prev?.queue?.map { it.entryId },
            nextEntryIds = session.queue.map { it.entryId },
            prevTrackIds = prev?.queue?.map { it.trackId },
            bands = session.queue.map { it.band },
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
        tracks: List<Track>,
    ) {
        val sessionIds = session.queue.map { it.trackId }
        val dualIds = playbackManager.currentQueueMediaIdList()
        if (PartyApplyPolicy.dualMatchesSessionTrackIds(dualIds, sessionIds)) return
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            TAG,
            "queueDesync dual=${dualIds.size} session=${sessionIds.size} rev=${session.revision} → full rebuild",
        )
        applyQueue(intent, session, prev, tracks)
        playbackManager.noteLocalQueueMutation(3_000L)
    }

    private fun applyTransport(
        intent: PartyPlaybackIntent,
        pureSeek: Boolean,
        allowCommandSeek: Boolean,
        armSettleOnEntryChange: Boolean,
    ) {
        val landed = playbackManager.applyPartyTransport(
            index = intent.startIndex,
            playing = intent.playing,
            positionMs = intent.positionMs,
            pureSeek = pureSeek,
            allowCommandSeek = allowCommandSeek,
        )
        // Settle only after a real command seek / JumpTo or entry change —
        // not on position-only sync drift that we refused to seek.
        if (landed || armSettleOnEntryChange) {
            settleUntilElapsedMs =
                SystemClock.elapsedRealtime() + PartyApplyPolicy.HEARTBEAT_SETTLE_WINDOW_MS
        }
    }

    private suspend fun runHeartbeatLoop(sessionId: String, memberToken: String) {
        // Playing: ~1s so SPA progress can resync; paused: 15s lease keepalive.
        // A seek that the player has not reached yet uses a short retry.
        var nextIntervalMs = PartyApplyPolicy.HEARTBEAT_PAUSED_MS
        while (scope.isActive && this.sessionId == sessionId) {
            var waited = 0L
            while (waited < nextIntervalMs && scope.isActive && this.sessionId == sessionId) {
                if (heartbeatNow) break
                val slice = minOf(HEARTBEAT_POLL_MS, nextIntervalMs - waited)
                delay(slice)
                waited += slice
            }
            heartbeatNow = false
            if (!scope.isActive || this.sessionId != sessionId) break
            try {
                val snap = withContext(Dispatchers.Main) {
                    val p = PartyApplyPolicy.heartbeatSamplePlayer(
                        isCasting = PlayerHolder.isCasting,
                        primaryPlayer = PlayerHolder.player,
                        localExoPlayer = PlayerHolder.exoPlayer,
                    )
                    val sid = lastSession
                    val dualIds = playbackManager.currentQueueMediaIdList()
                    val idx = playbackManager.currentQueueIndex()
                    val liveTrackId = p?.currentMediaItem?.mediaId
                    val liveEntryId = mirror.entryIdAtDualIndex(dualIds, idx)
                        ?: sid?.queue?.getOrNull(idx)?.entryId
                    val sessionPos = sid?.transport?.positionMs ?: 0L
                    HeartbeatSnap(
                        positionMs = p?.currentPosition ?: sessionPos,
                        state = when {
                            p == null -> sid?.transport?.state ?: "stopped"
                            p.isPlaying -> "playing"
                            else -> "paused"
                        },
                        trackId = liveTrackId ?: sid?.transport?.trackId.orEmpty(),
                        entryId = liveEntryId ?: sid?.transport?.entryId.orEmpty(),
                        sessionPlaying = sid?.transport?.state.equals("playing", ignoreCase = true),
                        sessionPositionMs = sessionPos,
                        transportUpdatedAt = sid?.transport?.updatedAt.orEmpty(),
                    )
                }
                val settling = SystemClock.elapsedRealtime() < settleUntilElapsedMs
                nextIntervalMs = PartyApplyPolicy.heartbeatIntervalMs(
                    sessionPlaying = snap.sessionPlaying,
                    playerPositionMs = snap.positionMs,
                    sessionPositionMs = snap.sessionPositionMs,
                    settling = settling,
                )
                val reportPositionMs = PartyApplyPolicy.heartbeatReportPositionMs(
                    playerPositionMs = snap.positionMs,
                    sessionPositionMs = snap.sessionPositionMs,
                    settling = settling,
                )
                when (
                    val result = api.heartbeat(
                        sessionId = sessionId,
                        memberToken = memberToken,
                        positionMs = reportPositionMs,
                        transportState = snap.state,
                        trackId = snap.trackId,
                        entryId = snap.entryId,
                        transportUpdatedAt = snap.transportUpdatedAt,
                    )
                ) {
                    PartyHeartbeatResult.Ok -> Unit

                    PartyHeartbeatResult.NeedsReregister -> {
                        val did = deviceId
                        if (did.isNullOrBlank()) {
                            Log.w(TAG, "heartbeat 409 without deviceId; will retry")
                        } else {
                            Log.w(TAG, "heartbeat 409 → re-register deviceId=$did")
                            runCatching {
                                api.registerPlaybackNode(sessionId, memberToken, did)
                            }.onFailure { e ->
                                Log.w(TAG, "re-register after 409 failed: ${e.message}")
                            }
                        }
                    }

                    is PartyHeartbeatResult.Failed -> {
                        Log.w(TAG, "heartbeat soft-fail code=${result.code}")
                    }
                }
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
        val sessionPlaying: Boolean,
        val sessionPositionMs: Long,
        val transportUpdatedAt: String,
    )

    companion object {
        private const val TAG = "PartyPlaybackNode"
        private const val HEARTBEAT_POLL_MS = 500L
    }
}
