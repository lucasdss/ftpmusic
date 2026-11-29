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

/** One managed guest share from getShares (ADR-0168). */
data class ManagedShare(
    val id: String,
    val url: String,
    val description: String?,
    /** Display title: description, else first entry title, else id. */
    val title: String,
    /** Epoch ms when share expires, or null if none / unparsed. */
    val expiresAtMs: Long?,
    val visitCount: Int,
    val createdRaw: String?,
)

sealed class ShareListResult {
    data class Success(val shares: List<ManagedShare>) : ShareListResult()
    data object Offline : ShareListResult()
    data object SharingDisabled : ShareListResult()
    data class Failed(val message: String) : ShareListResult()
}

sealed class ShareDeleteResult {
    data object Success : ShareDeleteResult()
    data object Offline : ShareDeleteResult()
    data object SharingDisabled : ShareDeleteResult()
    data class Failed(val message: String) : ShareDeleteResult()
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

    private fun gateOffline(): Boolean =
        offlineModeManager.isQueueEnabled() || !ReachabilityStateHolder.isReachable.value

    /**
     * Create a guest share for one track. Always passes [expiresAtMs].
     * ADR-0167 / specs/share-track-guest-link-spec.md
     */
    override suspend fun createTrackShare(
        trackId: String,
        description: String?,
        expiresAtMs: Long,
    ): ShareCreateResult {
        if (gateOffline()) return ShareCreateResult.Offline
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

    /** ADR-0168 — list shares this user may manage. */
    suspend fun listShares(): ShareListResult {
        if (gateOffline()) return ShareListResult.Offline
        return try {
            parseListSharesResponse(api.getShares(authParams()), auth)
        } catch (e: Exception) {
            ShareListResult.Failed(e.message ?: "getShares failed")
        }
    }

    /** ADR-0168 — revoke a guest share. */
    suspend fun deleteShare(shareId: String): ShareDeleteResult {
        if (gateOffline()) return ShareDeleteResult.Offline
        if (shareId.isBlank()) return ShareDeleteResult.Failed("missing share id")
        return try {
            val response = api.deleteShare(authParams(), id = shareId)
            parseDeleteShareResponse(response, auth)
        } catch (e: Exception) {
            ShareDeleteResult.Failed(e.message ?: "deleteShare failed")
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
            mapAuthFailure(response, auth)?.let { failure ->
                return when (failure) {
                    is AuthFailure.SharingDisabled -> ShareCreateResult.SharingDisabled
                    is AuthFailure.Failed -> ShareCreateResult.Failed(failure.message)
                }
            }
            val shareMap = firstShareMap(response)
                ?: return ShareCreateResult.Failed("missing share entry")
            val url = shareMap["url"] as? String
            if (url.isNullOrBlank()) {
                return ShareCreateResult.Failed("missing share url")
            }
            val id = shareIdOf(shareMap)
            return ShareCreateResult.Success(ShareLink(id = id, url = url))
        }

        fun parseListSharesResponse(
            response: Map<String, Any>,
            auth: SubsonicAuthHelper = SubsonicAuthHelper(),
        ): ShareListResult {
            mapAuthFailure(response, auth)?.let { failure ->
                return when (failure) {
                    is AuthFailure.SharingDisabled -> ShareListResult.SharingDisabled
                    is AuthFailure.Failed -> ShareListResult.Failed(failure.message)
                }
            }
            val sr = response["subsonic-response"] as? Map<*, *>
                ?: return ShareListResult.Failed("malformed response")
            val sharesWrapper = sr["shares"] as? Map<*, *>
            if (sharesWrapper == null) {
                // Empty ok response with no shares element → empty list.
                return ShareListResult.Success(emptyList())
            }
            val maps = shareMapsOf(sharesWrapper["share"])
            return ShareListResult.Success(maps.mapNotNull { parseManagedShare(it) })
        }

        fun parseDeleteShareResponse(
            response: Map<String, Any>,
            auth: SubsonicAuthHelper = SubsonicAuthHelper(),
        ): ShareDeleteResult {
            mapAuthFailure(response, auth)?.let { failure ->
                return when (failure) {
                    is AuthFailure.SharingDisabled -> ShareDeleteResult.SharingDisabled
                    is AuthFailure.Failed -> ShareDeleteResult.Failed(failure.message)
                }
            }
            return ShareDeleteResult.Success
        }

        private sealed class AuthFailure {
            data object SharingDisabled : AuthFailure()
            data class Failed(val message: String) : AuthFailure()
        }

        private fun mapAuthFailure(
            response: Map<String, Any>,
            auth: SubsonicAuthHelper,
        ): AuthFailure? {
            if (auth.checkResponseStatus(response)) return null
            val code = auth.getResponseErrorCode(response)
            val msg = auth.getResponseError(response)
            if (code == 50 || msg.contains("shar", ignoreCase = true)) {
                return AuthFailure.SharingDisabled
            }
            return AuthFailure.Failed(msg)
        }

        private fun firstShareMap(response: Map<String, Any>): Map<*, *>? {
            val sr = response["subsonic-response"] as? Map<*, *> ?: return null
            val shares = sr["shares"] as? Map<*, *> ?: return null
            return shareMapsOf(shares["share"]).firstOrNull()
        }

        fun shareMapsOf(shareNode: Any?): List<Map<*, *>> = when (shareNode) {
            is Map<*, *> -> listOf(shareNode)
            is List<*> -> shareNode.mapNotNull { it as? Map<*, *> }
            else -> emptyList()
        }

        fun parseManagedShare(map: Map<*, *>): ManagedShare? {
            val id = shareIdOf(map)
            if (id.isBlank()) return null
            val url = map["url"] as? String
            if (url.isNullOrBlank()) return null
            val description = (map["description"] as? String)?.takeIf { it.isNotBlank() }
            val firstTitle = firstEntryTitle(map["entry"])
            val title = description ?: firstTitle ?: id
            return ManagedShare(
                id = id,
                url = url,
                description = description,
                title = title,
                expiresAtMs = parseExpiresMs(map["expires"]),
                visitCount = when (val v = map["visitCount"]) {
                    is Number -> v.toInt()
                    is String -> v.toIntOrNull() ?: 0
                    else -> 0
                },
                createdRaw = map["created"]?.toString(),
            )
        }

        private fun firstEntryTitle(entryNode: Any?): String? {
            val entry: Map<*, *>? = when (entryNode) {
                is Map<*, *> -> entryNode
                is List<*> -> entryNode.firstOrNull() as? Map<*, *>
                else -> null
            }
            return (entry?.get("title") as? String)?.takeIf { it.isNotBlank() }
        }

        private fun shareIdOf(map: Map<*, *>): String =
            (map["id"] as? String) ?: map["id"]?.toString().orEmpty()

        /**
         * Subsonic/Navidrome share expires: epoch ms/sec (number) or ISO-8601 / RFC3339
         * string (Navidrome `time.Time`). Same shape as [MetadataSyncWorker.parsePlayDateMs].
         */
        fun parseExpiresMs(raw: Any?): Long? {
            when (raw) {
                null -> return null
                is Number -> {
                    val n = raw.toLong()
                    return if (n in 1..9_999_999_999L) n * 1000L else n.takeIf { it > 0L }
                }
                is String -> {
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) return null
                    trimmed.toLongOrNull()?.let { n ->
                        return if (n in 1..9_999_999_999L) n * 1000L else n.takeIf { it > 0L }
                    }
                    return try {
                        java.time.Instant.parse(trimmed).toEpochMilli()
                    } catch (_: Exception) {
                        try {
                            java.time.OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                else -> return null
            }
        }
    }
}
