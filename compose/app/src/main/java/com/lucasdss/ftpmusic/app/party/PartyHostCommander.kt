package com.lucasdss.ftpmusic.app.party

import android.os.SystemClock
import android.util.Log
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Host app → sidecar CAS bridge (Spotify-style). After CAS Ok the host applies
 * locally via [localTransportApplier] so NP controls are immediately audible
 * (C6b); SSE echo remains idempotent.
 *
 * Each transport/queue action uses a fresh [clientTag] (SPA parity). A fixed tag
 * is treated as idempotent success by the sidecar and freezes host controls.
 */
@Singleton
class PartyHostCommander @Inject constructor(
    private val api: PartyApiClient,
    private val mirror: PartySessionMirror,
    private val fence: PartyActiveFence,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastAutoAdvanceAtMs: Long = 0L
    @Volatile private var lastAutoAdvanceEntryId: String? = null

    /**
     * Invoked after a successful transport **or queue** CAS so the hosting
     * device does not wait solely on SSE echo (C6b Dual≡SoT). Suspend so the
     * node can serialize with SSE apply off-Main. Set from [PartyPlaybackNode].
     */
    @Volatile
    var localTransportApplier: (suspend (PartySessionDocument) -> Unit)? = null

    fun isPartyActive(): Boolean = fence.isActive()

    /** Session transport playing flag for NP toggle when player.isPlaying disagrees. */
    fun sessionIsPlaying(): Boolean? =
        mirror.sessionOrNull()?.transport?.state?.equals("playing", ignoreCase = true)

    fun play() = enqueueTransport("play")
    fun pause(positionMs: Long) = enqueueTransport("pause", positionMs = positionMs)
    fun skip() = enqueueTransport("skip")
    fun previous() = enqueueTransport("previous")
    fun seek(positionMs: Long) = enqueueTransport("seek", positionMs = positionMs)
    fun playEntry(entryId: String, positionMs: Long = 0L) =
        enqueueTransport("playEntry", positionMs = positionMs, entryId = entryId)

    /** Resolve Dual index → session entryId for cross-item MediaSession seeks. */
    fun entryIdAtDualIndex(dualTrackIds: List<String>, index: Int): String? =
        mirror.entryIdAtDualIndex(dualTrackIds, index)
    fun setVolume(volume: Float) =
        enqueueTransport("setVolume", volume = volume.coerceIn(0f, 1f))

    /** Host resolves a Mode B suggestion (play_now / play_next / add / decline). */
    fun resolveSuggestion(
        suggestionId: String,
        action: PartySuggestionAction,
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        if (!isPartyActive()) {
            onDone?.invoke(false)
            return
        }
        scope.launch {
            val pending = mirror.pendingSuggestions.value.firstOrNull { it.id == suggestionId }
            val ok = casOnce { rev, sid, token ->
                api.resolveSuggestion(
                    sessionId = sid,
                    memberToken = token,
                    suggestionId = suggestionId,
                    action = action,
                    expectedRevision = rev,
                )
            }
            if (ok) {
                val status = if (action == PartySuggestionAction.Decline) "declined" else "accepted"
                mirror.markSuggestionStatus(suggestionId, status, action.wire)
                if (action != PartySuggestionAction.Decline) {
                    val session = mirror.sessionOrNull()
                    if (session != null) localTransportApplier?.invoke(session)
                }
            } else if (pending != null) {
                // Restore inbox item so a failed/exhausted CAS is not lost.
                mirror.offerSuggestion(pending)
            }
            onDone?.invoke(ok)
        }
    }

    /**
     * Natural Exo AUTO advance while party is live: CAS session forward so later
     * queue deltas cannot yank the player back to the finished entry.
     */
    fun onLocalAutoAdvance(dualTrackIds: List<String>, index: Int, transitionReason: Int) {
        val session = mirror.sessionOrNull()
        val newEntryId = mirror.entryIdAtDualIndex(dualTrackIds, index)
        if (!PartyAutoAdvance.shouldCasSync(
                partyActive = isPartyActive(),
                nodeApplying = fence.isApplying(),
                transitionReason = transitionReason,
                sessionEntryId = session?.transport?.entryId,
                newEntryId = newEntryId,
            )
        ) {
            return
        }
        val entryId = newEntryId ?: return
        val now = SystemClock.elapsedRealtime()
        if (entryId == lastAutoAdvanceEntryId && now - lastAutoAdvanceAtMs < AUTO_ADVANCE_DEBOUNCE_MS) {
            return
        }
        lastAutoAdvanceEntryId = entryId
        lastAutoAdvanceAtMs = now
        PlayerHolder.lastTransportAction = "PARTY_AUTO_ADVANCE"
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-party",
            "autoAdvance cas playEntry=$entryId idx=$index",
        )
        playEntry(entryId, positionMs = 0L)
    }

    fun queueAdd(trackId: String, band: String = "CONTEXT") {
        if (!isPartyActive()) return
        val tag = newClientTag()
        scope.launch {
            enqueueQueueCas(op = "add") { rev, sid, token ->
                api.queueOp(
                    sessionId = sid,
                    memberToken = token,
                    op = "add",
                    expectedRevision = rev,
                    trackId = trackId,
                    band = band,
                    clientTag = tag,
                )
            }
        }
    }

    fun queueRemove(entryId: String) {
        if (!isPartyActive()) return
        val tag = newClientTag()
        scope.launch {
            enqueueQueueCas(op = "remove") { rev, sid, token ->
                api.queueOp(
                    sessionId = sid,
                    memberToken = token,
                    op = "remove",
                    expectedRevision = rev,
                    entryId = entryId,
                    clientTag = tag,
                )
            }
        }
    }

    fun queueRemoveMany(entryIds: List<String>) {
        if (!isPartyActive() || entryIds.isEmpty()) return
        scope.launch {
            for (id in entryIds) {
                val tag = newClientTag()
                val ok = enqueueQueueCas(op = "remove") { rev, sid, token ->
                    api.queueOp(
                        sessionId = sid,
                        memberToken = token,
                        op = "remove",
                        expectedRevision = rev,
                        entryId = id,
                        clientTag = tag,
                    )
                }
                if (!ok) break
            }
        }
    }

    fun queueMove(entryId: String, toIndex: Int) {
        if (!isPartyActive()) return
        val tag = newClientTag()
        scope.launch {
            enqueueQueueCas(op = "move") { rev, sid, token ->
                api.queueOp(
                    sessionId = sid,
                    memberToken = token,
                    op = "move",
                    expectedRevision = rev,
                    entryId = entryId,
                    toIndex = toIndex,
                    clientTag = tag,
                )
            }
        }
    }

    /**
     * Queue CAS with host-immediate Dual apply (parity with [enqueueTransport]).
     * Returns whether CAS Ok'd; applier runs on Main after Ok.
     */
    private suspend fun enqueueQueueCas(
        op: String,
        block: (revision: Long, sessionId: String, token: String) -> PartyCasResult,
    ): Boolean {
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-party",
            "cas enqueue op=$op",
        )
        var applied: PartySessionDocument? = null
        val ok = casQueue { rev, sid, token ->
            val result = block(rev, sid, token)
            if (result is PartyCasResult.Ok) {
                applied = result.session
            }
            result
        }
        if (!ok) {
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-party",
                "cas fail op=$op",
            )
            return false
        }
        val session = applied ?: mirror.sessionOrNull() ?: return true
        localTransportApplier?.invoke(session)
        return true
    }

    private fun enqueueTransport(
        op: String,
        positionMs: Long? = null,
        entryId: String? = null,
        volume: Float? = null,
    ) {
        if (!isPartyActive()) return
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
            "ftpmusic-party",
            "cas enqueue op=$op",
        )
        // One tag per user action; reuse across 409 retries inside casOnce.
        val tag = newClientTag()
        scope.launch {
            val before = mirror.sessionOrNull()
            val expectedRev = mirror.revision()
            var applied: PartySessionDocument? = null
            val ok = casTransport { rev, sid, token ->
                val result = api.transportOp(
                    sessionId = sid,
                    memberToken = token,
                    op = op,
                    expectedRevision = rev,
                    positionMs = positionMs,
                    entryId = entryId,
                    volume = volume,
                    clientTag = tag,
                )
                if (result is PartyCasResult.Ok) {
                    applied = result.session
                }
                result
            }
            if (!ok) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-party",
                    "cas fail op=$op",
                )
                return@launch
            }
            val session = applied ?: mirror.sessionOrNull() ?: return@launch
            // Idempotent clientTag hit: Ok with unchanged revision/transport — do not
            // pretend the local player should change.
            if (before != null && isIdempotentClientTagNoop(before, expectedRev, session)) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-party",
                    "cas noop-tag op=$op rev=${session.revision}",
                )
                return@launch
            }
            // C6b: host-immediate apply (skip for volume — already local / SSE).
            // Applier serializes with SSE on IO; hops Main internally for Dual/player.
            if (op != "setVolume") {
                localTransportApplier?.invoke(session)
            }
        }
    }

    /**
     * Blocking CAS with up to [CAS_ATTEMPTS] tries on 409. Returns true on Ok.
     * Updates mirror on Ok/Conflict.
     */
    suspend fun casTransport(
        block: (revision: Long, sessionId: String, token: String) -> PartyCasResult,
    ): Boolean = withContext(Dispatchers.IO) {
        casOnce(block)
    }

    suspend fun casQueue(
        block: (revision: Long, sessionId: String, token: String) -> PartyCasResult,
    ): Boolean = withContext(Dispatchers.IO) {
        casOnce(block)
    }

    private fun casOnce(
        block: (revision: Long, sessionId: String, token: String) -> PartyCasResult,
    ): Boolean {
        val c = mirror.credsOrNull() ?: run {
            Log.w(TAG, "CAS skipped: no creds")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                "ftpmusic-party",
                "cas skipped no-creds",
            )
            return false
        }
        var rev = mirror.revision()
        repeat(CAS_ATTEMPTS) { attempt ->
            when (val result = block(rev, c.sessionId, c.memberToken)) {
                is PartyCasResult.Ok -> {
                    mirror.updateSession(result.session)
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "cas ok op-attempt=${attempt + 1} rev=${result.session.revision}",
                    )
                    return true
                }
                is PartyCasResult.Conflict -> {
                    mirror.updateSession(result.session)
                    rev = result.session.revision
                    if (attempt == CAS_ATTEMPTS - 1) {
                        Log.w(TAG, "CAS conflict after $CAS_ATTEMPTS attempts")
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-party",
                            "cas conflict exhausted attempts=$CAS_ATTEMPTS rev=$rev",
                        )
                        return false
                    }
                }
                is PartyCasResult.Err -> {
                    Log.w(TAG, "CAS error: ${result.message}")
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-party",
                        "cas err msg=${result.message}",
                    )
                    return false
                }
            }
        }
        return false
    }

    companion object {
        private const val TAG = "PartyHostCommander"
        internal const val CAS_ATTEMPTS = 5
        private const val AUTO_ADVANCE_DEBOUNCE_MS = 300L

        internal fun newClientTag(): String = UUID.randomUUID().toString()

        internal fun isIdempotentClientTagNoop(
            before: PartySessionDocument,
            expectedRev: Long,
            after: PartySessionDocument,
        ): Boolean {
            if (after.revision != expectedRev) return false
            val a = before.transport
            val b = after.transport
            return a.state == b.state &&
                a.entryId == b.entryId &&
                a.trackId == b.trackId &&
                a.positionMs == b.positionMs &&
                a.volume == b.volume
        }
    }
}
