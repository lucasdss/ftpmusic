package com.lucasdss.ftpmusic.app.data.repository

import com.lucasdss.ftpmusic.app.data.cache.OfflineModeManager
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.data.network.SubsonicAuthHelper
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import com.lucasdss.ftpmusic.app.di.ReachabilityStateHolder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.days

/** Client expiry presets for [createShare] — always send explicit `expires`. */
enum class ShareExpiryPreset(val durationMs: Long) {
    ONE_DAY(1.days.inWholeMilliseconds),
    SEVEN_DAYS(7.days.inWholeMilliseconds),
    THIRTY_DAYS(30.days.inWholeMilliseconds),
    ONE_YEAR(365.days.inWholeMilliseconds),
    ;

    fun expiresAtMs(nowMs: Long = System.currentTimeMillis()): Long = nowMs + durationMs

    companion object {
        val DEFAULT = SEVEN_DAYS
    }
}

data class ShareLink(val id: String, val url: String)

sealed class ShareCreateResult {
    data class Success(val link: ShareLink) : ShareCreateResult()
    data object Offline : ShareCreateResult()
    data object SharingDisabled : ShareCreateResult()
    data class Failed(val message: String) : ShareCreateResult()
}

fun interface TrackSharer {
    suspend fun createTrackShare(
        trackId: String,
        description: String?,
        expiresAtMs: Long,
    ): ShareCreateResult
}

@Singleton
class ShareRepository @Inject constructor(
    private val api: SubsonicApi,
    private val storage: SecureStorage,
    private val offlineModeManager: OfflineModeManager,
    private val auth: SubsonicAuthHelper,
) : TrackSharer {
    private suspend fun authParams(): Map<String, String> {
        val user = storage.get(SecureStorage.KEY_USERNAME) ?: ""
        val pass = storage.get(SecureStorage.KEY_PASSWORD) ?: ""
        return auth.buildAuthParams(user, pass)
    }

    /**
     * Create a guest share for one track. Always passes [expiresAtMs].
     * ADR-0167 / specs/share-track-guest-link-spec.md
     */
    override suspend fun createTrackShare(
        trackId: String,
        description: String?,
        expiresAtMs: Long,
    ): ShareCreateResult {
        if (offlineModeManager.isQueueEnabled() || !ReachabilityStateHolder.isReachable.value) {
            return ShareCreateResult.Offline
        }
        if (trackId.isBlank()) {
            return ShareCreateResult.Failed("missing track id")
        }
        return try {
            val response = api.createShare(
                params = authParams(),
                id = trackId,
                description = description?.takeIf { it.isNotBlank() },
                expires = expiresAtMs,
            )
            parseCreateShareResponse(response, auth)
        } catch (e: Exception) {
            ShareCreateResult.Failed(e.message ?: "createShare failed")
        }
    }

    companion object {
        /** Test / secondary-VM default — never creates a link. */
        val NO_OP: TrackSharer = TrackSharer { _, _, _ ->
            ShareCreateResult.Failed("share unavailable")
        }

        /** Visible for unit tests — parse Subsonic createShare JSON map. */
        fun parseCreateShareResponse(
            response: Map<String, Any>,
            auth: SubsonicAuthHelper = SubsonicAuthHelper(),
        ): ShareCreateResult {
            if (!auth.checkResponseStatus(response)) {
                val code = auth.getResponseErrorCode(response)
                val msg = auth.getResponseError(response)
                // 50 = user not authorized for the requested operation (sharing off / denied).
                if (code == 50 || msg.contains("shar", ignoreCase = true)) {
                    return ShareCreateResult.SharingDisabled
                }
                return ShareCreateResult.Failed(msg)
            }
            val sr = response["subsonic-response"] as? Map<*, *>
                ?: return ShareCreateResult.Failed("malformed response")
            val shares = sr["shares"] as? Map<*, *>
                ?: return ShareCreateResult.Failed("missing shares")
            val shareNode = shares["share"]
            val shareMap: Map<*, *>? = when (shareNode) {
                is Map<*, *> -> shareNode
                is List<*> -> shareNode.firstOrNull() as? Map<*, *>
                else -> null
            }
            if (shareMap == null) {
                return ShareCreateResult.Failed("missing share entry")
            }
            val url = shareMap["url"] as? String
            if (url.isNullOrBlank()) {
                return ShareCreateResult.Failed("missing share url")
            }
            val id = (shareMap["id"] as? String) ?: shareMap["id"]?.toString().orEmpty()
            return ShareCreateResult.Success(ShareLink(id = id, url = url))
        }
    }
}
