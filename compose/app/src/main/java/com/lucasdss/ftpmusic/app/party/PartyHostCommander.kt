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
    ) {
        if (!isPartyActive()) return
        scope.launch {
            casTransport { rev, sid, token ->
                api.transportOp(
                    sessionId = sid,
                    memberToken = token,
                    op = op,
                    expectedRevision = rev,
                    positionMs = positionMs,
                    entryId = entryId,
                    clientTag = "android-host",
                )
            }
        }
    }

    /**
     * Blocking CAS with one 409 retry. Returns true on Ok.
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
            return false
        }
        var rev = mirror.revision()
        repeat(2) { attempt ->
            when (val result = block(rev, c.sessionId, c.memberToken)) {
                is PartyCasResult.Ok -> {
                    mirror.updateSession(result.session)
                    return true
                }
                is PartyCasResult.Conflict -> {
                    mirror.updateSession(result.session)
                    rev = result.session.revision
                    if (attempt == 0) return@repeat
                    Log.w(TAG, "CAS conflict after retry")
                    return false
                }
                is PartyCasResult.Err -> {
                    Log.w(TAG, "CAS error: ${result.message}")
                    return false
                }
            }
        }
        return false
    }

    companion object {
        private const val TAG = "PartyHostCommander"
    }
}
