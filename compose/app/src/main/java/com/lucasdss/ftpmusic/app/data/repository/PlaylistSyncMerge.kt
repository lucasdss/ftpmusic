package com.lucasdss.ftpmusic.app.data.repository

import com.lucasdss.ftpmusic.app.data.db.PlaylistEntity
import com.lucasdss.ftpmusic.app.data.db.PendingPlaylistChangeDao

/** Server-owned playlist metadata used by the merge helper. */
data class ServerPlaylistMeta(
    val name: String?,
    val comment: String?,
    val owner: String?,
    val isPublic: Boolean?,
    val coverArt: String?,
)

/**
 * Merge server metadata onto the latest local row without reverting edits that
 * happened locally while the network request was in flight.
 *
 * Rules:
 * - fixed cover / createdAt / serverId are always local-owned;
 * - name is preserved when a rename is pending or the row name changed since
 *   the request started;
 * - isPublic is preserved when set_public is pending or the row flag changed;
 * - comment/owner/coverArt follow the server when present, else keep local;
 * - trackCount is supplied by the caller (computed from committed entries);
 * - conflict fields are preserved unless [clearConflict] is requested.
 *
 * [pendingTypes] == null means the pending-type query failed: fail closed and
 * preserve locally mutable server fields.
 */
fun mergePlaylistMetadata(
    baseline: PlaylistEntity?,
    latest: PlaylistEntity,
    server: ServerPlaylistMeta,
    pendingTypes: Set<String>?,
    trackCount: Int,
    clearConflict: Boolean = false,
    now: Long = System.currentTimeMillis(),
): PlaylistEntity {
    val pendingUnknown = pendingTypes == null
    val renamePending = pendingUnknown || pendingTypes?.contains("rename") == true
    val visibilityPending = pendingUnknown || pendingTypes?.contains("set_public") == true
    val localRenamed = baseline != null && latest.name != baseline.name
    val localVisibilityChanged = baseline != null && latest.isPublic != baseline.isPublic
    val name = if (renamePending || localRenamed) latest.name else server.name ?: latest.name
    val isPublic = if (visibilityPending || localVisibilityChanged) {
        latest.isPublic
    } else {
        server.isPublic ?: latest.isPublic
    }
    return latest.copy(
        name = name,
        comment = server.comment ?: latest.comment,
        owner = server.owner ?: latest.owner,
        isPublic = isPublic,
        trackCount = trackCount,
        coverArt = server.coverArt ?: latest.coverArt,
        updatedAt = now,
        lastSyncedAt = now,
        isConflicted = if (clearConflict) false else latest.isConflicted,
        conflictMessage = if (clearConflict) null else latest.conflictMessage,
    )
}

/** Fail-closed pending-type lookup; null means the query failed. */
suspend fun PendingPlaylistChangeDao.pendingTypesOrNull(playlistId: String): Set<String>? =
    try {
        pendingTypesForPlaylist(playlistId).toSet()
    } catch (_: Exception) {
        null
    }
