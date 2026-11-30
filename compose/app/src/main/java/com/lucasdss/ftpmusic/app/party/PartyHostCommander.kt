package com.lucasdss.ftpmusic.app.party

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Host app → sidecar CAS bridge (Spotify-style). Audio follows via SSE apply.
 */
@Singleton
class PartyHostCommander @Inject constructor(
    private val api: PartyApiClient,
    private val mirror: PartySessionMirror,
    private val fence: PartyActiveFence,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isPartyActive(): Boolean = fence.isActive()

    fun play() = enqueueTransport("play")
    fun pause(positionMs: Long) = enqueueTransport("pause", positionMs = positionMs)
    fun skip() = enqueueTransport("skip")
    fun previous() = enqueueTransport("previous")
    fun seek(positionMs: Long) = enqueueTransport("seek", positionMs = positionMs)
    fun playEntry(entryId: String, positionMs: Long = 0L) =
        enqueueTransport("playEntry", positionMs = positionMs, entryId = entryId)
    fun setVolume(volume: Float) =
        enqueueTransport("setVolume", volume = volume.coerceIn(0f, 1f))

    fun queueAdd(trackId: String, band: String = "CONTEXT") {
        if (!isPartyActive()) return
        scope.launch {
            casQueue { rev, sid, token ->
                api.queueOp(
                    sessionId = sid,
                    memberToken = token,
                    op = "add",
                    expectedRevision = rev,
                    trackId = trackId,
                    band = band,
                    clientTag = "android-host",
                )
            }
        }
    }

    fun queueRemove(entryId: String) {
        if (!isPartyActive()) return
        scope.launch {
            casQueue { rev, sid, token ->
                api.queueOp(
                    sessionId = sid,
                    memberToken = token,
                    op = "remove",
                    expectedRevision = rev,
                    entryId = entryId,
                    clientTag = "android-host",
                )
            }
        }
    }

    fun queueRemoveMany(entryIds: List<String>) {
        if (!isPartyActive() || entryIds.isEmpty()) return
        scope.launch {
            for (id in entryIds) {
                val ok = casQueue { rev, sid, token ->
                    api.queueOp(
                        sessionId = sid,
                        memberToken = token,
                        op = "remove",
                        expectedRevision = rev,
                        entryId = id,
                        clientTag = "android-host",
                    )
                }
                if (!ok) break
            }
        }
    }

    fun queueMove(entryId: String, toIndex: Int) {
        if (!isPartyActive()) return
        scope.launch {
            casQueue { rev, sid, token ->
                api.queueOp(
                    sessionId = sid,
                    memberToken = token,
                    op = "move",
                    expectedRevision = rev,
                    entryId = entryId,
                    toIndex = toIndex,
                    clientTag = "android-host",
                )
            }
        }
    }

    private fun enqueueTransport(
        op: String,
        positionMs: Long? = null,
        entryId: String? = null,
        volume: Float? = null,
    ) {
        if (!isPartyActive()) return
        scope.launch {
            val ok = casTransport { rev, sid, token ->
                api.transportOp(
                    sessionId = sid,
                    memberToken = token,
                    op = op,
                    expectedRevision = rev,
                    positionMs = positionMs,
                    entryId = entryId,
                    volume = volume,
                    clientTag = "android-host",
                )
            }
            if (!ok) {
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-party",
                    "cas fail op=$op",
                )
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
                    if (attempt > 0) {
                        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                            "ftpmusic-party",
                            "cas ok afterConflict attempt=${attempt + 1} rev=${result.session.revision}",
                        )
                    }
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
    }
}
