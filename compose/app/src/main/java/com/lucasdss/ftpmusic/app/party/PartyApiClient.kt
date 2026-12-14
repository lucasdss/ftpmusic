package com.lucasdss.ftpmusic.app.party

import com.lucasdss.ftpmusic.app.data.network.RequestTraceInterceptor
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

@Singleton
class PartyApiClient @Inject constructor(
    private val storage: SecureStorage,
    private val auth: SubsonicAuthHelper,
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .addInterceptor(RequestTraceInterceptor())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    /** Long-read client for SSE. */
    val sseHttp: OkHttpClient = http.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    fun baseUrl(): String = DynamicBaseUrl.url.trimEnd('/')

    private fun authQuery(): String {
        val user = storage.get(SecureStorage.KEY_USERNAME).orEmpty()
        val pass = storage.get(SecureStorage.KEY_PASSWORD).orEmpty()
        return auth.buildAuthParams(user, pass).entries.joinToString("&") { "${it.key}=${it.value}" }
    }

    fun probeHealth(): PartyHealth? {
        val base = baseUrl()
        if (base.isBlank()) return null
        val req = Request.Builder()
            .url("$base/rest/ext/party/health")
            .get()
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (resp.code == 404) return null
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                PartyJson.parseHealth(body)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun createSession(
        displayName: String = "Host",
        seedTrackIds: List<String> = emptyList(),
        seedStartIndex: Int = 0,
        seedPositionMs: Long = 0L,
        seedPlaying: Boolean = false,
        listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    ): PartyCreateResult {
        val base = baseUrl()
        require(base.isNotBlank()) { "server not configured" }
        val body = PartyJson.createSessionBody(
            displayName = displayName,
            seedTrackIds = seedTrackIds,
            seedStartIndex = seedStartIndex,
            seedPositionMs = seedPositionMs,
            seedPlaying = seedPlaying,
            listeningMode = listeningMode,
        ).toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url("$base/rest/ext/party/sessions?${authQuery()}")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("create session ${resp.code}: $raw")
            return PartyJson.parseCreate(raw)
        }
    }

    companion object {
        /** Absolute guest SPA URL for share/copy (prefix gateway when relative). */
        fun absoluteSpaUrl(spaUrl: String, baseUrl: String = DynamicBaseUrl.url): String {
            val trimmed = spaUrl.trim()
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
            val base = baseUrl.trimEnd('/')
            if (base.isBlank()) return trimmed
            val path = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
            return "$base$path"
        }

        /**
         * Classify GET /sessions/{id} status before parsing the body.
         * Soft-ended parties return 410; treat like deleted for restore cleanup.
         */
        fun classifySessionGetStatus(code: Int): PartySessionFetch? =
            when (code) {
                401, 403, 404, 410 -> PartySessionFetch.Gone
                in 200..299 -> null // caller parses body → Ok / Transient
                else -> PartySessionFetch.Transient
            }

        fun isGoneHttpCode(code: Int): Boolean =
            classifySessionGetStatus(code) === PartySessionFetch.Gone

        /**
         * Restore register failures embed the status as `register node <code>:…`.
         * Match whole codes so "4100ms" does not clear party state.
         */
        fun messageImpliesGoneSession(message: String): Boolean {
            val match = GONE_HTTP_IN_MESSAGE.find(message) ?: return false
            return isGoneHttpCode(match.groupValues[1].toInt())
        }

        private val GONE_HTTP_IN_MESSAGE = Regex("""\b(401|403|404|410)\b""")
    }

    fun registerPlaybackNode(sessionId: String, memberToken: String, deviceId: String) {
        val base = baseUrl()
        val body = JSONObject().put("deviceId", deviceId).toString().toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url("$base/rest/ext/party/sessions/$sessionId/playback-node?${authQuery()}")
            .header("Authorization", "Bearer $memberToken")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("register node ${resp.code}: ${resp.body?.string()}")
            }
        }
    }

    fun heartbeat(
        sessionId: String,
        memberToken: String,
        positionMs: Long,
        transportState: String,
        trackId: String,
        entryId: String,
        transportUpdatedAt: String = "",
    ): PartyHeartbeatResult {
        val base = baseUrl()
        val bodyJson = JSONObject()
            .put("positionMs", positionMs)
            .put("transportState", transportState)
            .put("trackId", trackId)
            .put("entryId", entryId)
        if (transportUpdatedAt.isNotBlank()) {
            bodyJson.put("transportUpdatedAt", transportUpdatedAt)
        }
        val body = bodyJson
            .toString()
            .toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url("$base/rest/ext/party/sessions/$sessionId/playback-node/heartbeat")
            .header("Authorization", "Bearer $memberToken")
            .post(body)
            .build()
        return http.newCall(req).execute().use { resp ->
            when {
                resp.isSuccessful -> PartyHeartbeatResult.Ok
                resp.code == 409 -> PartyHeartbeatResult.NeedsReregister
                else -> PartyHeartbeatResult.Failed(resp.code)
            }
        }
    }

    fun endSession(sessionId: String, memberToken: String) {
        val base = baseUrl()
        val req = Request.Builder()
            .url("$base/rest/ext/party/sessions/$sessionId")
            .header("Authorization", "Bearer $memberToken")
            .delete()
            .build()
        http.newCall(req).execute().use { /* ignore */ }
    }

    /** Full session snapshot for compact-delta revision gap resync. */
    fun getSession(sessionId: String, memberToken: String): PartySessionDocument? =
        when (val fetch = fetchSession(sessionId, memberToken)) {
            is PartySessionFetch.Ok -> fetch.session
            else -> null
        }

    /**
     * Cold-start rebind probe: Gone → clear persisted party; Transient → retry later.
     */
    fun fetchSession(sessionId: String, memberToken: String): PartySessionFetch {
        val base = baseUrl()
        if (base.isBlank()) return PartySessionFetch.Transient
        val req = Request.Builder()
            .url("$base/rest/ext/party/sessions/$sessionId")
            .header("Authorization", "Bearer $memberToken")
            .get()
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                classifySessionGetStatus(resp.code)?.let { return@use it }
                val raw = resp.body?.string().orEmpty()
                val session = runCatching { PartyJson.parseSession(JSONObject(raw)) }.getOrNull()
                if (session != null) PartySessionFetch.Ok(session) else PartySessionFetch.Transient
            }
        } catch (_: Exception) {
            PartySessionFetch.Transient
        }
    }

    fun queueOp(
        sessionId: String,
        memberToken: String,
        op: String,
        expectedRevision: Long,
        trackId: String? = null,
        entryId: String? = null,
        band: String? = null,
        toIndex: Int? = null,
        clientTag: String? = null,
    ): PartyCasResult {
        val body = JSONObject()
            .put("op", op)
            .put("expectedRevision", expectedRevision)
            .apply {
                if (!trackId.isNullOrBlank()) put("trackId", trackId)
                if (!entryId.isNullOrBlank()) put("entryId", entryId)
                if (!band.isNullOrBlank()) put("band", band)
                if (toIndex != null) put("toIndex", toIndex)
                if (!clientTag.isNullOrBlank()) put("clientTag", clientTag)
            }
            .toString()
            .toRequestBody(jsonMedia)
        return postCas(
            path = "/rest/ext/party/sessions/$sessionId/queue",
            memberToken = memberToken,
            body = body,
        )
    }

    fun transportOp(
        sessionId: String,
        memberToken: String,
        op: String,
        expectedRevision: Long,
        positionMs: Long? = null,
        entryId: String? = null,
        volume: Float? = null,
        clientTag: String? = null,
    ): PartyCasResult {
        val body = JSONObject()
            .put("op", op)
            .put("expectedRevision", expectedRevision)
            .apply {
                if (positionMs != null) put("positionMs", positionMs)
                if (!entryId.isNullOrBlank()) put("entryId", entryId)
                if (volume != null) put("volume", volume.toDouble())
                if (!clientTag.isNullOrBlank()) put("clientTag", clientTag)
            }
            .toString()
            .toRequestBody(jsonMedia)
        return postCas(
            path = "/rest/ext/party/sessions/$sessionId/transport",
            memberToken = memberToken,
            body = body,
        )
    }

    private fun postCas(path: String, memberToken: String, body: okhttp3.RequestBody): PartyCasResult {
        val base = baseUrl()
        if (base.isBlank()) return PartyCasResult.Err("server not configured")
        val req = Request.Builder()
            .url("$base$path")
            .header("Authorization", "Bearer $memberToken")
            .post(body)
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                when {
                    resp.code == 409 -> {
                        val session = runCatching { PartyJson.parseSession(JSONObject(raw)) }.getOrNull()
                        if (session != null) PartyCasResult.Conflict(session)
                        else PartyCasResult.Err("conflict: $raw")
                    }
                    resp.isSuccessful -> {
                        val session = runCatching { PartyJson.parseSession(JSONObject(raw)) }.getOrNull()
                        if (session != null) PartyCasResult.Ok(session)
                        else PartyCasResult.Err("bad response")
                    }
                    else -> PartyCasResult.Err("HTTP ${resp.code}: $raw")
                }
            }
        } catch (e: Exception) {
            PartyCasResult.Err(e.message ?: "network error")
        }
    }

    fun listSuggestions(sessionId: String, memberToken: String): List<PartySuggestion> {
        val base = baseUrl()
        if (base.isBlank()) return emptyList()
        val req = Request.Builder()
            .url("$base/rest/ext/party/sessions/$sessionId/suggestions")
            .header("Authorization", "Bearer $memberToken")
            .get()
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                PartyJson.parseSuggestionsList(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun listHistory(): List<PartyHistorySummary> {
        val base = baseUrl()
        if (base.isBlank()) return emptyList()
        val req = Request.Builder()
            .url("$base/rest/ext/party/history?${authQuery()}")
            .get()
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                PartyJson.parseHistoryList(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getHistory(historyId: String): PartyHistoryDetail? {
        val base = baseUrl()
        if (base.isBlank()) return null
        val req = Request.Builder()
            .url("$base/rest/ext/party/history/$historyId?${authQuery()}")
            .get()
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                PartyJson.parseHistoryDetail(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }

    fun resolveSuggestion(
        sessionId: String,
        memberToken: String,
        suggestionId: String,
        action: PartySuggestionAction,
        expectedRevision: Long,
    ): PartyCasResult {
        val body = JSONObject()
            .put("action", action.wire)
            .put("expectedRevision", expectedRevision)
            .toString()
            .toRequestBody(jsonMedia)
        val base = baseUrl()
        if (base.isBlank()) return PartyCasResult.Err("server not configured")
        val req = Request.Builder()
            .url("$base/rest/ext/party/sessions/$sessionId/suggestions/$suggestionId/resolve")
            .header("Authorization", "Bearer $memberToken")
            .post(body)
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                when {
                    resp.code == 409 -> {
                        val session = runCatching {
                            PartyJson.parseSession(JSONObject(raw))
                        }.getOrNull()
                            ?: runCatching { PartyJson.parseResolveResponse(raw) }.getOrNull()
                        if (session != null) PartyCasResult.Conflict(session)
                        else PartyCasResult.Err("conflict: $raw")
                    }
                    resp.isSuccessful -> {
                        val session = runCatching { PartyJson.parseResolveResponse(raw) }.getOrNull()
                        if (session != null) PartyCasResult.Ok(session)
                        else PartyCasResult.Err("bad response")
                    }
                    else -> PartyCasResult.Err("HTTP ${resp.code}: $raw")
                }
            }
        } catch (e: Exception) {
            PartyCasResult.Err(e.message ?: "network error")
        }
    }

    fun eventsUrl(sessionId: String): String =
        "${baseUrl()}/rest/ext/party/sessions/$sessionId/events?role=playbackNode"

    fun newDeviceId(): String = "android-${UUID.randomUUID()}"
}
