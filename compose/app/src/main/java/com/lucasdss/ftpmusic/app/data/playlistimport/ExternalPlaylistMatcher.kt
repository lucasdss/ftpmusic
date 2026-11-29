package com.lucasdss.ftpmusic.app.data.playlistimport

import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Library resolve for external playlist import (ADR-0171).
 * MBID → exact title+artist with duration ±2s collision guard.
 * No FTS / soft-typo auto-bind. ISRC match deferred until TrackEntity exposes ISRC.
 */
@Singleton
class ExternalPlaylistMatcher @Inject constructor(
    private val trackDao: TrackDao,
) {
    companion object {
        const val DURATION_TOLERANCE_MS = 2000L
    }

    suspend fun match(ref: ImportTrackRef): TrackEntity? {
        val mbid = ref.mbid?.trim()?.takeIf { it.isNotEmpty() }
        if (mbid != null) {
            try {
                trackDao.getTrackByMbid(mbid)?.let { return it }
            } catch (_: Exception) {
            }
        }
        // ISRC: stored on pending for future; TrackEntity has no ISRC column yet.
        val artist = ref.artist?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val title = ref.title.trim()
        if (title.isEmpty()) return null
        val candidates = try {
            trackDao.getTracksByExactTitleArtist(title, artist)
        } catch (_: Exception) {
            emptyList()
        }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) {
            val only = candidates.first()
            val importDur = ref.durationMs
            val localDur = only.durationSeconds?.let { it * 1000L }
            if (importDur != null && localDur != null &&
                abs(importDur - localDur) > DURATION_TOLERANCE_MS
            ) {
                return null // same name, different recording length → pending
            }
            return only
        }
        // Multiple title+artist hits: unique duration winner or pending.
        val importDur = ref.durationMs ?: return null
        val within = candidates.filter { t ->
            val local = t.durationSeconds?.let { it * 1000L } ?: return@filter false
            abs(importDur - local) <= DURATION_TOLERANCE_MS
        }
        return within.singleOrNull()
    }
}
