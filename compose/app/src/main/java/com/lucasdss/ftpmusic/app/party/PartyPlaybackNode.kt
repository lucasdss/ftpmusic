package com.lucasdss.ftpmusic.app.party

import android.util.Log
import androidx.media3.common.Player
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
 */
@Singleton
class PartyPlaybackNode @Inject constructor(
    private val api: PartyApiClient,
    private val fence: PartyActiveFence,
    private val playbackManager: PlaybackManager,
    private val storage: SecureStorage,
    private val auth: SubsonicAuthHelper,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val applyMutex = Mutex()
    private var sseJob: Job? = null
    private var heartbeatJob: Job? = null
    private var sessionId: String? = null
    private var memberToken: String? = null
    private var lastSession: PartySessionDocument? = null

    fun start(sessionId: String, memberToken: String) {
        stopInternal(clearFence = false)
        this.sessionId = sessionId
        this.memberToken = memberToken
        fence.setActive(true)
        sseJob = scope.launch { runSseLoop(sessionId, memberToken) }
        heartbeatJob = scope.launch { runHeartbeatLoop(sessionId, memberToken) }
    }

    fun stop() {
        stopInternal(clearFence = true)
    }

    private fun stopInternal(clearFence: Boolean) {
        sseJob?.cancel()
        heartbeatJob?.cancel()
        sseJob = null
        heartbeatJob = null
        sessionId = null
        memberToken = null
        lastSession = null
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
            "welcome", "delta" -> {
                val session = PartyJson.sessionFromWelcomeOrDelta(data) ?: return
                applySession(session)
            }
            "ended" -> {
                Log.i(TAG, "party ended remotely")
                withContext(Dispatchers.Main) { stop() }
            }
        }
    }

    private suspend fun applySession(session: PartySessionDocument) = applyMutex.withLock {
        val prev = lastSession
        lastSession = session
        val intent = PartyQueueApplier.toIntent(session)
        val queueChanged = PartyQueueApplier.queueChanged(prev, session)
        val transportChanged = PartyQueueApplier.transportChanged(prev, session)
        if (!queueChanged && !transportChanged) return

        withContext(Dispatchers.Main) {
            fence.runAsNode {
                if (queueChanged) {
                    applyQueue(intent, session)
                }
                if (transportChanged || queueChanged) {
                    applyTransport(intent)
                }
                playbackManager.noteLocalQueueMutation(3_000L)
            }
        }
    }

    private fun applyQueue(intent: PartyPlaybackIntent, session: PartySessionDocument) {
        if (intent.trackIds.isEmpty()) {
            playbackManager.clearQueue()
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
            auth.buildStreamUrl(base, t.id, user, pass)
        }
        playbackManager.playAlbum(
            tracks = tracks,
            streamUrls = urls,
            startIndex = intent.startIndex,
            sourceName = "Web Jam",
        )
        // playAlbum starts playback; pause when session intent is not playing.
        if (!intent.playing) {
            PlayerHolder.player?.pause()
        }
    }

    private fun applyTransport(intent: PartyPlaybackIntent) {
        val player = PlayerHolder.player ?: return
        if (intent.playing) {
            if (player.playbackState == Player.STATE_IDLE || !player.isPlaying) {
                player.play()
            }
        } else {
            player.pause()
        }
        if (intent.positionMs > 0 && kotlin.math.abs(player.currentPosition - intent.positionMs) > 2_000) {
            player.seekTo(intent.positionMs)
        }
    }

    private suspend fun runHeartbeatLoop(sessionId: String, memberToken: String) {
        while (scope.isActive && this.sessionId == sessionId) {
            delay(2_000)
            try {
                val snap = withContext(Dispatchers.Main) {
                    val p = PlayerHolder.player
                    val sid = lastSession
                    HeartbeatSnap(
                        positionMs = p?.currentPosition ?: sid?.transport?.positionMs ?: 0L,
                        state = when {
                            p == null -> sid?.transport?.state ?: "stopped"
                            p.isPlaying -> "playing"
                            else -> "paused"
                        },
                        trackId = sid?.transport?.trackId.orEmpty(),
                        entryId = sid?.transport?.entryId.orEmpty(),
                    )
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
    }
}
