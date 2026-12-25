package com.lucasdss.ftpmusic.app.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** SQLite host-parameter budget for IN (...) clauses — keep below ~999. */
private const val SQLITE_IN_CHUNK = 500

/**
 * Artist Songs / Play All membership (ADR-0145) — split from the Albums tab:
 * - track `artist_id` = this artist, OR
 * - track on an album owned by this artist (album `artist_id` / name) → whole album, OR
 * - track row in `cached_album_tracks` attributed to this artist (foreign/VA/OST →
 *   this artist's tracks only; join on track id, not album id).
 * Pass empty `artistName` to skip the album-name branch.
 *
 * Extracted so every artist-view query shares one definition; `@Query` receives
 * this as a compile-time constant and the host parameters stay named.
 */
private const val ARTIST_VIEW_MEMBERSHIP_SQL = """
    SELECT t1.id FROM tracks t1 WHERE t1.artist_id = :artistId
    UNION
    SELECT t2.id FROM tracks t2
    INNER JOIN cached_albums ca ON t2.album_id = ca.id
    WHERE ca.artist_id = :artistId
       OR (:artistName != '' AND ca.artist = :artistName)
    UNION
    SELECT t3.id FROM tracks t3
    INNER JOIN cached_album_tracks cat ON t3.id = cat.id
    WHERE cat.artist_id = :artistId
"""

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks WHERE id = :trackId")
    suspend fun getTrack(trackId: String): TrackEntity?

    /**
     * Local files missing OpenSubsonic ReplayGain and not yet filled by offline LUFS.
     * Prefers user downloads, then any row with a cached file path.
     */
    @Query(
        """
        SELECT * FROM tracks
        WHERE rg_track_gain IS NULL AND rg_album_gain IS NULL AND rg_local_gain IS NULL
          AND cached_file_path IS NOT NULL AND cached_file_path != ''
          AND (is_downloaded = 1 OR is_auto_cached = 1)
        ORDER BY is_downloaded DESC, last_played_at DESC
        LIMIT :limit
        """,
    )
    suspend fun getTracksNeedingLocalLufs(limit: Int = 25): List<TrackEntity>

    @Query(
        "UPDATE tracks SET rg_local_gain = :gain, rg_local_peak = :peak WHERE id = :trackId " +
            "AND rg_track_gain IS NULL AND rg_album_gain IS NULL",
    )
    suspend fun setLocalReplayGain(trackId: String, gain: Float, peak: Float?)

    /**
     * Clear 0 dB failure sentinels (gain=0, peak NULL, still untagged) so offline
     * LUFS can re-enter the workset after a corrupt decode or user retry.
     */
    @Query(
        """
        UPDATE tracks SET rg_local_gain = NULL, rg_local_peak = NULL
        WHERE rg_track_gain IS NULL AND rg_album_gain IS NULL
          AND rg_local_gain = 0 AND rg_local_peak IS NULL
          AND cached_file_path IS NOT NULL AND cached_file_path != ''
        """,
    )
    suspend fun clearFailedLocalReplayGainSentinels(): Int

    /** Genre-only projection — waveform scrubber avoids SELECT * on track change. */
    @Query("SELECT genre FROM tracks WHERE id = :trackId")
    suspend fun getGenre(trackId: String): String?

    @Query("SELECT * FROM tracks WHERE cached_file_path IS NOT NULL ORDER BY last_played_at ASC LIMIT :limit")
    suspend fun getRecentlyPlayedCached(limit: Int = 20): List<TrackEntity>

    @Query(
        "SELECT * FROM tracks WHERE last_played_at IS NOT NULL ORDER BY last_played_at DESC LIMIT :limit",
    )
    suspend fun getRecentlyPlayed(limit: Int = 20): List<TrackEntity>

    @Query(
        "SELECT * FROM tracks WHERE last_played_at IS NOT NULL " +
            "ORDER BY last_played_at DESC LIMIT :limit OFFSET :offset",
    )
    suspend fun getRecentlyPlayedPaged(limit: Int, offset: Int): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE starred_at IS NOT NULL ORDER BY starred_at DESC LIMIT :limit OFFSET :offset")
    suspend fun getStarred(limit: Int = 50, offset: Int = 0): List<TrackEntity>

    /** Reactive first-page variant — Favorites tab observes page 0 live. */
    @Query("SELECT * FROM tracks WHERE starred_at IS NOT NULL ORDER BY starred_at DESC LIMIT :limit OFFSET :offset")
    fun getStarredFlow(limit: Int = 50, offset: Int = 0): Flow<List<TrackEntity>>

    /** Lightweight: returns only IDs + rating for starred tracks. Used by buildWeightMap. */
    @Query("SELECT id, 5 AS user_rating FROM tracks WHERE starred_at IS NOT NULL")
    suspend fun getStarredIds(): List<StarredIdProjection>

    /** Filtered: only starred IDs in the candidate pool. */
    @Query("SELECT id, 5 AS user_rating FROM tracks WHERE id IN (:ids) AND starred_at IS NOT NULL")
    suspend fun getStarredIdsByIds(ids: List<String>): List<StarredIdProjection>

    @Query("SELECT * FROM tracks WHERE user_rating IS NOT NULL AND user_rating > 0")
    suspend fun getRatedTracks(): List<TrackEntity>

    /** Filtered: only rated tracks in the candidate pool. Uses lightweight projection. */
    @Query("SELECT id, user_rating FROM tracks WHERE id IN (:ids) AND user_rating IS NOT NULL AND user_rating > 0")
    suspend fun getRatedTracksByIds(ids: List<String>): List<StarredIdProjection>

    @Query("SELECT id, play_count FROM tracks WHERE id IN (:ids) AND play_count > 0")
    suspend fun getTrackPlayCounts(ids: List<String>): List<PlayCountInfo>

    /** Upsert track genre from album sync — preserves play_count, rating, starred_at. */
    @Query(
        "INSERT INTO tracks (id, title, artist, genre, play_count, user_rating, starred_at) VALUES (:id, :title, :artist, :genre, 0, NULL, NULL) ON CONFLICT(id) DO UPDATE SET genre = COALESCE(excluded.genre, tracks.genre), title = CASE WHEN tracks.title = tracks.id THEN excluded.title ELSE tracks.title END, artist = COALESCE(excluded.artist, tracks.artist)",
    )
    suspend fun upsertGenre(id: String, title: String, artist: String?, genre: String?)

    /** Bulk-populate track genres, titles, and artists from cached_genre_songs.
     *  Preserves all cache columns (cached_file_path, is_downloaded, is_auto_cached,
     *  cache_size_bytes, cached_at, last_played_at, bitrate, suffix, content_type,
     *  path, size_bytes, created_at) via LEFT JOIN on the existing tracks row.
     *  Also preserves ReplayGain + offline LUFS columns (rg_*).
     *  Also carries album_id, artist_id, duration, track_number, cover_art from the
     *  genre song source so genre-only tracks remain attributable to artist/album.
     *  COALESCE on album_id/artist_id/artist: the genre-song API may return null
     *  for these; preserve the existing tracks-table values instead of overwriting
     *  valid album/artist associations established by the album-track sync. */
    @Query(
        "INSERT OR REPLACE INTO tracks (id, server_id, title, artist, album, album_id, artist_id, genre, duration_seconds, track_number, disc_number, cover_art_url, play_count, user_rating, starred_at, cached_file_path, is_downloaded, is_auto_cached, cache_size_bytes, cached_at, last_played_at, bitrate, suffix, content_type, path, size_bytes, created_at, is_disliked, disliked_at, pending_unstar_at, musicbrainz_id, public_rating, public_rating_votes, rg_track_gain, rg_album_gain, rg_track_peak, rg_album_peak, rg_local_gain, rg_local_peak, download_quality, cached_format) SELECT cgs.id, '' as server_id, cgs.title, COALESCE(cgs.artist, t.artist), t.album, COALESCE(cgs.album_id, t.album_id), COALESCE(cgs.artist_id, t.artist_id), cgs.genre, cgs.duration, COALESCE(cgs.track_number, t.track_number), COALESCE(t.disc_number, 1), cgs.cover_art, COALESCE(t.play_count, 0), t.user_rating, t.starred_at, t.cached_file_path, COALESCE(t.is_downloaded, 0), COALESCE(t.is_auto_cached, 0), t.cache_size_bytes, t.cached_at, t.last_played_at, t.bitrate, t.suffix, t.content_type, t.path, t.size_bytes, t.created_at, COALESCE(t.is_disliked, 0), t.disliked_at, t.pending_unstar_at, t.musicbrainz_id, t.public_rating, t.public_rating_votes, t.rg_track_gain, t.rg_album_gain, t.rg_track_peak, t.rg_album_peak, t.rg_local_gain, t.rg_local_peak, t.download_quality, t.cached_format FROM cached_genre_songs cgs LEFT JOIN tracks t ON cgs.id = t.id",
    )
    suspend fun populateGenresFromCachedGenreSongs()

    /** Populate ALL track genres from cached_albums genre + cached_album_tracks.
     *  Preserves all cache columns via LEFT JOIN on the existing tracks row.
     *  Also preserves ReplayGain + offline LUFS columns (rg_*).
     *  COALESCE on artist/artist_id: prefer album-track data but preserve existing
     *  tracks-table values when the album source lacks them (defensive; keeps the
     *  two populate* queries idempotent regardless of execution order). */
    @Query(
        "INSERT OR REPLACE INTO tracks (id, server_id, title, artist, album, album_id, artist_id, genre, duration_seconds, track_number, disc_number, cover_art_url, play_count, user_rating, starred_at, cached_file_path, is_downloaded, is_auto_cached, cache_size_bytes, cached_at, last_played_at, bitrate, suffix, content_type, path, size_bytes, created_at, is_disliked, disliked_at, pending_unstar_at, musicbrainz_id, public_rating, public_rating_votes, rg_track_gain, rg_album_gain, rg_track_peak, rg_album_peak, rg_local_gain, rg_local_peak, download_quality, cached_format) SELECT cat.id, '' as server_id, cat.title, COALESCE(cat.artist, t.artist), COALESCE(ca.name, t.album), cat.album_id, COALESCE(cat.artist_id, t.artist_id), COALESCE(ca.genre, ''), cat.duration, cat.track_number, COALESCE(cat.disc_number, t.disc_number, 1), cat.cover_art, COALESCE(t.play_count, 0), t.user_rating, t.starred_at, t.cached_file_path, COALESCE(t.is_downloaded, 0), COALESCE(t.is_auto_cached, 0), t.cache_size_bytes, t.cached_at, t.last_played_at, t.bitrate, t.suffix, t.content_type, t.path, t.size_bytes, t.created_at, COALESCE(t.is_disliked, 0), t.disliked_at, t.pending_unstar_at, t.musicbrainz_id, t.public_rating, t.public_rating_votes, t.rg_track_gain, t.rg_album_gain, t.rg_track_peak, t.rg_album_peak, t.rg_local_gain, t.rg_local_peak, t.download_quality, t.cached_format FROM cached_album_tracks cat JOIN cached_albums ca ON cat.album_id = ca.id LEFT JOIN tracks t ON cat.id = t.id",
    )
    suspend fun populateAllTrackGenres()

    @Query("UPDATE tracks SET starred_at = :starredAt WHERE id = :trackId")
    suspend fun setStarredAt(trackId: String, starredAt: Long?)

    /** Atomic local unstar: clear star + mark pending in one write (no sync race gap). */
    @Query(
        "UPDATE tracks SET starred_at = NULL, pending_unstar_at = :pendingAt WHERE id = :trackId",
    )
    suspend fun clearStarAndMarkPendingUnstar(trackId: String, pendingAt: Long)

    /** Bulk-update starred_at for tracks. Used during star sync from server. */
    @Query("UPDATE tracks SET starred_at = :starredAt WHERE id IN (:ids)")
    suspend fun setStarredAtBulk(ids: List<String>, starredAt: Long)

    /** Clear stars for tracks the server doesn't have — but only stars recorded
     *  BEFORE [beforeMs]. Local-first likes made while offline (starred_at newer
     *  than the sync start) survive until the server confirms them. */
    @Query(
        "UPDATE tracks SET starred_at = NULL WHERE starred_at IS NOT NULL AND id NOT IN (:protectedIds) AND starred_at < :beforeMs",
    )
    suspend fun clearNonStarred(protectedIds: List<String>, beforeMs: Long)

    /** Update user_rating for a single track. */
    @Query("UPDATE tracks SET user_rating = :rating WHERE id = :trackId")
    suspend fun setRating(trackId: String, rating: Int)

    /** v41/v55: set local dislike + disliked_at (null when clearing). */
    @Query(
        "UPDATE tracks SET is_disliked = :disliked, " +
            "disliked_at = CASE WHEN :disliked = 1 THEN :at ELSE NULL END WHERE id = :trackId",
    )
    suspend fun setDisliked(trackId: String, disliked: Boolean, at: Long = System.currentTimeMillis())

    /** v55: disliked tracks for Favorites Disliked segment (newest first). */
    @Query("SELECT * FROM tracks WHERE is_disliked = 1 ORDER BY disliked_at DESC LIMIT :limit OFFSET :offset")
    suspend fun getDisliked(limit: Int = 50, offset: Int = 0): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE is_disliked = 1 ORDER BY disliked_at DESC LIMIT :limit OFFSET :offset")
    fun getDislikedFlow(limit: Int = 50, offset: Int = 0): Flow<List<TrackEntity>>

    /** v41: ids of disliked tracks among the given set. */
    @Query("SELECT id FROM tracks WHERE id IN (:ids) AND is_disliked = 1")
    suspend fun getDislikedIdsByIds(ids: List<String>): List<String>

    /** Ensure a minimal tracks row so like/dislike/rating UPDATEs can stick. */
    @Query(
        "INSERT OR IGNORE INTO tracks (id, title, server_id, play_count, is_downloaded, is_auto_cached, is_disliked) " +
            "VALUES (:trackId, :trackId, '', 0, 0, 0, 0)",
    )
    suspend fun ensureTrackRow(trackId: String)

    /**
     * Targeted metadata patch for [ensureTrackRow]. Never writes local-weight
     * columns (play_count, last_played_at, starred_at, is_disliked, cache
     * fields), so it cannot clobber a concurrent increment (MET-3).
     */
    @Query(
        "UPDATE tracks SET " +
            "title = COALESCE(:title, title), " +
            "artist = COALESCE(:artist, artist), " +
            "album = COALESCE(:album, album), " +
            "genre = COALESCE(:genre, genre), " +
            "album_id = COALESCE(:albumId, album_id), " +
            "artist_id = COALESCE(:artistId, artist_id), " +
            "duration_seconds = COALESCE(:durationSeconds, duration_seconds), " +
            "cover_art_url = COALESCE(:coverArtUrl, cover_art_url) " +
            "WHERE id = :trackId",
    )
    suspend fun updateTrackMetadata(
        trackId: String,
        title: String? = null,
        artist: String? = null,
        album: String? = null,
        genre: String? = null,
        albumId: String? = null,
        artistId: String? = null,
        durationSeconds: Int? = null,
        coverArtUrl: String? = null,
    )

    @Query("SELECT COUNT(*) > 0 FROM tracks WHERE id = :trackId AND starred_at IS NOT NULL")
    suspend fun isTrackStarred(trackId: String): Boolean

    @Query("SELECT COUNT(*) > 0 FROM tracks WHERE id = :trackId AND is_disliked = 1")
    suspend fun isTrackDisliked(trackId: String): Boolean

    /** v41: ids of all disliked tracks (for the Favorites/Liked screen). */
    @Query("SELECT id FROM tracks WHERE is_disliked = 1")
    suspend fun getDislikedIds(): List<String>

    /** v44: mark a track's star as locally-removed-pending-server-confirmation. */
    @Query("UPDATE tracks SET pending_unstar_at = :ts WHERE id = :trackId")
    suspend fun setPendingUnstar(trackId: String, ts: Long?)

    /** v44: ids of tracks with a pending local unstar (skip re-star in mirror). */
    @Query("SELECT id FROM tracks WHERE pending_unstar_at IS NOT NULL")
    suspend fun getPendingUnstarIds(): List<String>

    /** v44: clear pending markers for ids the server has confirmed (or dropped). */
    @Query("UPDATE tracks SET pending_unstar_at = NULL WHERE id IN (:ids)")
    suspend fun clearPendingUnstar(ids: List<String>)

    /** Store MusicBrainz public rating + MBID for a track. */
    @Query(
        "UPDATE tracks SET public_rating = :rating, public_rating_votes = :votes, musicbrainz_id = :mbid WHERE id = :trackId",
    )
    suspend fun setPublicRating(trackId: String, rating: Double?, votes: Int?, mbid: String?)

    /** Batch-update user_rating from server sync. */
    @Transaction
    suspend fun syncRatings(ratings: Map<String, Int>) {
        ratings.forEach { (id, rating) -> setRating(id, rating) }
    }

    @Query("SELECT COALESCE(SUM(play_count), 0) FROM tracks")
    suspend fun getTotalPlays(): Int

    @Query("SELECT COALESCE(SUM(duration_seconds * play_count), 0) FROM tracks")
    suspend fun getTotalListeningSeconds(): Int

    @Query("SELECT COUNT(DISTINCT artist_id) FROM tracks WHERE artist_id IS NOT NULL AND play_count > 0")
    suspend fun getArtistCount(): Int

    @Query("SELECT COUNT(*) FROM tracks WHERE play_count > 0")
    suspend fun getTrackCount(): Int

    @Query("SELECT * FROM tracks WHERE cached_file_path IS NOT NULL ORDER BY play_count DESC LIMIT :limit")
    suspend fun getMostPlayedCached(limit: Int = 20): List<TrackEntity>

    /** CP-6 online fallback: any Room row is streamable; loader applies dislikes. */
    @Query("SELECT * FROM tracks ORDER BY play_count DESC, last_played_at DESC LIMIT :limit")
    suspend fun getMostPlayed(limit: Int = 20): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE cached_file_path IS NOT NULL ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandomCached(): TrackEntity?

    @Query("SELECT * FROM tracks WHERE cached_file_path IS NOT NULL ORDER BY RANDOM() LIMIT :limit")
    suspend fun getRandomCachedTracks(limit: Int = 50): List<TrackEntity>

    /** CP-6 online fallback: random streamable row; offline uses the cached variant. */
    @Query("SELECT * FROM tracks ORDER BY RANDOM() LIMIT :limit")
    suspend fun getRandomTracks(limit: Int = 50): List<TrackEntity>

    /** CP-6 same-genre fallback, randomized so repeated bursts do not replay the head rows. */
    @Query("SELECT * FROM tracks WHERE genre = :genre ORDER BY RANDOM() LIMIT :limit")
    suspend fun getRandomTracksByGenre(genre: String, limit: Int): List<TrackEntity>

    @Query(
        "SELECT * FROM tracks WHERE genre = :genre AND cached_file_path IS NOT NULL " +
            "ORDER BY RANDOM() LIMIT :limit",
    )
    suspend fun getRandomCachedTracksByGenre(genre: String, limit: Int): List<TrackEntity>

    /** CP-6 same-artist fallback, randomized (track artist id; best-effort vs artist view). */
    @Query("SELECT * FROM tracks WHERE artist_id = :artistId ORDER BY RANDOM() LIMIT :limit")
    suspend fun getRandomTracksByArtist(artistId: String, limit: Int): List<TrackEntity>

    @Query(
        "SELECT * FROM tracks WHERE artist_id = :artistId AND cached_file_path IS NOT NULL " +
            "ORDER BY RANDOM() LIMIT :limit",
    )
    suspend fun getRandomCachedTracksByArtist(artistId: String, limit: Int): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE title LIKE '%' || :query || '%' AND cached_file_path IS NOT NULL")
    fun searchCached(query: String): Flow<List<TrackEntity>>

    @Query(
        "SELECT * FROM tracks WHERE title LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR artist LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR album LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR genre LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR path LIKE '%' || :query || '%' ESCAPE '\\' " +
            "ORDER BY title ASC LIMIT 100",
    )
    suspend fun searchAllTracks(query: String): List<TrackEntity>

    /** Local-only search: downloaded or Room-flagged cache path (matches Library offline). */
    @Query(
        "SELECT * FROM tracks WHERE (title LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR artist LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR album LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR genre LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR path LIKE '%' || :query || '%' ESCAPE '\\') " +
            "AND (cached_file_path IS NOT NULL OR is_downloaded = 1) ORDER BY title ASC LIMIT 100",
    )
    suspend fun searchPlayableTracks(query: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE cached_file_path IS NOT NULL LIMIT :limit OFFSET :offset")
    suspend fun getCachedPaginated(offset: Int, limit: Int): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    suspend fun getTracksByIds(trackIds: List<String>): List<TrackEntity>

    /** Search-corpus size — densified catalog rows (ADR-0085). */
    @Query("SELECT COUNT(*) FROM tracks")
    suspend fun trackCountAll(): Int

    /**
     * FULL-heal search corpus (ADR-0108): drop densify ghosts whose Subsonic id
     * is no longer in album-track or genre caches. Keeps local-weight rows
     * (star / dislike / download / cache file / play_count / last_played_at).
     */
    @Query(
        """
        DELETE FROM tracks WHERE id NOT IN (
            SELECT id FROM cached_album_tracks
            UNION
            SELECT id FROM cached_genre_songs
        )
        AND starred_at IS NULL
        AND is_disliked = 0
        AND is_downloaded = 0
        AND cached_file_path IS NULL
        AND play_count = 0
        AND last_played_at IS NULL
        """,
    )
    suspend fun reconcileSearchCorpusAgainstCatalog(): Int

    /**
     * Upsert tracks from orphan/random densify without wiping cache/star columns.
     * Prefers existing album_id when already set (album-track sync wins).
     */
    @Transaction
    suspend fun upsertTracksPreserveCache(incoming: List<TrackEntity>) {
        if (incoming.isEmpty()) return
        val merged = ArrayList<TrackEntity>(incoming.size)
        val tagArrivals = ArrayList<TrackEntity>()
        for (chunk in incoming.chunked(SQLITE_IN_CHUNK)) {
            val existing = getTracksByIds(chunk.map { it.id }).associateBy { it.id }
            for (row in chunk) {
                val old = existing[row.id]
                merged.add(
                    if (old == null) {
                        if (row.rgTrackGain != null || row.rgAlbumGain != null) {
                            tagArrivals.add(row)
                        }
                        row
                    } else {
                        val tagsArrived =
                            row.rgTrackGain != null || row.rgAlbumGain != null
                        val hadTags = old.rgTrackGain != null || old.rgAlbumGain != null
                        val mergedRow = old.copy(
                            title = row.title.ifBlank { old.title },
                            artist = row.artist ?: old.artist,
                            album = row.album ?: old.album,
                            albumId = old.albumId ?: row.albumId,
                            artistId = old.artistId ?: row.artistId,
                            genre = row.genre?.takeIf { it.isNotBlank() } ?: old.genre,
                            durationSeconds = row.durationSeconds ?: old.durationSeconds,
                            trackNumber = row.trackNumber ?: old.trackNumber,
                            discNumber = row.discNumber ?: old.discNumber,
                            coverArtUrl = row.coverArtUrl ?: old.coverArtUrl,
                            suffix = row.suffix ?: old.suffix,
                            contentType = row.contentType ?: old.contentType,
                            bitrate = row.bitrate ?: old.bitrate,
                            path = row.path ?: old.path,
                            musicbrainzId = row.musicbrainzId ?: old.musicbrainzId,
                            // Prefer newly synced OpenSubsonic tags; keep existing when densify omits RG.
                            rgTrackGain = row.rgTrackGain ?: old.rgTrackGain,
                            rgAlbumGain = row.rgAlbumGain ?: old.rgAlbumGain,
                            rgTrackPeak = row.rgTrackPeak ?: old.rgTrackPeak,
                            rgAlbumPeak = row.rgAlbumPeak ?: old.rgAlbumPeak,
                            // Tags supersede offline LUFS fill (apply path already prefers tags).
                            rgLocalGain = if (tagsArrived) null else old.rgLocalGain,
                            rgLocalPeak = if (tagsArrived) null else old.rgLocalPeak,
                        )
                        // Patch live queue when tags newly appear or change.
                        if (tagsArrived && (
                                !hadTags ||
                                    mergedRow.rgTrackGain != old.rgTrackGain ||
                                    mergedRow.rgAlbumGain != old.rgAlbumGain
                                )
                        ) {
                            tagArrivals.add(mergedRow)
                        }
                        mergedRow
                    },
                )
            }
        }
        upsertAll(merged)
        if (tagArrivals.isNotEmpty()) {
            com.lucasdss.ftpmusic.app.playback.loudness.LoudnessQueuePatcher
                .onServerTagsMerged(tagArrivals)
        }
    }

    @Query("SELECT * FROM tracks WHERE musicbrainz_id = :mbid LIMIT 1")
    suspend fun getTrackByMbid(mbid: String): TrackEntity?

    @Query(
        """
        SELECT * FROM tracks
        WHERE LOWER(title) = LOWER(:title)
          AND LOWER(IFNULL(artist, '')) = LOWER(:artist)
        LIMIT 1
        """,
    )
    suspend fun getTrackByExactTitleArtist(title: String, artist: String): TrackEntity?

    /** ADR-0171: all exact title+artist hits for duration collision guard. */
    @Query(
        """
        SELECT * FROM tracks
        WHERE LOWER(title) = LOWER(:title)
          AND LOWER(IFNULL(artist, '')) = LOWER(:artist)
        """,
    )
    suspend fun getTracksByExactTitleArtist(title: String, artist: String): List<TrackEntity>

    /** Full scan for FTS rebuild only — not for UI. Joins album year for decade search. */
    @Query(
        """
        SELECT t.id AS id, t.title AS title, t.artist AS artist, t.album AS album,
               t.genre AS genre, t.path AS path, a.year AS year,
               t.musicbrainz_id AS musicbrainzId
        FROM tracks t
        LEFT JOIN cached_albums a ON t.album_id = a.id
        """,
    )
    suspend fun getAllTracksForSearchIndex(): List<TrackSearchIndexRow>

    /** Reactive watch over many tracks with ONE query — re-run on any `tracks`
     *  invalidation instead of one flow per track (album detail used to register
     *  2 flows per track: 200 flows for a 100-track album re-ran 200 SELECTs on
     *  every cache progress write). */
    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    fun watchTracksByIds(trackIds: List<String>): Flow<List<TrackEntity>>

    /** Full artist-view membership — Play All / Download All / catalog count. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        """,
    )
    suspend fun getAllTracksForArtistView(artistId: String, artistName: String): List<TrackEntity>

    @Query(
        """
        SELECT COUNT(*) FROM tracks t
        WHERE t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        """,
    )
    suspend fun countTracksForArtistView(artistId: String, artistName: String): Int

    /** Songs page 1 — title A–Z (legacy browse order). */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.title ASC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistView(artistId: String, artistName: String, limit: Int): List<TrackEntity>

    /** Next Songs page after composite (title, id) keyset — id tiebreak for duplicate titles. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE (
            t.title > :cursorTitle
            OR (t.title = :cursorTitle AND t.id > :cursorId)
        ) AND t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.title ASC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistViewAfter(
        artistId: String,
        artistName: String,
        cursorTitle: String,
        cursorId: String,
        limit: Int,
    ): List<TrackEntity>

    /** Songs page 1 — title Z–A. `id ASC` is the keyset tiebreak. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.title DESC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistViewByTitleDesc(artistId: String, artistName: String, limit: Int): List<TrackEntity>

    /** Next title Z–A page: `title < cursor OR (title = cursor AND id > cursor)`. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE (
            t.title < :cursorTitle
            OR (t.title = :cursorTitle AND t.id > :cursorId)
        ) AND t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.title DESC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistViewAfterByTitleDesc(
        artistId: String,
        artistName: String,
        cursorTitle: String,
        cursorId: String,
        limit: Int,
    ): List<TrackEntity>

    /** Songs page 1 — most played first, then title BINARY asc, id asc. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.play_count DESC, t.title ASC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistViewByPlayCountDesc(
        artistId: String,
        artistName: String,
        limit: Int,
    ): List<TrackEntity>

    /** Next most-played page. Cursor comes from the raw page's last row. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE (
            t.play_count < :cursorPlayCount
            OR (t.play_count = :cursorPlayCount AND t.title > :cursorTitle)
            OR (
                t.play_count = :cursorPlayCount
                AND t.title = :cursorTitle
                AND t.id > :cursorId
            )
        ) AND t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.play_count DESC, t.title ASC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistViewAfterByPlayCountDesc(
        artistId: String,
        artistName: String,
        cursorPlayCount: Int,
        cursorTitle: String,
        cursorId: String,
        limit: Int,
    ): List<TrackEntity>

    /** Songs page 1 — least played first. Only the play_count comparison flips. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.play_count ASC, t.title ASC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistViewByPlayCountAsc(
        artistId: String,
        artistName: String,
        limit: Int,
    ): List<TrackEntity>

    /** Next least-played page. Only the play_count comparison flips. */
    @Query(
        """
        SELECT t.* FROM tracks t
        WHERE (
            t.play_count > :cursorPlayCount
            OR (t.play_count = :cursorPlayCount AND t.title > :cursorTitle)
            OR (
                t.play_count = :cursorPlayCount
                AND t.title = :cursorTitle
                AND t.id > :cursorId
            )
        ) AND t.id IN (
        """ + ARTIST_VIEW_MEMBERSHIP_SQL + """
        )
        ORDER BY t.play_count ASC, t.title ASC, t.id ASC LIMIT :limit
        """,
    )
    suspend fun getTracksForArtistViewAfterByPlayCountAsc(
        artistId: String,
        artistName: String,
        cursorPlayCount: Int,
        cursorTitle: String,
        cursorId: String,
        limit: Int,
    ): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE album_id IN (:albumIds)")
    suspend fun getTracksByAlbumIds(albumIds: List<String>): List<TrackEntity>

    /**
     * N11-3 purge guard: an album containing a pinned download must never be
     * removed from the library (the files would remain on disk with no row).
     */
    @Query("SELECT COUNT(*) FROM tracks WHERE album_id = :albumId AND is_downloaded = 1")
    suspend fun countDownloadedTracksInAlbum(albumId: String): Int

    /** Diagnostic: local-weight rows preserved by the corpus reconcile. */
    @Query(
        "SELECT COUNT(*) FROM tracks WHERE album_id = :albumId " +
            "AND (cached_file_path IS NOT NULL OR is_downloaded = 1)",
    )
    suspend fun countCachedTracksInAlbum(albumId: String): Int

    /** All tracks for a genre — used for local-first Daily Mix generation. */
    @Query("SELECT * FROM tracks WHERE genre = :genre")
    suspend fun getTracksByGenre(genre: String): List<TrackEntity>

    /** Paged genre tracks for Android Auto browse (ADR-0131). */
    @Query(
        "SELECT * FROM tracks WHERE genre = :genre ORDER BY title ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun getTracksByGenrePaged(genre: String, limit: Int, offset: Int): List<TrackEntity>

    // ── v47/v51/v52: Custom Daily Mix source pools (disliked tracks + parent
    //    album/artist ledger flags excluded at SQL; id-only for AND intersect) ──

    @Query(
        "SELECT t.id FROM tracks t " +
            "LEFT JOIN albums a ON t.album_id = a.id " +
            "LEFT JOIN artists ar ON t.artist_id = ar.id " +
            "WHERE t.genre = :genre AND t.is_disliked = 0 " +
            "AND COALESCE(a.is_disliked, 0) = 0 " +
            "AND COALESCE(ar.is_disliked, 0) = 0",
    )
    suspend fun getMixTrackIdsByGenre(genre: String): List<String>

    /** Decade pool ids: album-year range. Uses the tracks.album_id index
     *  joined to the albums ledger (PK lookup). Disliked albums excluded. */
    @Query(
        "SELECT t.id FROM tracks t JOIN albums a ON t.album_id = a.id " +
            "WHERE a.year BETWEEN :minYear AND :maxYear AND t.is_disliked = 0 " +
            "AND a.is_disliked = 0",
    )
    suspend fun getMixTrackIdsByYearRange(minYear: Int, maxYear: Int): List<String>

    @Query(
        "SELECT t.id FROM tracks t " +
            "LEFT JOIN albums a ON t.album_id = a.id " +
            "LEFT JOIN artists ar ON t.artist_id = ar.id " +
            "WHERE t.artist_id IN (:artistIds) AND t.is_disliked = 0 " +
            "AND COALESCE(a.is_disliked, 0) = 0 " +
            "AND COALESCE(ar.is_disliked, 0) = 0",
    )
    suspend fun getMixTrackIdsByArtistIds(artistIds: List<String>): List<String>

    /** Name fallback for tracks missing an artist_id (legacy rows). */
    @Query(
        "SELECT t.id FROM tracks t " +
            "LEFT JOIN albums a ON t.album_id = a.id " +
            "WHERE t.artist_id IS NULL AND t.artist IN (:artistNames) AND t.is_disliked = 0 " +
            "AND COALESCE(a.is_disliked, 0) = 0",
    )
    suspend fun getMixTrackIdsByArtistNames(artistNames: List<String>): List<String>

    /**
     * Filter-on-read / pre-hydrate: keep only playable mix candidates among
     * [ids] (not track-disliked; album/artist ledger not disliked). Order of
     * [ids] is not preserved — caller reorders.
     */
    @Query(
        "SELECT t.id FROM tracks t " +
            "LEFT JOIN albums a ON t.album_id = a.id " +
            "LEFT JOIN artists ar ON t.artist_id = ar.id " +
            "WHERE t.id IN (:ids) AND t.is_disliked = 0 " +
            "AND COALESCE(a.is_disliked, 0) = 0 " +
            "AND COALESCE(ar.is_disliked, 0) = 0",
    )
    suspend fun filterMixPlayableIds(ids: List<String>): List<String>

    /** Random tracks with NO genre assigned — used as supplemental diversity for
     *  Daily Mix generation (gap filler after the genre-filtered primary pool). */
    @Query("SELECT * FROM tracks WHERE genre IS NULL OR genre = '' ORDER BY RANDOM() LIMIT :limit")
    suspend fun getTracksWithoutGenre(limit: Int = 50): List<TrackEntity>

    @Query("SELECT cached_file_path, is_downloaded FROM tracks WHERE id = :trackId")
    fun watchCacheStatus(trackId: String): Flow<CacheStatusRow>

    @Suppress("ConstructorParameterNaming")
    data class CacheStatusRow(val cached_file_path: String?, val is_downloaded: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(track: TrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Update
    suspend fun update(track: TrackEntity)

    @Query(
        "UPDATE tracks SET play_count = MIN(play_count + 1, 2147483647), last_played_at = :timestamp WHERE id = :trackId",
    )
    suspend fun incrementPlayCount(trackId: String, timestamp: Long = System.currentTimeMillis())

    /**
     * ADR-0166 first-setup seed: raise local play_count / last_played_at to at
     * least the server aggregates without lowering either.
     */
    @Query(
        """
        UPDATE tracks SET
          play_count = MAX(play_count, :serverPlayCount),
          last_played_at = CASE
            WHEN :serverPlayDate IS NULL THEN last_played_at
            WHEN last_played_at IS NULL THEN :serverPlayDate
            WHEN last_played_at < :serverPlayDate THEN :serverPlayDate
            ELSE last_played_at
          END
        WHERE id = :trackId
        """,
    )
    suspend fun mergeServerPlayStats(trackId: String, serverPlayCount: Int, serverPlayDate: Long?)

    @Query("SELECT COUNT(*) FROM tracks WHERE is_downloaded = 1")
    suspend fun getDownloadedCount(): Int

    /** Explicit download track ids — config backup manifest download intent. */
    @Query("SELECT id FROM tracks WHERE is_downloaded = 1")
    suspend fun getDownloadedTrackIds(): List<String>

    /** Explicit downloads (never-evicted) — Downloads screen + Auto Offline node. */
    @Query(
        "SELECT * FROM tracks WHERE is_downloaded = 1 ORDER BY title ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun getDownloadedPaged(limit: Int, offset: Int): List<TrackEntity>

    /** Clear stale cache path when file missing on disk (keep is_downloaded for re-fetch). */
    @Query(
        "UPDATE tracks SET cached_file_path = NULL, cache_size_bytes = NULL, " +
            "is_auto_cached = 0, cached_format = NULL, download_quality = NULL WHERE id = :trackId",
    )
    suspend fun clearStaleCachePath(trackId: String)

    /**
     * Restore download intent after backup import (spans missing).
     * Nulls absolute paths so Cast/offline heal re-queue can refill SimpleCache.
     */
    @Query(
        "UPDATE tracks SET is_downloaded = 1, is_auto_cached = 0, " +
            "cached_file_path = NULL, cache_size_bytes = NULL, " +
            "cached_format = NULL, download_quality = NULL WHERE id = :trackId",
    )
    suspend fun markDownloadIntent(trackId: String)

    // ── MET-9: targeted cache-column writes ─────────────────────────────────
    // CacheService must never read-copy the whole TrackEntity: a concurrent
    // incrementPlayCount()/star/dislike write would be clobbered. These
    // statements touch cache columns only and are atomic at the SQL level.

    /** Mark a fully cached payload as an explicit download (wins over auto-cache). */
    @Query(
        "UPDATE tracks SET cached_file_path = :path, cache_size_bytes = :size, " +
            "cached_at = :cachedAt, is_downloaded = 1, is_auto_cached = 0, " +
            "cached_format = :cachedFormat, download_quality = :downloadQuality " +
            "WHERE id = :trackId",
    )
    suspend fun markCachedAsDownload(
        trackId: String,
        path: String?,
        size: Int?,
        cachedAt: Long,
        cachedFormat: String? = null,
        downloadQuality: String? = null,
    )

    /** Mark a cached payload as auto-cache; preserves an existing explicit download. */
    @Query(
        "UPDATE tracks SET cached_file_path = :path, cache_size_bytes = :size, " +
            "cached_at = :cachedAt, " +
            "is_auto_cached = CASE WHEN is_downloaded = 1 THEN 0 ELSE 1 END, " +
            "cached_format = CASE WHEN is_downloaded = 1 THEN cached_format ELSE :cachedFormat END, " +
            "download_quality = CASE WHEN is_downloaded = 1 THEN download_quality ELSE :downloadQuality END " +
            "WHERE id = :trackId",
    )
    suspend fun markCachedAsAuto(
        trackId: String,
        path: String?,
        size: Int?,
        cachedAt: Long,
        cachedFormat: String? = null,
        downloadQuality: String? = null,
    )

    /**
     * ADR-0197: an auto-cache stream payload replaced a poison explicit
     * download span. The new bytes are stream-quality, so atomically drop the
     * stale download flags/quality/format and record the real auto-cache one.
     */
    @Query(
        "UPDATE tracks SET cached_file_path = :path, cache_size_bytes = :size, " +
            "cached_at = :cachedAt, is_downloaded = 0, is_auto_cached = 1, " +
            "cached_format = :cachedFormat, download_quality = :downloadQuality " +
            "WHERE id = :trackId",
    )
    suspend fun markCachedAsAutoReplacingDownload(
        trackId: String,
        path: String?,
        size: Int?,
        cachedAt: Long,
        cachedFormat: String? = null,
        downloadQuality: String? = null,
    )

    /** Clear all cache state (poison payload, stale span, removed download). */
    @Query(
        "UPDATE tracks SET cached_file_path = NULL, cache_size_bytes = NULL, " +
            "is_auto_cached = 0, is_downloaded = 0, " +
            "download_quality = NULL, cached_format = NULL WHERE id = :trackId",
    )
    suspend fun clearCacheState(trackId: String)

    /** Clear auto-cache state only; explicit downloads are filtered by the caller. */
    @Query(
        "UPDATE tracks SET cached_file_path = NULL, cache_size_bytes = NULL, " +
            "is_auto_cached = 0, cached_format = NULL, download_quality = NULL WHERE id = :trackId",
    )
    suspend fun clearAutoCacheState(trackId: String)

    /** Clear an explicit download without touching local-weight columns. */
    @Query(
        "UPDATE tracks SET cached_file_path = NULL, cache_size_bytes = NULL, " +
            "is_downloaded = 0, is_auto_cached = 0, " +
            "download_quality = NULL, cached_format = NULL WHERE id = :trackId",
    )
    suspend fun clearDownloadState(trackId: String)

    /**
     * Promote an auto-cache or stream-only playable span to an explicit download.
     * ADR-0197: stream spans from ExoPlayer have is_auto_cached = 0, so the guard
     * only requires the row still not be a download; CacheService verifies the
     * span is still playable after the update and rolls back if it vanished.
     * Invalid/missing recorded levels are normalised to [level].
     */
    @Query(
        "UPDATE tracks SET is_downloaded = 1, is_auto_cached = 0, " +
            "download_quality = CASE WHEN download_quality IN ('original','high','standard','saver') " +
            "THEN download_quality ELSE :level END " +
            "WHERE id = :trackId AND is_downloaded = 0",
    )
    suspend fun promoteAutoCacheToDownload(trackId: String, level: String? = null): Int

    /**
     * ADR-0197: stream-only ExoPlayer spans have no Room cache columns. Fill
     * the promoted row's path/size/codec/timestamp from the actual span file so
     * Downloads shows codec · size and cache reconciliation sees the row.
     * Existing recorded format/timestamp win when already set.
     */
    @Query(
        "UPDATE tracks SET cached_file_path = :path, cache_size_bytes = :size, " +
            "cached_format = COALESCE(:cachedFormat, cached_format), " +
            "cached_at = COALESCE(cached_at, :cachedAt) " +
            "WHERE id = :trackId AND is_downloaded = 1",
    )
    suspend fun recordPromotedSpanMetadata(
        trackId: String,
        path: String?,
        size: Int?,
        cachedFormat: String?,
        cachedAt: Long,
    )
}

@Dao
interface SessionStateDao {
    @Query("SELECT * FROM session_state WHERE id = 1")
    suspend fun get(): SessionStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: SessionStateEntity)

    @Query("DELETE FROM session_state WHERE id = 1")
    suspend fun clear()
}

@Dao
interface CacheQueueDao {
    @Query(
        "SELECT * FROM cache_queue_items WHERE priority = :priority AND status = 'pending' ORDER BY created_at DESC LIMIT 1",
    )
    suspend fun getNextPendingByPriority(priority: Int): CacheQueueItemEntity?

    @Query("UPDATE cache_queue_items SET downloaded_bytes = :downloaded, total_bytes = :total WHERE id = :id")
    suspend fun updateProgress(id: Int, downloaded: Long, total: Long)

    @Query("UPDATE cache_queue_items SET priority = :priority WHERE id = :id")
    suspend fun updatePriority(id: Int, priority: Int)

    @Query("UPDATE cache_queue_items SET is_download = 1 WHERE id = :id")
    suspend fun markAsDownload(id: Int)

    @Query("SELECT * FROM cache_queue_items WHERE track_id = :trackId ORDER BY id DESC LIMIT 1")
    suspend fun getByTrackId(trackId: String): CacheQueueItemEntity?

    @Query("SELECT * FROM cache_queue_items WHERE track_id = :trackId ORDER BY id DESC LIMIT 1")
    fun watchByTrackId(trackId: String): Flow<List<CacheQueueItemEntity>>

    /** Reactive watch over many queue rows with ONE query (see TrackDao.watchTracksByIds). */
    @Query("SELECT * FROM cache_queue_items WHERE track_id IN (:trackIds)")
    fun watchByTrackIds(trackIds: List<String>): Flow<List<CacheQueueItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: CacheQueueItemEntity)

    /** Atomic enqueue: INSERT OR IGNORE returns -1 when a row for this track
     *  already exists (unique index on track_id), making concurrent enqueues
     *  for the same track safe. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(item: CacheQueueItemEntity): Long

    @Query("UPDATE cache_queue_items SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Int, status: String)

    @Query("SELECT COUNT(*) FROM cache_queue_items WHERE status = 'pending'")
    suspend fun pendingCount(): Int

    @Query("SELECT * FROM cache_queue_items ORDER BY id DESC")
    fun getAllFlow(): Flow<List<CacheQueueItemEntity>>

    @Query("DELETE FROM cache_queue_items WHERE status = :status")
    suspend fun deleteByStatus(status: String)

    @Query("DELETE FROM cache_queue_items")
    suspend fun deleteAll()

    @Query("UPDATE cache_queue_items SET status = 'pending' WHERE status = 'processing'")
    suspend fun resetProcessingToPending()

    @Query("UPDATE cache_queue_items SET retry_count = :count WHERE id = :id")
    suspend fun updateRetryCount(id: Int, count: Int)

    @Query("UPDATE cache_queue_items SET requested_quality = :quality WHERE id = :id")
    suspend fun updateRequestedQuality(id: Int, quality: String?)

    /** ADR-0197: keep the request URL in sync with a re-pinned quality. */
    @Query("UPDATE cache_queue_items SET remote_url = :url WHERE id = :id")
    suspend fun updateRemoteUrl(id: Int, url: String)

    /** One-shot read for the Downloads screen in-flight level subtitle (ADR-0197). */
    @Query("SELECT * FROM cache_queue_items WHERE track_id IN (:trackIds)")
    suspend fun getByTrackIds(trackIds: List<String>): List<CacheQueueItemEntity>

    /**
     * Re-download an existing queue row at [quality] (ADR-0197): reset status /
     * retries, pin as download, store the requested level, new URL, fresh
     * created_at (used for durationMs + reconnect ordering). Tracks row is
     * untouched until the worker imports the new span. A row currently being
     * processed keeps `processing`; the worker detects the changed request and
     * re-queues it without a concurrent second writer.
     */
    @Query(
        "UPDATE cache_queue_items SET " +
            "status = CASE WHEN status = 'processing' THEN 'processing' ELSE 'pending' END, " +
            "retry_count = 0, priority = :priority, is_download = 1, requested_quality = :quality, " +
            "remote_url = :url, created_at = :now WHERE id = :id",
    )
    suspend fun resetForDownload(id: Int, priority: Int, quality: String, url: String, now: Long)
}

// ── Genre DAO ──────────────────────────────────────────────────────────────────

@Dao
interface GenreDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(genres: List<GenreEntity>)

    @Query("SELECT * FROM genres ORDER BY song_count DESC")
    suspend fun getAllByPopularity(): List<GenreEntity>

    @Query(
        "SELECT * FROM genres WHERE name LIKE '%' || :query || '%' ESCAPE '\\' " +
            "ORDER BY song_count DESC LIMIT 50",
    )
    suspend fun searchGenres(query: String): List<GenreEntity>

    @Query("SELECT * FROM genres WHERE name IN (:names)")
    suspend fun getGenresByNames(names: List<String>): List<GenreEntity>

    /**
     * Latest play per genre. `ORDER BY last_played_at` without `GROUP BY` is not
     * recency: one listening session then fills the whole limit with that genre.
     * Cap matches [com.lucasdss.ftpmusic.app.ui.library.HOME_TUNED_IN_LIMIT].
     */
    @Query(
        "SELECT t.genre FROM tracks t " +
            "WHERE t.genre IS NOT NULL AND t.genre != '' AND t.play_count > 0 " +
            "GROUP BY t.genre " +
            "ORDER BY MAX(t.last_played_at) DESC " +
            "LIMIT 8",
    )
    suspend fun getRecentlyPlayedGenres(): List<String>
}

// --- Queue DAO ---

@Dao
interface QueueDao {
    @Query("SELECT * FROM queue_items ORDER BY position ASC")
    fun getAll(): Flow<List<QueueItemEntity>>

    @Query("SELECT * FROM queue_items ORDER BY position ASC")
    suspend fun getAllOnce(): List<QueueItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: QueueItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<QueueItemEntity>)

    @Query("DELETE FROM queue_items WHERE position = :position")
    suspend fun deleteAt(position: Int)

    @Query("UPDATE queue_items SET position = position - 1 WHERE position > :after")
    suspend fun shiftPositionsDown(after: Int)

    @Query("UPDATE queue_items SET position = position + 1 WHERE position >= :from")
    suspend fun shiftPositionsUp(from: Int)

    @Query("UPDATE queue_items SET position = :newPosition WHERE track_id = :trackId AND position = :oldPosition")
    suspend fun movePosition(trackId: String, oldPosition: Int, newPosition: Int)

    @Query("DELETE FROM queue_items")
    suspend fun clear()

    @Query("SELECT * FROM queue_state WHERE id = 1")
    suspend fun getState(): QueueStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: QueueStateEntity)

    /** Position-only state update in ONE transaction — read-modify-write cannot
     *  interleave with [replaceAllAndState], so a stale index can never be
     *  written over a fresh queue replace. */
    @Transaction
    suspend fun savePositionOnly(index: Int, positionMs: Long) {
        val current = getState() ?: QueueStateEntity()
        saveState(current.copy(currentIndex = index, positionMs = positionMs))
    }

    /** Sleep / play / repeat / shuffle extras without clobbering index/position. */
    @Transaction
    suspend fun savePlaybackExtras(
        sleepTimerEndMs: Long,
        isPlaying: Boolean,
        repeatMode: Int,
        shuffleEnabled: Boolean,
    ) {
        val current = getState() ?: QueueStateEntity()
        saveState(
            current.copy(
                sleepTimerEndMs = sleepTimerEndMs,
                isPlaying = isPlaying,
                repeatMode = repeatMode,
                shuffleEnabled = shuffleEnabled,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    @Transaction
    suspend fun atomicReplace(items: List<QueueItemEntity>) {
        clear()
        insertAll(items)
    }

    /** Atomically replace queue items AND the state row in ONE transaction.
     *  Previously these were two transactions — a concurrent savePositionOnly
     *  could interleave and persist items from save-A with state from save-B
     *  (restored queue starts at the wrong track). */
    @Transaction
    suspend fun replaceAllAndState(items: List<QueueItemEntity>, state: QueueStateEntity) {
        clear()
        insertAll(items)
        saveState(state)
    }

    @Query("SELECT COUNT(*) FROM queue_items")
    suspend fun count(): Int
}

// ── Lyrics Cache DAO ──────────────────────────────────────────────────────────────

@Dao
interface LyricsCacheDao {
    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun get(trackId: String): LyricsCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: LyricsCacheEntity)

    @Query("DELETE FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun delete(trackId: String)

    @Query("SELECT COUNT(*) FROM lyrics_cache")
    suspend fun count(): Int

    @Query("SELECT * FROM lyrics_cache")
    suspend fun getAll(): List<LyricsCacheEntity>

    @Query("SELECT * FROM lyrics_cache WHERE trackId IN (:ids)")
    suspend fun getByTrackIds(ids: List<String>): List<LyricsCacheEntity>
}

// ── Playlist DAO ────────────────────────────────────────────────────────────────

@Dao
interface PlaylistDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(playlists: List<PlaylistEntity>)

    @Query("SELECT * FROM playlists ORDER BY name ASC")
    suspend fun getAll(): List<PlaylistEntity>

    /** Active sync conflicts for the AppHeader issue tray (ADR-0120). */
    @Query(
        "SELECT * FROM playlists WHERE is_conflicted = 1 ORDER BY name ASC",
    )
    fun observeConflicted(): kotlinx.coroutines.flow.Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun getById(id: String): PlaylistEntity?

    /** Clear a resolved sync conflict without replacing the playlist row. */
    @Query(
        "UPDATE playlists SET is_conflicted = 0, conflict_message = NULL, updated_at = :updatedAt " +
            "WHERE id = :id",
    )
    suspend fun clearConflict(id: String, updatedAt: Long = System.currentTimeMillis())

    @Query("SELECT * FROM playlists WHERE id IN (:ids)")
    suspend fun getPlaylistsByIds(ids: List<String>): List<PlaylistEntity>

    @Query(
        "SELECT * FROM playlists WHERE name LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR comment LIKE '%' || :query || '%' ESCAPE '\\' ORDER BY name ASC LIMIT 50",
    )
    suspend fun searchPlaylists(query: String): List<PlaylistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEntries(entries: List<PlaylistEntryEntity>)

    @Query("SELECT * FROM playlist_entries WHERE playlist_id = :playlistId ORDER BY position ASC")
    suspend fun getEntries(playlistId: String): List<PlaylistEntryEntity>

    @Query("DELETE FROM playlist_entries WHERE playlist_id = :playlistId")
    suspend fun clearEntries(playlistId: String)

    @Transaction
    suspend fun replaceEntries(playlistId: String, entries: List<PlaylistEntryEntity>) {
        clearEntries(playlistId)
        upsertEntries(entries)
    }

    /** Atomic import/refresh write: playlist metadata + entries land together. */
    @Transaction
    suspend fun upsertImportedPlaylist(playlist: PlaylistEntity, entries: List<PlaylistEntryEntity>) {
        upsertAll(listOf(playlist))
        clearEntries(playlist.id)
        if (entries.isNotEmpty()) upsertEntries(entries)
    }

    /**
     * Atomic compare-and-replace for server refresh/sync snapshots. Re-reads
     * the entries inside the transaction and leaves them untouched when a
     * local mutation landed after the caller's snapshot check.
     */
    @Transaction
    suspend fun upsertImportedPlaylistIfUnchanged(
        playlist: PlaylistEntity,
        entries: List<PlaylistEntryEntity>,
        expectedEntries: List<PlaylistEntryEntity>,
    ): Boolean {
        val current = getEntries(playlist.id)
        if (current.map { it.trackId to it.position } !=
            expectedEntries.map { it.trackId to it.position }
        ) {
            return false
        }
        upsertImportedPlaylist(playlist, entries)
        return true
    }

    @Transaction
    suspend fun addTracksToPlaylist(playlistId: String, trackIds: List<String>): Int {
        val existingEntries = getEntries(playlistId)
        val existingIds = existingEntries.map { it.trackId }.toSet()
        val newTrackIds = trackIds.filter { it !in existingIds }
        if (newTrackIds.isEmpty()) return existingEntries.size
        val nextPosition = (existingEntries.maxOfOrNull { it.position } ?: -1) + 1
        val newEntries = newTrackIds.mapIndexed { idx, tid ->
            PlaylistEntryEntity(playlistId = playlistId, trackId = tid, position = nextPosition + idx)
        }
        upsertEntries(newEntries)
        val pendingCount = try {
            pendingEntryCount(playlistId)
        } catch (_: Exception) {
            0
        }
        val newCount = existingEntries.size + newTrackIds.size + pendingCount
        val meta = getById(playlistId)
        if (meta != null) {
            upsertAll(listOf(meta.copy(trackCount = newCount, updatedAt = System.currentTimeMillis())))
        }
        return newCount
    }

    @Query("SELECT COUNT(*) FROM playlist_pending_entries WHERE playlist_id = :playlistId")
    suspend fun pendingEntryCount(playlistId: String): Int

    @Query(
        "UPDATE playlists SET track_count = " +
            "(SELECT COUNT(*) FROM playlist_entries WHERE playlist_id = :id) + " +
            "(SELECT COUNT(*) FROM playlist_pending_entries WHERE playlist_id = :id), " +
            "updated_at = :updatedAt WHERE id = :id",
    )
    suspend fun recomputeTrackCount(id: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE playlists SET track_count = :trackCount, updated_at = :updatedAt WHERE id = :id")
    suspend fun setTrackCount(id: String, trackCount: Int, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM playlist_entries WHERE playlist_id = :playlistId AND track_id = :trackId")
    suspend fun removeEntry(playlistId: String, trackId: String)

    /** Re-point entries written under a temp local id to the server-assigned id
     *  (create flush remap). Prevents orphaned entries when tracks are added to
     *  a playlist before its create change is flushed. */
    @Query("UPDATE playlist_entries SET playlist_id = :newId WHERE playlist_id = :oldId")
    suspend fun remapEntries(oldId: String, newId: String)

    @Query("SELECT COUNT(*) FROM playlists")
    suspend fun count(): Int

    @Query(
        "UPDATE playlists SET fixed_cover_kind = :kind, fixed_cover_value = :value, " +
            "updated_at = :updatedAt WHERE id = :id",
    )
    suspend fun updateFixedCover(id: String, kind: String?, value: String?, updatedAt: Long)

    @Query(
        "UPDATE playlists SET fixed_cover_kind = NULL, fixed_cover_value = NULL, " +
            "updated_at = :updatedAt WHERE fixed_cover_kind = 'local' AND fixed_cover_value = :relativePath",
    )
    suspend fun clearPointersTo(relativePath: String, updatedAt: Long = System.currentTimeMillis())

    @Query(
        "SELECT COUNT(*) FROM playlists WHERE fixed_cover_kind = 'local' AND fixed_cover_value = :relativePath",
    )
    suspend fun countPointersTo(relativePath: String): Int
}

// ── Playlist pending entries (ADR-0171 external import) ────────────────────────

@Dao
interface PlaylistPendingEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<PlaylistPendingEntryEntity>)

    @Query(
        "SELECT * FROM playlist_pending_entries WHERE playlist_id = :playlistId " +
            "ORDER BY position ASC",
    )
    suspend fun getByPlaylist(playlistId: String): List<PlaylistPendingEntryEntity>

    @Query(
        "SELECT * FROM playlist_pending_entries WHERE matched_local_id IS NULL " +
            "ORDER BY playlist_id ASC, position ASC",
    )
    suspend fun getAllUnresolved(): List<PlaylistPendingEntryEntity>

    @Query("SELECT COUNT(*) FROM playlist_pending_entries WHERE playlist_id = :playlistId")
    suspend fun countForPlaylist(playlistId: String): Int

    @Query("SELECT * FROM playlist_pending_entries WHERE id = :id")
    suspend fun getById(id: String): PlaylistPendingEntryEntity?

    @Query("DELETE FROM playlist_pending_entries WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM playlist_pending_entries WHERE playlist_id = :playlistId")
    suspend fun deleteByPlaylistId(playlistId: String)

    @Query(
        "UPDATE playlist_pending_entries SET playlist_id = :newId WHERE playlist_id = :oldId",
    )
    suspend fun remapPlaylistId(oldId: String, newId: String)
}

// ── Pending Playlist Changes DAO ────────────────────────────────────────────────

@Dao
interface PendingPlaylistChangeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(change: PendingPlaylistChangeEntity)

    @Query("SELECT * FROM pending_playlist_changes WHERE flushed = 0 ORDER BY created_at ASC, id ASC")
    suspend fun getPending(): List<PendingPlaylistChangeEntity>

    @Query("UPDATE pending_playlist_changes SET flushed = 1 WHERE id = :id")
    suspend fun markFlushed(id: Int)

    @Query("DELETE FROM pending_playlist_changes WHERE id = :id")
    suspend fun delete(id: Int)

    @Query("SELECT COUNT(*) FROM pending_playlist_changes WHERE flushed = 0")
    suspend fun pendingCount(): Int

    @Query("DELETE FROM pending_playlist_changes WHERE flushed = 1 AND created_at < :cutoff")
    suspend fun deleteFlushedOlderThan(cutoff: Long)

    @Query("SELECT COUNT(*) FROM pending_playlist_changes WHERE flushed = 0 AND playlist_id = :playlistId")
    suspend fun pendingCountForPlaylist(playlistId: String): Int

    @Query(
        "SELECT DISTINCT change_type FROM pending_playlist_changes " +
            "WHERE playlist_id = :playlistId AND flushed = 0",
    )
    suspend fun pendingTypesForPlaylist(playlistId: String): List<String>

    @Query("DELETE FROM pending_playlist_changes WHERE playlist_id = :playlistId AND flushed = 0")
    suspend fun deletePendingForPlaylist(playlistId: String)

    @Query("UPDATE pending_playlist_changes SET playlist_id = :newId WHERE playlist_id = :oldId AND flushed = 0")
    suspend fun remapPlaylistId(oldId: String, newId: String)
}

// ── Cached Metadata DAO ────────────────────────────────────────────────────────

@Dao
interface CachedMetadataDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlbums(albums: List<CachedAlbumEntity>)

    /**
     * Insert albums missing from cache only. Preserves enrichment columns
     * on existing rows — unlike [upsertAlbums] REPLACE. Used by Library
     * album list so thumbs can ensure ledger rows for API-visible albums.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlbumsIgnore(albums: List<CachedAlbumEntity>)

    @Query("DELETE FROM cached_albums")
    suspend fun clearAlbums()

    @Query("DELETE FROM cached_albums WHERE id NOT IN (:ids)")
    suspend fun deleteAlbumsNotIn(ids: List<String>)

    /**
     * Upsert albums while preserving enrichment columns (notes, MBID, public
     * rating) when the incoming row leaves them null/blank. Sync path uses
     * this so DELTA/FULL catalog refresh does not wipe ADR-0079 enrich data.
     */
    @Transaction
    suspend fun upsertAlbumsPreserveEnrich(albums: List<CachedAlbumEntity>) {
        if (albums.isEmpty()) return
        val merged = ArrayList<CachedAlbumEntity>(albums.size)
        for (chunk in albums.chunked(SQLITE_IN_CHUNK)) {
            val existing = getAlbumsByIds(chunk.map { it.id }).associateBy { it.id }
            for (incoming in chunk) {
                val old = existing[incoming.id]
                merged.add(
                    if (old == null) {
                        incoming
                    } else {
                        incoming.copy(
                            notes = incoming.notes?.takeIf { it.isNotBlank() } ?: old.notes,
                            musicbrainzId = incoming.musicbrainzId?.takeIf { it.isNotBlank() }
                                ?: old.musicbrainzId,
                            publicRating = incoming.publicRating ?: old.publicRating,
                            publicRatingVotes = incoming.publicRatingVotes ?: old.publicRatingVotes,
                        )
                    },
                )
            }
        }
        upsertAlbums(merged)
    }

    /**
     * FULL heal: delete albums absent from [albums], then upsert-preserve.
     * Avoids clear+replace wiping enrich columns (ADR-0085).
     */
    @Transaction
    suspend fun replaceAlbumsDiffPreserveEnrich(albums: List<CachedAlbumEntity>) {
        if (albums.isEmpty()) {
            clearAlbums()
            return
        }
        deleteAlbumsNotInChunked(albums.map { it.id })
        upsertAlbumsPreserveEnrich(albums)
    }

    @Query("SELECT id FROM cached_albums")
    suspend fun getAllAlbumIds(): List<String>

    @Query("DELETE FROM cached_albums WHERE id IN (:ids)")
    suspend fun deleteAlbumsByIds(ids: List<String>)

    @Transaction
    suspend fun deleteAlbumsNotInChunked(keepIds: List<String>) {
        if (keepIds.isEmpty()) {
            clearAlbums()
            return
        }
        if (keepIds.size <= SQLITE_IN_CHUNK) {
            deleteAlbumsNotIn(keepIds)
            return
        }
        val keep = keepIds.toHashSet()
        val toDelete = getAllAlbumIds().filter { it !in keep }
        for (chunk in toDelete.chunked(SQLITE_IN_CHUNK)) {
            if (chunk.isNotEmpty()) deleteAlbumsByIds(chunk)
        }
    }

    /** Atomically clear and replace all albums — no empty window for concurrent queries. */
    @Transaction
    suspend fun replaceAlbums(albums: List<CachedAlbumEntity>) {
        clearAlbums()
        upsertAlbums(albums)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtists(artists: List<CachedArtistEntity>)

    /**
     * Insert artists missing from cache only. Preserves enrichment columns
     * (MBID, public rating, similar artists) on existing rows — unlike
     * [upsertArtists] REPLACE. Used by Library artist list so thumbs can
     * ensure ledger rows for API-visible artists before metadata sync.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertArtistsIgnore(artists: List<CachedArtistEntity>)

    @Query("DELETE FROM cached_artists")
    suspend fun clearArtists()

    @Query("DELETE FROM cached_artists WHERE id NOT IN (:ids)")
    suspend fun deleteArtistsNotIn(ids: List<String>)

    /**
     * Upsert artists preserving biography / aliases / tags / MBID / similar JSON
     * when incoming leaves them blank.
     */
    @Transaction
    suspend fun upsertArtistsPreserveEnrich(artists: List<CachedArtistEntity>) {
        if (artists.isEmpty()) return
        val merged = ArrayList<CachedArtistEntity>(artists.size)
        for (chunk in artists.chunked(SQLITE_IN_CHUNK)) {
            val existing = getArtistsByIds(chunk.map { it.id }).associateBy { it.id }
            for (incoming in chunk) {
                val old = existing[incoming.id]
                merged.add(
                    if (old == null) {
                        incoming
                    } else {
                        incoming.copy(
                            biography = incoming.biography?.takeIf { it.isNotBlank() } ?: old.biography,
                            searchAliases = incoming.searchAliases?.takeIf { it.isNotBlank() }
                                ?: old.searchAliases,
                            searchTags = incoming.searchTags?.takeIf { it.isNotBlank() }
                                ?: old.searchTags,
                            musicbrainzId = incoming.musicbrainzId?.takeIf { it.isNotBlank() }
                                ?: old.musicbrainzId,
                            similarArtistsJson = incoming.similarArtistsJson?.takeIf { it.isNotBlank() }
                                ?: old.similarArtistsJson,
                            publicRating = incoming.publicRating ?: old.publicRating,
                            publicRatingVotes = incoming.publicRatingVotes ?: old.publicRatingVotes,
                        )
                    },
                )
            }
        }
        upsertArtists(merged)
    }

    /**
     * FULL heal for artists: delete missing ids, upsert-preserve enrich.
     */
    @Transaction
    suspend fun replaceArtistsDiffPreserveEnrich(artists: List<CachedArtistEntity>) {
        if (artists.isEmpty()) {
            clearArtists()
            return
        }
        deleteArtistsNotInChunked(artists.map { it.id })
        upsertArtistsPreserveEnrich(artists)
    }

    @Query("SELECT id FROM cached_artists")
    suspend fun getAllArtistIds(): List<String>

    @Query("DELETE FROM cached_artists WHERE id IN (:ids)")
    suspend fun deleteArtistsByIds(ids: List<String>)

    @Transaction
    suspend fun deleteArtistsNotInChunked(keepIds: List<String>) {
        if (keepIds.isEmpty()) {
            clearArtists()
            return
        }
        if (keepIds.size <= SQLITE_IN_CHUNK) {
            deleteArtistsNotIn(keepIds)
            return
        }
        val keep = keepIds.toHashSet()
        val toDelete = getAllArtistIds().filter { it !in keep }
        for (chunk in toDelete.chunked(SQLITE_IN_CHUNK)) {
            if (chunk.isNotEmpty()) deleteArtistsByIds(chunk)
        }
    }

    @Transaction
    suspend fun replaceArtists(artists: List<CachedArtistEntity>) {
        clearArtists()
        upsertArtists(artists)
    }

    @Query("UPDATE cached_albums SET song_count = :songCount WHERE id = :albumId")
    suspend fun setAlbumSongCount(albumId: String, songCount: Int)

    @Query("SELECT COUNT(*) FROM cached_albums")
    suspend fun albumCount(): Int

    @Query("SELECT COUNT(*) FROM cached_album_tracks")
    suspend fun cachedTrackCount(): Int

    /** Sum of per-album server/honest song_count fields (library metrics). */
    @Query("SELECT COALESCE(SUM(song_count), 0) FROM cached_albums")
    suspend fun sumAlbumSongCounts(): Int

    /**
     * Count albums with zero cached tracks — single SQL query instead of
     * O(n) individual reads in the sync loop. Used to set tracksTotal for progress.
     */
    @Query(
        """
        SELECT COUNT(*) FROM cached_albums a
        WHERE NOT EXISTS (SELECT 1 FROM cached_album_tracks t WHERE t.album_id = a.id)
    """,
    )
    suspend fun countUncachedAlbums(): Int

    @Query("SELECT * FROM cached_albums ORDER BY name ASC")
    suspend fun getAllAlbums(): List<CachedAlbumEntity>

    @Query("SELECT * FROM cached_albums ORDER BY name ASC LIMIT :limit OFFSET :offset")
    suspend fun getAlbumsPaged(limit: Int, offset: Int): List<CachedAlbumEntity>

    @Query("SELECT cover_art FROM cached_albums WHERE id = :albumId")
    suspend fun getAlbumCoverArt(albumId: String): String?

    @Query("SELECT * FROM cached_albums WHERE id = :albumId LIMIT 1")
    suspend fun getAlbumById(albumId: String): CachedAlbumEntity?

    @Query(
        "SELECT * FROM cached_albums WHERE name LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR artist LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR genre LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR CAST(year AS TEXT) LIKE '%' || :query || '%' ESCAPE '\\' " +
            "ORDER BY name ASC LIMIT 100",
    )
    suspend fun searchAlbums(query: String): List<CachedAlbumEntity>

    /** Local-only album search — albums that have at least one playable track. */
    @Query(
        "SELECT DISTINCT a.* FROM cached_albums a JOIN tracks t ON t.album_id = a.id " +
            "WHERE (a.name LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR a.artist LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR a.genre LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR CAST(a.year AS TEXT) LIKE '%' || :query || '%' ESCAPE '\\') " +
            "AND (t.cached_file_path IS NOT NULL OR t.is_downloaded = 1) ORDER BY a.name ASC LIMIT 50",
    )
    suspend fun searchPlayableAlbums(query: String): List<CachedAlbumEntity>

    @Query("SELECT COUNT(*) FROM cached_artists")
    suspend fun artistCount(): Int

    @Query("SELECT * FROM cached_artists ORDER BY name ASC")
    suspend fun getAllArtists(): List<CachedArtistEntity>

    @Query("SELECT * FROM cached_artists ORDER BY name ASC LIMIT :limit OFFSET :offset")
    suspend fun getArtistsPaged(limit: Int, offset: Int): List<CachedArtistEntity>

    @Query("SELECT * FROM cached_artists WHERE id = :artistId LIMIT 1")
    suspend fun getArtistById(artistId: String): CachedArtistEntity?

    @Query("SELECT * FROM cached_albums WHERE artist_id = :artistId ORDER BY name ASC")
    suspend fun getAlbumsByArtistId(artistId: String): List<CachedAlbumEntity>

    @Query("SELECT * FROM cached_albums WHERE artist = :artistName ORDER BY name ASC")
    suspend fun getAlbumsByArtistName(artistName: String): List<CachedAlbumEntity>

    /** Albums whose TRACKS are attributed to this artist_id, even if the album's
     *  artist_id points elsewhere (e.g., Navidrome returns album artist as
     *  "Original Soundtrack" while tracks are by the actual artist). */
    @Query(
        "SELECT DISTINCT ca.* FROM cached_albums ca INNER JOIN cached_album_tracks cat ON ca.id = cat.album_id WHERE cat.artist_id = :artistId ORDER BY ca.name ASC",
    )
    suspend fun getAlbumsByTrackArtistId(artistId: String): List<CachedAlbumEntity>

    /** Recompute artist album counts from the actual cached_albums rows.
     *  Counts albums where the artist is the album artist (by id or name) OR
     *  a track artist (Navidrome may attribute the album to "Original
     *  Soundtrack" while tracks are by the actual artist). Mirrors the artist
     *  detail page's merged queries. Must run AFTER cached_album_tracks is
     *  populated (post tracks-phase) so track attribution is included. */
    @Query(
        "UPDATE cached_artists SET album_count = (SELECT COUNT(DISTINCT ca.id) FROM cached_albums ca LEFT JOIN cached_album_tracks cat ON ca.id = cat.album_id WHERE ca.artist_id = cached_artists.id OR ca.artist = cached_artists.name OR cat.artist_id = cached_artists.id)",
    )
    suspend fun updateArtistAlbumCounts()

    /** Store MusicBrainz public rating + MBID for an album. */
    @Query(
        "UPDATE cached_albums SET public_rating = :rating, public_rating_votes = :votes, musicbrainz_id = :mbid WHERE id = :albumId",
    )
    suspend fun setAlbumPublicRating(albumId: String, rating: Double?, votes: Int?, mbid: String?)

    /** Store MusicBrainz public rating + MBID for an artist. */
    @Query(
        "UPDATE cached_artists SET public_rating = :rating, public_rating_votes = :votes, musicbrainz_id = :mbid WHERE id = :artistId",
    )
    suspend fun setArtistPublicRating(artistId: String, rating: Double?, votes: Int?, mbid: String?)

    /** Store similar artists JSON for an artist (last.fm). */
    @Query("UPDATE cached_artists SET similar_artists_json = :json WHERE id = :artistId")
    suspend fun setArtistSimilarArtists(artistId: String, json: String?)

    @Query(
        "UPDATE cached_artists SET biography = :biography, search_aliases = :aliases WHERE id = :artistId",
    )
    suspend fun setArtistEnrichment(artistId: String, biography: String?, aliases: String?)

    @Query("UPDATE cached_artists SET biography = :biography WHERE id = :artistId")
    suspend fun setArtistBiography(artistId: String, biography: String?)

    @Query("UPDATE cached_artists SET search_aliases = :aliases WHERE id = :artistId")
    suspend fun setArtistSearchAliases(artistId: String, aliases: String?)

    @Query("UPDATE cached_artists SET search_tags = :tags WHERE id = :artistId")
    suspend fun setArtistSearchTags(artistId: String, tags: String?)

    @Query("UPDATE cached_albums SET notes = :notes WHERE id = :albumId")
    suspend fun setAlbumNotes(albumId: String, notes: String?)

    /** Artists missing biography — background getArtistInfo2 fill. */
    @Query(
        "SELECT * FROM cached_artists WHERE biography IS NULL OR biography = '' " +
            "ORDER BY album_count DESC LIMIT :limit",
    )
    suspend fun getArtistsNeedingEnrichment(limit: Int): List<CachedArtistEntity>

    /** Artists missing real aliases — MusicBrainz fill. */
    @Query(
        "SELECT * FROM cached_artists WHERE search_aliases IS NULL OR search_aliases = '' " +
            "ORDER BY album_count DESC LIMIT :limit",
    )
    suspend fun getArtistsNeedingAliases(limit: Int): List<CachedArtistEntity>

    /** Artists missing tags — Last.fm top-tags fill. */
    @Query(
        "SELECT * FROM cached_artists WHERE search_tags IS NULL OR search_tags = '' " +
            "ORDER BY album_count DESC LIMIT :limit",
    )
    suspend fun getArtistsNeedingTags(limit: Int): List<CachedArtistEntity>

    /** Artists with Last.fm / enrich tags — Search idle chip aggregation (Phase-5). */
    @Query(
        "SELECT * FROM cached_artists WHERE search_tags IS NOT NULL AND search_tags != '' " +
            "ORDER BY album_count DESC LIMIT :limit",
    )
    suspend fun getArtistsWithSearchTags(limit: Int = 500): List<CachedArtistEntity>

    @Query("SELECT * FROM cached_artists WHERE musicbrainz_id = :mbid LIMIT 1")
    suspend fun getArtistByMbid(mbid: String): CachedArtistEntity?

    @Query("SELECT * FROM cached_artists WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getArtistByExactName(name: String): CachedArtistEntity?

    /**
     * Match after [com.lucasdss.ftpmusic.app.data.search.ArtistNameNormalizer]
     * fold (apostrophe variants). SQL REPLACE mirrors the Kotlin fold
     * (’ ‘ ʼ ＇ ` ´ → ').
     */
    @Query(
        """
        SELECT * FROM cached_artists
        WHERE LOWER(
            REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
                name, '’', ''''), '‘', ''''), 'ʼ', ''''), '＇', ''''), '`', ''''), '´', '''')
        ) = :normalizedName
        LIMIT 1
        """,
    )
    suspend fun getArtistByNormalizedName(normalizedName: String): CachedArtistEntity?

    /**
     * Alias LIKE prefilter (pipe- or legacy space-joined [search_aliases]).
     * Caller must filter with [ArtistNameNormalizer.aliasMatches] — do not
     * trust LIMIT alone (tribute / multi-candidate).
     */
    @Query(
        """
        SELECT * FROM cached_artists
        WHERE search_aliases IS NOT NULL AND search_aliases != ''
          AND LOWER(search_aliases) LIKE '%' || :needle || '%' ESCAPE '\'
        LIMIT 32
        """,
    )
    suspend fun getArtistsByAliasContains(needle: String): List<CachedArtistEntity>

    /** @deprecated Prefer [getArtistsByAliasContains] + aliasMatches filter. */
    @Query(
        """
        SELECT * FROM cached_artists
        WHERE search_aliases IS NOT NULL AND search_aliases != ''
          AND LOWER(search_aliases) LIKE '%' || :needle || '%' ESCAPE '\'
        LIMIT 1
        """,
    )
    suspend fun getArtistByAliasContains(needle: String): CachedArtistEntity?

    @Query("SELECT * FROM cached_albums WHERE musicbrainz_id = :mbid LIMIT 1")
    suspend fun getAlbumByMbid(mbid: String): CachedAlbumEntity?

    @Query(
        """
        SELECT * FROM cached_albums
        WHERE LOWER(name) = LOWER(:name)
          AND (:artist IS NULL OR LOWER(IFNULL(artist, '')) = LOWER(:artist))
        LIMIT 1
        """,
    )
    suspend fun getAlbumByExactName(name: String, artist: String?): CachedAlbumEntity?

    @Query(
        "SELECT * FROM cached_albums WHERE notes IS NULL OR notes = '' " +
            "ORDER BY song_count DESC LIMIT :limit",
    )
    suspend fun getAlbumsNeedingEnrichment(limit: Int): List<CachedAlbumEntity>

    @Query(
        "SELECT * FROM cached_artists WHERE name LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR similar_artists_json LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR search_aliases LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR search_tags LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR biography LIKE '%' || :query || '%' ESCAPE '\\' " +
            "ORDER BY name ASC LIMIT 100",
    )
    suspend fun searchArtists(query: String): List<CachedArtistEntity>

    /** Local-only artist search — artists with at least one playable track. */
    @Query(
        "SELECT DISTINCT ar.* FROM cached_artists ar JOIN tracks t ON " +
            "(t.artist_id = ar.id OR (t.artist_id IS NULL AND t.artist = ar.name)) " +
            "WHERE (ar.name LIKE '%' || :query || '%' ESCAPE '\\' " +
            "OR ar.similar_artists_json LIKE '%' || :query || '%' ESCAPE '\\') " +
            "AND (t.cached_file_path IS NOT NULL OR t.is_downloaded = 1) ORDER BY ar.name ASC LIMIT 50",
    )
    suspend fun searchPlayableArtists(query: String): List<CachedArtistEntity>

    /** Paged variant for the Custom Daily Mix artist picker ("Load more"). */
    @Query(
        "SELECT * FROM cached_artists WHERE name LIKE '%' || :query || '%' ESCAPE '\\' " +
            "ORDER BY name ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun searchArtistsPaged(query: String, limit: Int, offset: Int): List<CachedArtistEntity>

    /** Resolve selected artist ids to display names (mix editor chips). */
    @Query("SELECT * FROM cached_artists WHERE id IN (:ids)")
    suspend fun getArtistsByIds(ids: List<String>): List<CachedArtistEntity>

    @Query("SELECT * FROM cached_albums WHERE id IN (:ids)")
    suspend fun getAlbumsByIds(ids: List<String>): List<CachedAlbumEntity>

    /** Year lookup for a small id set — search hot path (Phase-4). */
    @Query("SELECT id, year FROM cached_albums WHERE id IN (:ids)")
    suspend fun getAlbumYearRows(ids: List<String>): List<AlbumYearRow>

    @Query(
        "SELECT * FROM cached_albums WHERE year BETWEEN :minYear AND :maxYear " +
            "ORDER BY name ASC LIMIT :limit",
    )
    suspend fun searchAlbumsByYearRange(minYear: Int, maxYear: Int, limit: Int = 100): List<CachedAlbumEntity>

    @Query(
        "SELECT * FROM cached_albums WHERE year = :year ORDER BY name ASC LIMIT :limit",
    )
    suspend fun searchAlbumsByExactYear(year: Int, limit: Int = 100): List<CachedAlbumEntity>

    @Query(
        "SELECT DISTINCT a.* FROM cached_albums a JOIN tracks t ON t.album_id = a.id WHERE t.cached_file_path IS NOT NULL OR t.is_downloaded = 1 ORDER BY a.name ASC",
    )
    suspend fun getOfflineAlbums(): List<CachedAlbumEntity>

    @Query(
        "SELECT DISTINCT a.* FROM cached_albums a JOIN tracks t ON t.album_id = a.id " +
            "WHERE t.cached_file_path IS NOT NULL OR t.is_downloaded = 1 " +
            "ORDER BY a.name ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun getOfflineAlbumsPaged(limit: Int, offset: Int): List<CachedAlbumEntity>

    @Query(
        "SELECT DISTINCT ar.* FROM cached_artists ar JOIN tracks t ON (t.artist_id = ar.id OR (t.artist_id IS NULL AND t.artist = ar.name)) WHERE t.cached_file_path IS NOT NULL OR t.is_downloaded = 1 ORDER BY ar.name ASC",
    )
    suspend fun getOfflineArtists(): List<CachedArtistEntity>

    // ── Album/Artist star sync ───────────────────────────────────────────────
    // Star/dislike state lives in the `albums`/`artists` ledger tables, which
    // are repopulated every metadata sync (see syncAlbumLedger/syncArtistLedger)
    // with ON CONFLICT DO UPDATE — stars and dislikes survive full wipes of the
    // cached_albums/cached_artists tables.

    @Query("UPDATE albums SET starred_at = :starredAt WHERE id = :albumId")
    suspend fun setAlbumStarredAt(albumId: String, starredAt: Long?)

    /** Atomic local album unstar: clear star + mark pending in one write. */
    @Query(
        "UPDATE albums SET starred_at = NULL, pending_unstar_at = :pendingAt WHERE id = :albumId",
    )
    suspend fun clearAlbumStarAndMarkPendingUnstar(albumId: String, pendingAt: Long)

    @Query("UPDATE albums SET user_rating = :rating WHERE id = :albumId")
    suspend fun setAlbumRating(albumId: String, rating: Int)

    @Query("UPDATE artists SET starred_at = :starredAt WHERE id = :artistId")
    suspend fun setArtistStarredAt(artistId: String, starredAt: Long?)

    /** Atomic local artist unstar: clear star + mark pending in one write. */
    @Query(
        "UPDATE artists SET starred_at = NULL, pending_unstar_at = :pendingAt WHERE id = :artistId",
    )
    suspend fun clearArtistStarAndMarkPendingUnstar(artistId: String, pendingAt: Long)

    /** Bulk-update starred_at for albums. Used during star sync from server. */
    @Query("UPDATE albums SET starred_at = :starredAt WHERE id IN (:ids)")
    suspend fun setAlbumStarredAtBulk(ids: List<String>, starredAt: Long)

    /** Bulk-update starred_at for artists. Used during star sync from server. */
    @Query("UPDATE artists SET starred_at = :starredAt WHERE id IN (:ids)")
    suspend fun setArtistStarredAtBulk(ids: List<String>, starredAt: Long)

    /** Clear album stars the server doesn't have — but only stars recorded
     *  BEFORE [beforeMs] (local-first offline likes survive until confirmed). */
    @Query(
        "UPDATE albums SET starred_at = NULL WHERE starred_at IS NOT NULL AND id NOT IN (:protectedIds) AND starred_at < :beforeMs",
    )
    suspend fun clearNonStarredAlbums(protectedIds: List<String>, beforeMs: Long)

    /** Clear artist stars the server doesn't have — but only stars recorded
     *  BEFORE [beforeMs] (local-first offline likes survive until confirmed). */
    @Query(
        "UPDATE artists SET starred_at = NULL WHERE starred_at IS NOT NULL AND id NOT IN (:protectedIds) AND starred_at < :beforeMs",
    )
    suspend fun clearNonStarredArtists(protectedIds: List<String>, beforeMs: Long)

    /** v43: ensure an album exists in the favorites ledger (search-upserted
     *  albums live in cached_albums only). INSERT OR IGNORE never touches
     *  existing favorite state. */
    @Query(
        "INSERT OR IGNORE INTO albums (id, server_id, artist_id, name, artist, year, cover_art_url, genre, created_at) SELECT id, '', artist_id, name, artist, year, cover_art, genre, cached_at FROM cached_albums WHERE id = :albumId",
    )
    suspend fun ensureAlbumLedgerRow(albumId: String)

    /** v43: ensure an artist exists in the favorites ledger. */
    @Query(
        "INSERT OR IGNORE INTO artists (id, server_id, name, cover_art_url) SELECT id, '', name, cover_art FROM cached_artists WHERE id = :artistId",
    )
    suspend fun ensureArtistLedgerRow(artistId: String)

    /** Ledger row when the artist is not in cached_artists yet (Now Playing long-press). */
    @Query("INSERT OR IGNORE INTO artists (id, server_id, name) VALUES (:artistId, '', :name)")
    suspend fun insertArtistLedgerIfAbsent(artistId: String, name: String)

    @Query("SELECT COUNT(*) FROM albums")
    suspend fun ledgerAlbumCount(): Int

    @Query("SELECT COUNT(*) FROM artists")
    suspend fun ledgerArtistCount(): Int

    // ── Starred/disliked reads (ledger tables) ───────────────────────────────

    @Query("SELECT * FROM albums WHERE starred_at IS NOT NULL ORDER BY starred_at DESC LIMIT :limit OFFSET :offset")
    suspend fun getStarredAlbums(limit: Int = 50, offset: Int = 0): List<AlbumEntity>

    /** Reactive first-page variant — Home/Favorites observe page 0 live. */
    @Query("SELECT * FROM albums WHERE starred_at IS NOT NULL ORDER BY starred_at DESC LIMIT :limit OFFSET :offset")
    fun getStarredAlbumsFlow(limit: Int = 50, offset: Int = 0): Flow<List<AlbumEntity>>

    @Query("SELECT * FROM artists WHERE starred_at IS NOT NULL ORDER BY starred_at DESC LIMIT :limit OFFSET :offset")
    suspend fun getStarredArtists(limit: Int = 50, offset: Int = 0): List<ArtistEntity>

    /** v47: ALL liked artists (no cap) — Favorite Artists mix source pool. */
    @Query("SELECT * FROM artists WHERE starred_at IS NOT NULL ORDER BY starred_at DESC")
    suspend fun getAllStarredArtists(): List<ArtistEntity>

    /** Reactive first-page variant — Home/Favorites observe page 0 live. */
    @Query("SELECT * FROM artists WHERE starred_at IS NOT NULL ORDER BY starred_at DESC LIMIT :limit OFFSET :offset")
    fun getStarredArtistsFlow(limit: Int = 50, offset: Int = 0): Flow<List<ArtistEntity>>

    @Query("SELECT id FROM albums WHERE starred_at IS NOT NULL")
    suspend fun getStarredAlbumIds(): List<String>

    /** True when ledger row exists and is currently starred (post-write verify). */
    @Query("SELECT COUNT(*) > 0 FROM albums WHERE id = :albumId AND starred_at IS NOT NULL")
    suspend fun isAlbumStarred(albumId: String): Boolean

    /** True when ledger row exists and is currently disliked. */
    @Query("SELECT COUNT(*) > 0 FROM albums WHERE id = :albumId AND is_disliked = 1")
    suspend fun isAlbumDisliked(albumId: String): Boolean

    /** N11-3: a pending local unstar is user intent and blocks a library purge. */
    @Query("SELECT COUNT(*) > 0 FROM albums WHERE id = :albumId AND pending_unstar_at IS NOT NULL")
    suspend fun isAlbumPendingUnstar(albumId: String): Boolean

    /** Reactive variant — screens observe this so album like state updates live. */
    @Query("SELECT id FROM albums WHERE starred_at IS NOT NULL")
    fun getStarredAlbumIdsFlow(): Flow<List<String>>

    @Query("SELECT id FROM artists WHERE starred_at IS NOT NULL")
    suspend fun getStarredArtistIds(): List<String>

    @Query("SELECT id FROM artists WHERE starred_at IS NOT NULL")
    fun getStarredArtistIdsFlow(): Flow<List<String>>

    @Query("SELECT COUNT(*) > 0 FROM artists WHERE id = :artistId AND starred_at IS NOT NULL")
    suspend fun isArtistStarred(artistId: String): Boolean

    @Query("SELECT COUNT(*) > 0 FROM artists WHERE id = :artistId AND is_disliked = 1")
    suspend fun isArtistDisliked(artistId: String): Boolean

    @Query("SELECT name FROM artists WHERE id = :artistId")
    suspend fun getArtistLedgerName(artistId: String): String?

    /** v43/v55: local dislike for an album + disliked_at. */
    @Query(
        "UPDATE albums SET is_disliked = :disliked, " +
            "disliked_at = CASE WHEN :disliked = 1 THEN :at ELSE NULL END WHERE id = :albumId",
    )
    suspend fun setAlbumDisliked(albumId: String, disliked: Boolean, at: Long = System.currentTimeMillis())

    /** v43/v55: local dislike for an artist + disliked_at. */
    @Query(
        "UPDATE artists SET is_disliked = :disliked, " +
            "disliked_at = CASE WHEN :disliked = 1 THEN :at ELSE NULL END WHERE id = :artistId",
    )
    suspend fun setArtistDisliked(artistId: String, disliked: Boolean, at: Long = System.currentTimeMillis())

    /** v55: disliked albums for Favorites Disliked segment. */
    @Query("SELECT * FROM albums WHERE is_disliked = 1 ORDER BY disliked_at DESC LIMIT :limit OFFSET :offset")
    suspend fun getDislikedAlbums(limit: Int = 50, offset: Int = 0): List<AlbumEntity>

    @Query("SELECT * FROM albums WHERE is_disliked = 1 ORDER BY disliked_at DESC LIMIT :limit OFFSET :offset")
    fun getDislikedAlbumsFlow(limit: Int = 50, offset: Int = 0): Flow<List<AlbumEntity>>

    /** v55: disliked artists for Favorites Disliked segment. */
    @Query("SELECT * FROM artists WHERE is_disliked = 1 ORDER BY disliked_at DESC LIMIT :limit OFFSET :offset")
    suspend fun getDislikedArtists(limit: Int = 50, offset: Int = 0): List<ArtistEntity>

    @Query("SELECT * FROM artists WHERE is_disliked = 1 ORDER BY disliked_at DESC LIMIT :limit OFFSET :offset")
    fun getDislikedArtistsFlow(limit: Int = 50, offset: Int = 0): Flow<List<ArtistEntity>>

    @Query("SELECT id FROM albums WHERE is_disliked = 1")
    suspend fun getDislikedAlbumIds(): List<String>

    /** Reactive variant — Home observes this so dislike state updates live. */
    @Query("SELECT id FROM albums WHERE is_disliked = 1")
    fun getDislikedAlbumIdsFlow(): Flow<List<String>>

    @Query("SELECT id FROM artists WHERE is_disliked = 1")
    suspend fun getDislikedArtistIds(): List<String>

    /** Names of disliked artists — exclude name-only tracks (`artist_id` null). */
    @Query("SELECT name FROM artists WHERE is_disliked = 1")
    suspend fun getDislikedArtistNames(): List<String>

    /** Reactive variant — Home observes this so dislike state updates live. */
    @Query("SELECT id FROM artists WHERE is_disliked = 1")
    fun getDislikedArtistIdsFlow(): Flow<List<String>>

    /** v44: mark an album's star as locally-removed-pending-server-confirmation. */
    @Query("UPDATE albums SET pending_unstar_at = :ts WHERE id = :albumId")
    suspend fun setAlbumPendingUnstar(albumId: String, ts: Long?)

    /** v44: ids of albums with a pending local unstar (skip re-star in mirror). */
    @Query("SELECT id FROM albums WHERE pending_unstar_at IS NOT NULL")
    suspend fun getPendingUnstarAlbumIds(): List<String>

    /** v44: mark an artist's star as locally-removed-pending-server-confirmation. */
    @Query("UPDATE artists SET pending_unstar_at = :ts WHERE id = :artistId")
    suspend fun setArtistPendingUnstar(artistId: String, ts: Long?)

    /** v44: ids of artists with a pending local unstar (skip re-star in mirror). */
    @Query("SELECT id FROM artists WHERE pending_unstar_at IS NOT NULL")
    suspend fun getPendingUnstarArtistIds(): List<String>

    /** v44: clear pending markers for ids the server has confirmed (or dropped). */
    @Query("UPDATE albums SET pending_unstar_at = NULL WHERE id IN (:ids)")
    suspend fun clearPendingUnstarAlbums(ids: List<String>)

    /** v44: clear pending markers for ids the server has confirmed (or dropped). */
    @Query("UPDATE artists SET pending_unstar_at = NULL WHERE id IN (:ids)")
    suspend fun clearPendingUnstarArtists(ids: List<String>)

    // ── Ledger population (runs at the end of syncAlbums/syncArtists) ────────
    // Copies metadata into albums/artists without touching the favorite state:
    // INSERT OR IGNORE adds new rows, then a correlated UPDATE refreshes
    // metadata on existing rows — starred_at, user_rating, is_disliked, disliked_at survive.

    @Query(
        "INSERT OR IGNORE INTO albums (id, server_id, artist_id, name, artist, year, cover_art_url, genre, created_at) SELECT id, '', artist_id, name, artist, year, cover_art, genre, cached_at FROM cached_albums",
    )
    suspend fun insertNewAlbumsToLedger()

    @Query(
        "UPDATE albums SET artist_id = (SELECT artist_id FROM cached_albums WHERE cached_albums.id = albums.id), name = (SELECT name FROM cached_albums WHERE cached_albums.id = albums.id), artist = (SELECT artist FROM cached_albums WHERE cached_albums.id = albums.id), year = (SELECT year FROM cached_albums WHERE cached_albums.id = albums.id), cover_art_url = (SELECT cover_art FROM cached_albums WHERE cached_albums.id = albums.id), genre = (SELECT genre FROM cached_albums WHERE cached_albums.id = albums.id) WHERE EXISTS (SELECT 1 FROM cached_albums WHERE cached_albums.id = albums.id)",
    )
    suspend fun refreshAlbumLedgerMetadata()

    @Transaction
    suspend fun syncAlbumLedger() {
        insertNewAlbumsToLedger()
        refreshAlbumLedgerMetadata()
    }

    /** Remove ledger rows for albums no longer on the server — but keep rows
     *  that are starred, disliked, or pending local unstar (intent survives gaps). */
    @Query(
        "DELETE FROM albums WHERE id NOT IN (SELECT id FROM cached_albums) " +
            "AND starred_at IS NULL AND is_disliked = 0 AND pending_unstar_at IS NULL",
    )
    suspend fun pruneAlbumLedger()

    @Query(
        "INSERT OR IGNORE INTO artists (id, server_id, name, cover_art_url) SELECT id, '', name, cover_art FROM cached_artists",
    )
    suspend fun insertNewArtistsToLedger()

    @Query(
        "UPDATE artists SET name = (SELECT name FROM cached_artists WHERE cached_artists.id = artists.id), cover_art_url = (SELECT cover_art FROM cached_artists WHERE cached_artists.id = artists.id) WHERE EXISTS (SELECT 1 FROM cached_artists WHERE cached_artists.id = artists.id)",
    )
    suspend fun refreshArtistLedgerMetadata()

    @Transaction
    suspend fun syncArtistLedger() {
        insertNewArtistsToLedger()
        refreshArtistLedgerMetadata()
    }

    @Query(
        "DELETE FROM artists WHERE id NOT IN (SELECT id FROM cached_artists) " +
            "AND starred_at IS NULL AND is_disliked = 0 AND pending_unstar_at IS NULL",
    )
    suspend fun pruneArtistLedger()

    /** Up to 4 distinct cover art ids for a playlist's tracks (track art, else album). */
    @Query(
        """
        SELECT DISTINCT COALESCE(t.cover_art_url, ca.cover_art, a.cover_art_url)
        FROM tracks t
        LEFT JOIN cached_albums ca ON ca.id = t.album_id
        LEFT JOIN albums a ON a.id = t.album_id
        WHERE t.id IN (:trackIds)
          AND COALESCE(t.cover_art_url, ca.cover_art, a.cover_art_url) IS NOT NULL
        LIMIT 4
        """,
    )
    suspend fun getPlaylistMontageCovers(trackIds: List<String>): List<String>

    /** First playlist track artist+album for CoverArtFallbackService. */
    @Query(
        """
        SELECT t.artist AS artist, t.album AS album,
               COALESCE(t.cover_art_url, ca.cover_art, a.cover_art_url) AS cover_art_url
        FROM tracks t
        LEFT JOIN cached_albums ca ON ca.id = t.album_id
        LEFT JOIN albums a ON a.id = t.album_id
        WHERE t.id IN (:trackIds)
        ORDER BY t.id ASC
        LIMIT 1
        """,
    )
    suspend fun getPlaylistPrimaryCoverMeta(trackIds: List<String>): MixCoverMetaProjection?

    // ── Album tracks lazy cache ──

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlbumTracks(tracks: List<CachedAlbumTrackEntity>)

    @Query(
        "SELECT * FROM cached_album_tracks WHERE album_id = :albumId ORDER BY COALESCE(disc_number, 2147483647), COALESCE(track_number, 2147483647), title COLLATE NOCASE",
    )
    suspend fun getAlbumTracks(albumId: String): List<CachedAlbumTrackEntity>

    @Query("DELETE FROM cached_album_tracks WHERE album_id = :albumId")
    suspend fun clearAlbumTracks(albumId: String)

    /** Atomically replace all tracks for an album — prevents partial data on process death. */
    @Transaction
    suspend fun replaceAlbumTracks(albumId: String, tracks: List<CachedAlbumTrackEntity>) {
        clearAlbumTracks(albumId)
        upsertAlbumTracks(tracks)
    }

    /** Replace tracks for MANY albums in one transaction (metadata-sync track
     *  phase). Fewer, shorter DB locks than per-album transactions, so
     *  concurrent Room reads are not starved during a full resync. */
    @Transaction
    suspend fun replaceAlbumTracksBatch(entries: List<CachedAlbumTrackEntity>) {
        entries.groupBy { it.albumId }.forEach { (albumId, tracks) ->
            clearAlbumTracks(albumId)
            upsertAlbumTracks(tracks)
        }
    }

    /** Remove tracks whose album no longer exists on the server (deleted albums). */
    @Query("DELETE FROM cached_album_tracks WHERE album_id NOT IN (SELECT id FROM cached_albums)")
    suspend fun deleteOrphanedAlbumTracks(): Int

    /** Get album name from cached_albums (needed for MediaSessionCallback album title). */
    @Query("SELECT name FROM cached_albums WHERE id = :albumId LIMIT 1")
    suspend fun getAlbumName(albumId: String): String?
}

// ── Radio Favorites DAO ────────────────────────────────────────────────────────
// v43: Bookmarked internet radio stations (local-only favorites).

@Dao
interface RadioFavoriteDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(favorite: RadioFavoriteEntity)

    @Query("DELETE FROM radio_favorites WHERE station_id = :stationId")
    suspend fun delete(stationId: String)

    @Query("SELECT * FROM radio_favorites ORDER BY bookmarked_at DESC")
    suspend fun getAll(): List<RadioFavoriteEntity>

    /** Reactive variant — Home/Favorites observe this so bookmarks update live. */
    @Query("SELECT * FROM radio_favorites ORDER BY bookmarked_at DESC")
    fun getAllFlow(): Flow<List<RadioFavoriteEntity>>

    @Query("SELECT COUNT(*) FROM radio_favorites")
    suspend fun count(): Int
}

// ── Genre Mix DAO ────────────────────────────────────────────────────────────────

@Dao
interface GenreMixDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGenres(genres: List<CachedGenreEntity>)

    @Query("SELECT * FROM cached_genres ORDER BY song_count DESC")
    suspend fun getTopGenres(): List<CachedGenreEntity>

    @Query("DELETE FROM cached_genres")
    suspend fun clearGenres()

    @Transaction
    suspend fun replaceGenres(genres: List<CachedGenreEntity>) {
        clearGenres()
        upsertGenres(genres)
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSongs(songs: List<CachedGenreSongEntity>)

    @Query("SELECT * FROM cached_genre_songs WHERE genre = :genre ORDER BY title ASC LIMIT 120")
    suspend fun getSongsForGenre(genre: String): List<CachedGenreSongEntity>

    @Query("DELETE FROM cached_genre_songs WHERE genre = :genre")
    suspend fun clearSongsForGenre(genre: String)

    @Transaction
    suspend fun replaceSongs(genre: String, songs: List<CachedGenreSongEntity>) {
        clearSongsForGenre(genre)
        upsertSongs(songs)
    }

    @Query("SELECT COUNT(*) FROM cached_genres")
    suspend fun genreCount(): Int

    @Query("SELECT COUNT(*) FROM cached_genre_songs")
    suspend fun genreSongCount(): Int

    @Query("SELECT COUNT(*) FROM cached_genre_songs WHERE genre = :genre")
    suspend fun countSongsForGenre(genre: String): Int

    @Query("SELECT * FROM daily_mix WHERE date = :date AND mix_id = :mixId LIMIT 1")
    suspend fun getDailyMix(date: String, mixId: Long): DailyMixEntity?

    @Query("SELECT * FROM daily_mix WHERE id = :id LIMIT 1")
    suspend fun getDailyMixById(id: Int): DailyMixEntity?

    /**
     * Highest version row for a recipe (DM-16). Prefer [getActiveDailyMix] /
     * recipe pointers for visibility; this is for version allocation.
     */
    @Query("SELECT * FROM daily_mix WHERE mix_id = :mixId ORDER BY version DESC LIMIT 1")
    suspend fun getLatestDailyMix(mixId: Long): DailyMixEntity?

    @Query(
        """
        SELECT dm.* FROM daily_mix dm
        INNER JOIN custom_mixes cm ON cm.active_daily_mix_id = dm.id
        WHERE cm.id = :mixId
        LIMIT 1
        """,
    )
    suspend fun getActiveDailyMix(mixId: Long): DailyMixEntity?

    @Query(
        """
        SELECT dm.* FROM daily_mix dm
        INNER JOIN custom_mixes cm ON cm.pending_daily_mix_id = dm.id
        WHERE cm.id = :mixId
        LIMIT 1
        """,
    )
    suspend fun getPendingDailyMix(mixId: Long): DailyMixEntity?

    @Query("SELECT * FROM daily_mix WHERE mix_id = :mixId AND status = :status LIMIT 1")
    suspend fun getDailyMixByStatus(mixId: Long, status: String): DailyMixEntity?

    /** Newest-first superseded rows for anti-repeat history depth. */
    @Query(
        """
        SELECT * FROM daily_mix
        WHERE mix_id = :mixId AND status = 'superseded'
        ORDER BY version DESC
        LIMIT :limit
        """,
    )
    suspend fun getSupersededDailyMixes(mixId: Long, limit: Int): List<DailyMixEntity>

    /** Batch read for Home cards: active rows for the given recipe ids. */
    @Query(
        """
        SELECT dm.* FROM daily_mix dm
        INNER JOIN custom_mixes cm ON cm.active_daily_mix_id = dm.id
        WHERE cm.id IN (:mixIds)
        """,
    )
    suspend fun getActiveDailyMixesForRecipes(mixIds: List<Long>): List<DailyMixEntity>

    /** Batch read for Home cards: today's + yesterday's rows in one query. */
    @Query("SELECT * FROM daily_mix WHERE date IN (:dates)")
    suspend fun getDailyMixesForDates(dates: List<String>): List<DailyMixEntity>

    @Query("SELECT COUNT(*) FROM daily_mix_tracks WHERE mix_id = :dailyMixId")
    suspend fun getDailyMixTrackCount(dailyMixId: Int): Int

    /** Track counts for many daily mixes in one query (Home card batch). */
    @Query(
        "SELECT mix_id, COUNT(*) AS track_count FROM daily_mix_tracks " +
            "WHERE mix_id IN (:dailyMixIds) GROUP BY mix_id",
    )
    suspend fun getDailyMixTrackCounts(dailyMixIds: List<Int>): List<DailyMixTrackCount>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDailyMix(mix: DailyMixEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDailyMixTracks(tracks: List<DailyMixTrackEntity>)

    @Query("UPDATE daily_mix SET status = :status WHERE id = :id")
    suspend fun updateDailyMixStatus(id: Int, status: String)

    @Query("DELETE FROM daily_mix WHERE id = :id")
    suspend fun deleteDailyMixById(id: Int)

    @Query("DELETE FROM daily_mix WHERE date = :date AND mix_id = :mixId")
    suspend fun deleteDailyMix(date: String, mixId: Long)

    /**
     * Drop orphan building/ready rows for [mixId], but **never** the sticky
     * active or pending pointer targets (ADR-0147). Active lists stay
     * `status=ready`, so a blind ready-delete removed the Home card until
     * activate — exclude pointer IDs explicitly.
     */
    @Query(
        """
        DELETE FROM daily_mix
        WHERE mix_id = :mixId
          AND status IN ('building', 'ready')
          AND id != COALESCE(
                (SELECT active_daily_mix_id FROM custom_mixes WHERE id = :mixId), -1)
          AND id != COALESCE(
                (SELECT pending_daily_mix_id FROM custom_mixes WHERE id = :mixId), -1)
        """,
    )
    suspend fun deleteUnpublishedBuilds(mixId: Long)

    @Query(
        """
        DELETE FROM daily_mix
        WHERE mix_id = :mixId
          AND id NOT IN (:keepIds)
          AND status = 'superseded'
        """,
    )
    suspend fun deleteSupersededExcept(mixId: Long, keepIds: List<Int>)

    @Query(
        """
        DELETE FROM daily_mix
        WHERE status = 'building' AND created_at < :cutoffMs
        """,
    )
    suspend fun deleteStaleBuilding(cutoffMs: Long)

    @Query("SELECT * FROM daily_mix WHERE status = 'ready'")
    suspend fun getAllReadyDailyMixes(): List<DailyMixEntity>

    /**
     * Remove historical rows older than [cutoffDate] for a recipe. Used when
     * the recipe's pool becomes empty: the bounded delete below otherwise
     * leaves a pre-yesterday row that can be resurrected as the "latest" list.
     */
    @Query("DELETE FROM daily_mix WHERE mix_id = :mixId AND date < :cutoffDate")
    suspend fun deleteDailyMixesBefore(cutoffDate: String, mixId: Long)

    /** Legacy helper retained for tests; prefer beginBuild/completeReady/activate. */
    @Transaction
    suspend fun replaceDailyMix(date: String, mixId: Long, tracks: List<DailyMixTrackEntity>) {
        deleteDailyMix(date, mixId) // cascade deletes old tracks
        val dailyMixId = upsertDailyMix(
            DailyMixEntity(
                date = date,
                mixId = mixId,
                version = (getLatestDailyMix(mixId)?.version ?: 0) + 1,
                status = com.lucasdss.ftpmusic.app.data.db.DailyMixStatus.READY,
            ),
        )
        insertDailyMixTracks(tracks.map { it.copy(mixId = dailyMixId) })
    }

    @Query("SELECT track_id FROM daily_mix_tracks WHERE mix_id = :mixId ORDER BY position ASC")
    suspend fun getDailyMixTrackIds(mixId: Int): List<String>

    @Query("SELECT COUNT(*) FROM daily_mix WHERE date = :date")
    suspend fun countDailyMixesForDate(date: String): Int

    /** First 4 unique cover ids of a generated mix (track art, else album),
     *  in track order — Home cards + detail montage. */
    @Query(
        """
        SELECT DISTINCT COALESCE(t.cover_art_url, a.cover_art_url, ca.cover_art) AS cover_art_url
        FROM daily_mix_tracks dmt
        JOIN tracks t ON dmt.track_id = t.id
        LEFT JOIN albums a ON a.id = t.album_id
        LEFT JOIN cached_albums ca ON ca.id = t.album_id
        WHERE dmt.mix_id = :dailyMixId
          AND COALESCE(t.cover_art_url, a.cover_art_url, ca.cover_art) IS NOT NULL
        ORDER BY dmt.position ASC
        LIMIT 4
        """,
    )
    suspend fun getDailyMixCovers(dailyMixId: Int): List<CoverArtProjection>

    /** First track with artist+album metadata for CoverArtFallbackService. */
    @Query(
        """
        SELECT t.artist AS artist, t.album AS album,
               COALESCE(t.cover_art_url, a.cover_art_url, ca.cover_art) AS cover_art_url
        FROM daily_mix_tracks dmt
        JOIN tracks t ON dmt.track_id = t.id
        LEFT JOIN albums a ON a.id = t.album_id
        LEFT JOIN cached_albums ca ON ca.id = t.album_id
        WHERE dmt.mix_id = :dailyMixId
        ORDER BY dmt.position ASC
        LIMIT 1
        """,
    )
    suspend fun getDailyMixPrimaryCoverMeta(dailyMixId: Int): MixCoverMetaProjection?

    /** Fetch ALL songs for a genre (no LIMIT) — used during manual refresh. */
    @Query("SELECT * FROM cached_genre_songs WHERE genre = :genre ORDER BY title ASC")
    suspend fun getSongsForGenreUnlimited(genre: String): List<CachedGenreSongEntity>

    /** Look up cached_genre_songs by track IDs across ALL genres. */
    @Query("SELECT * FROM cached_genre_songs WHERE id IN (:ids)")
    suspend fun getSongsByIds(ids: List<String>): List<CachedGenreSongEntity>
}

// ── Custom Daily Mix DAO (v47) ───────────────────────────────────────────────

@Dao
interface CustomMixDao {
    @Query("SELECT * FROM custom_mixes ORDER BY sort_order ASC, id ASC")
    suspend fun getAll(): List<CustomMixEntity>

    @Query("SELECT * FROM custom_mixes ORDER BY sort_order ASC, id ASC")
    fun getAllFlow(): Flow<List<CustomMixEntity>>

    @Query("SELECT * FROM custom_mixes WHERE id = :id")
    suspend fun getById(id: Long): CustomMixEntity?

    @Query("SELECT COUNT(*) FROM custom_mixes")
    suspend fun count(): Int

    @Query("SELECT COALESCE(MAX(sort_order), -1) FROM custom_mixes")
    suspend fun maxSortOrder(): Int

    @Insert
    suspend fun insert(mix: CustomMixEntity): Long

    @Insert
    suspend fun insertAll(mixes: List<CustomMixEntity>)

    @Update
    suspend fun update(mix: CustomMixEntity)

    @Query("UPDATE custom_mixes SET sort_order = :sortOrder WHERE id = :id")
    suspend fun updateSortOrder(id: Long, sortOrder: Int)

    @Query(
        """
        UPDATE custom_mixes
        SET active_daily_mix_id = :activeId, pending_daily_mix_id = :pendingId
        WHERE id = :mixId
        """,
    )
    suspend fun updateActivationPointers(mixId: Long, activeId: Int?, pendingId: Int?)

    @Query("UPDATE custom_mixes SET pending_daily_mix_id = :pendingId WHERE id = :mixId")
    suspend fun updatePendingPointer(mixId: Long, pendingId: Int?)

    @Query("UPDATE custom_mixes SET active_daily_mix_id = :activeId WHERE id = :mixId")
    suspend fun updateActivePointer(mixId: Long, activeId: Int?)

    @Query("DELETE FROM custom_mixes WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query(
        "UPDATE custom_mixes SET fixed_cover_kind = NULL, fixed_cover_value = NULL " +
            "WHERE fixed_cover_kind = 'local' AND fixed_cover_value = :relativePath",
    )
    suspend fun clearPointersTo(relativePath: String)

    @Query(
        "SELECT COUNT(*) FROM custom_mixes WHERE fixed_cover_kind = 'local' AND fixed_cover_value = :relativePath",
    )
    suspend fun countPointersTo(relativePath: String): Int

    /** Atomic first-run seed: re-checks the marker and fills only the free
     *  slots under [maxMixes], then marks seeded — one transaction, so
     *  concurrent callers cannot double-seed or overshoot the cap. */
    @Transaction
    suspend fun seedOnce(mixes: List<CustomMixEntity>, maxMixes: Int): Boolean {
        if (getState()?.seededAt != null) return false
        val slots = (maxMixes - count()).coerceAtLeast(0)
        if (slots > 0) insertAll(mixes.take(slots))
        upsertState(CustomMixStateEntity(seededAt = System.currentTimeMillis()))
        return true
    }

    /** Atomic cap-checked insert: -1 when the 20-mix cap is already reached. */
    @Transaction
    suspend fun insertIfUnderCap(mix: CustomMixEntity, maxMixes: Int): Long =
        if (count() >= maxMixes) -1L else insert(mix)

    /** Rewrite Home/Settings order from a full id list (index = sort_order). */
    @Transaction
    suspend fun reorderByIds(orderedIds: List<Long>) {
        orderedIds.forEachIndexed { index, id -> updateSortOrder(id, index) }
    }

    @Query("SELECT * FROM custom_mix_state WHERE id = 1")
    suspend fun getState(): CustomMixStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertState(state: CustomMixStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCacheTracks(tracks: List<CustomMixCacheTrackEntity>)

    @Query("SELECT track_id FROM custom_mix_cache_tracks WHERE custom_mix_id = :mixId")
    suspend fun getOwnedTrackIds(mixId: Long): List<String>

    @Query("DELETE FROM custom_mix_cache_tracks WHERE custom_mix_id = :mixId AND track_id IN (:trackIds)")
    suspend fun deleteCacheTracks(mixId: Long, trackIds: List<String>)

    @Query("DELETE FROM custom_mix_cache_tracks WHERE custom_mix_id = :mixId")
    suspend fun deleteAllCacheTracks(mixId: Long)

    @Query("SELECT DISTINCT track_id FROM custom_mix_cache_tracks WHERE custom_mix_id != :mixId")
    suspend fun getTrackIdsOwnedByOtherMixes(mixId: Long): List<String>
}

// ── Queue Journal DAO ───────────────────────────────────────────────────────────

@Dao
interface QueueJournalDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: QueueJournalEntity)

    @Query("SELECT * FROM queue_journal ORDER BY updated_at DESC")
    suspend fun getAllRecent(): List<QueueJournalEntity>

    @Query("SELECT * FROM queue_journal ORDER BY updated_at ASC LIMIT 1")
    suspend fun getOldest(): QueueJournalEntity?

    @Delete
    suspend fun delete(entry: QueueJournalEntity)

    @Query("SELECT COUNT(*) FROM queue_journal")
    suspend fun count(): Int

    /** Evict oldest entries until count <= cap. */
    @Transaction
    suspend fun evictIfNeeded(cap: Int) {
        while (count() > cap) {
            val oldest = getOldest() ?: break
            delete(oldest)
        }
    }
}

// ── Track Waveform DAO ──────────────────────────────────────────────────────

@Dao
interface TrackWaveformDao {
    @Query("SELECT * FROM track_waveforms WHERE track_id = :trackId")
    suspend fun get(trackId: String): TrackWaveformEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackWaveformEntity)

    @Query("DELETE FROM track_waveforms WHERE track_id IN (:trackIds)")
    suspend fun deleteByTrackIds(trackIds: List<String>)
}

// ── Listen events (Profile metrics — ADR-0046 / 0047 / 0128) ─────────────────

@Dao
interface ListenEventDao {
    @Insert
    suspend fun insert(event: ListenEventEntity): Long

    @Insert
    suspend fun insertAll(events: List<ListenEventEntity>)

    @Query(
        """
        UPDATE listen_events
        SET server_synced_at = :syncedAt
        WHERE id = :id
        """,
    )
    suspend fun markSynced(id: Long, syncedAt: Long)

    @Query(
        """
        UPDATE listen_events
        SET sync_attempts = sync_attempts + 1
        WHERE id = :id
        """,
    )
    suspend fun bumpSyncAttempts(id: Long)

    /**
     * Pending honest scrobbles for Navidrome drain (ADR-0166).
     * Excludes backfill/seed and poison rows past [maxAttempts].
     */
    @Query(
        """
        SELECT * FROM listen_events
        WHERE server_synced_at IS NULL
          AND is_backfill = 0
          AND sync_attempts < :maxAttempts
        ORDER BY listened_at ASC
        LIMIT :limit
        """,
    )
    suspend fun getPendingScrobbles(limit: Int, maxAttempts: Int = 8): List<ListenEventEntity>

    @Query(
        """
        SELECT COUNT(*) FROM listen_events
        WHERE is_backfill = 0
        """,
    )
    suspend fun countHonestEvents(): Int

    @Query(
        """
        SELECT COUNT(*) FROM listen_events
        WHERE track_id = :trackId
        """,
    )
    suspend fun countEventsForTrack(trackId: String): Int

    @Query(
        """
        SELECT COALESCE(SUM(listened_seconds), 0) FROM listen_events
        WHERE is_backfill = 0
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        """,
    )
    suspend fun sumListenedSeconds(startMs: Long?, endMs: Long?): Long

    @Query(
        """
        SELECT COUNT(*) FROM listen_events
        WHERE (:includeBackfill = 1 OR is_backfill = 0)
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        """,
    )
    suspend fun countPlays(startMs: Long?, endMs: Long?, includeBackfill: Boolean): Int

    @Query(
        """
        SELECT COUNT(DISTINCT track_id) FROM listen_events
        WHERE (:includeBackfill = 1 OR is_backfill = 0)
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        """,
    )
    suspend fun countDistinctTracks(startMs: Long?, endMs: Long?, includeBackfill: Boolean): Int

    /**
     * Honest listens for a persisted Daily Mix, joined on the SQL side (DM-5).
     * Avoids passing 30–120 track ids as bind variables and counts only events
     * that happened after the list was generated. Backfill is excluded by
     * default so a Last.fm import cannot mark a fresh mix as listened.
     */
    @Query(
        """
        SELECT COUNT(DISTINCT e.track_id)
        FROM listen_events e
        INNER JOIN daily_mix_tracks dmt ON dmt.track_id = e.track_id
        WHERE dmt.mix_id = :dailyMixId
          AND (:includeBackfill = 1 OR e.is_backfill = 0)
          AND e.listened_at >= :startMs
          AND (:endMs IS NULL OR e.listened_at < :endMs)
        """,
    )
    suspend fun countDistinctTracksForMix(
        dailyMixId: Int,
        startMs: Long,
        endMs: Long? = null,
        includeBackfill: Boolean = false,
    ): Int

    /** Same join as [countDistinctTracksForMix], but returns the ids for
     *  anti-repetition in the next list. */
    @Query(
        """
        SELECT DISTINCT e.track_id
        FROM listen_events e
        INNER JOIN daily_mix_tracks dmt ON dmt.track_id = e.track_id
        WHERE dmt.mix_id = :dailyMixId
          AND (:includeBackfill = 1 OR e.is_backfill = 0)
          AND e.listened_at >= :startMs
          AND (:endMs IS NULL OR e.listened_at < :endMs)
        """,
    )
    suspend fun getListenedTrackIdsForMix(
        dailyMixId: Int,
        startMs: Long,
        endMs: Long? = null,
        includeBackfill: Boolean = false,
    ): List<String>

    /**
     * Global honest listens since [startMs] for Daily Mix rebuild anti-repeat
     * (7-day cooldown across recipes).
     */
    @Query(
        """
        SELECT DISTINCT track_id FROM listen_events
        WHERE is_backfill = 0
          AND listened_at >= :startMs
        """,
    )
    suspend fun getDistinctTrackIdsSince(startMs: Long): List<String>

    @Query(
        """
        SELECT COUNT(DISTINCT COALESCE(artist_id, artist_name)) FROM listen_events
        WHERE (artist_id IS NOT NULL OR artist_name IS NOT NULL)
          AND (:includeBackfill = 1 OR is_backfill = 0)
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        """,
    )
    suspend fun countDistinctArtists(startMs: Long?, endMs: Long?, includeBackfill: Boolean): Int

    @Query(
        """
        SELECT track_id AS itemKey, track_title AS label, COUNT(*) AS playCount,
               COALESCE(SUM(CASE WHEN is_backfill = 0 THEN listened_seconds ELSE 0 END), 0) AS honestSeconds
        FROM listen_events
        WHERE (:includeBackfill = 1 OR is_backfill = 0)
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        GROUP BY track_id
        ORDER BY playCount DESC, honestSeconds DESC
        LIMIT :limit
        """,
    )
    suspend fun topTracks(startMs: Long?, endMs: Long?, includeBackfill: Boolean, limit: Int = 5): List<TopCountRow>

    @Query(
        """
        SELECT COALESCE(artist_id, artist_name, '') AS itemKey,
               artist_name AS label,
               COUNT(*) AS playCount,
               COALESCE(SUM(CASE WHEN is_backfill = 0 THEN listened_seconds ELSE 0 END), 0) AS honestSeconds
        FROM listen_events
        WHERE (artist_id IS NOT NULL OR artist_name IS NOT NULL)
          AND (:includeBackfill = 1 OR is_backfill = 0)
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        GROUP BY COALESCE(artist_id, artist_name)
        ORDER BY playCount DESC, honestSeconds DESC
        LIMIT :limit
        """,
    )
    suspend fun topArtists(startMs: Long?, endMs: Long?, includeBackfill: Boolean, limit: Int = 5): List<TopCountRow>

    @Query(
        """
        SELECT COALESCE(album_id, album_name, '') AS itemKey,
               album_name AS label,
               COUNT(*) AS playCount,
               COALESCE(SUM(CASE WHEN is_backfill = 0 THEN listened_seconds ELSE 0 END), 0) AS honestSeconds
        FROM listen_events
        WHERE (album_id IS NOT NULL OR album_name IS NOT NULL)
          AND (:includeBackfill = 1 OR is_backfill = 0)
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        GROUP BY COALESCE(album_id, album_name)
        ORDER BY playCount DESC, honestSeconds DESC
        LIMIT :limit
        """,
    )
    suspend fun topAlbums(startMs: Long?, endMs: Long?, includeBackfill: Boolean, limit: Int = 5): List<TopCountRow>

    @Query(
        """
        SELECT genre AS itemKey, genre AS label, COUNT(*) AS playCount,
               COALESCE(SUM(CASE WHEN is_backfill = 0 THEN listened_seconds ELSE 0 END), 0) AS honestSeconds
        FROM listen_events
        WHERE genre IS NOT NULL AND genre != ''
          AND (:includeBackfill = 1 OR is_backfill = 0)
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        GROUP BY genre
        ORDER BY playCount DESC, honestSeconds DESC
        LIMIT :limit
        """,
    )
    suspend fun topGenres(startMs: Long?, endMs: Long?, includeBackfill: Boolean, limit: Int = 5): List<TopCountRow>

    @Query(
        """
        SELECT e.track_id AS track_id,
               e.track_title AS track_title,
               e.artist_name AS artist_name,
               e.listened_at AS listened_at,
               e.listened_seconds AS listened_seconds
        FROM listen_events e
        INNER JOIN (
            SELECT track_id, MAX(id) AS max_id
            FROM listen_events
            WHERE (:includeBackfill = 1 OR is_backfill = 0)
              AND (:startMs IS NULL OR listened_at >= :startMs)
              AND (:endMs IS NULL OR listened_at < :endMs)
            GROUP BY track_id
        ) latest ON e.id = latest.max_id
        WHERE (:includeBackfill = 1 OR e.is_backfill = 0)
          AND (:startMs IS NULL OR e.listened_at >= :startMs)
          AND (:endMs IS NULL OR e.listened_at < :endMs)
        ORDER BY e.listened_at DESC
        LIMIT :limit
        """,
    )
    suspend fun recentlyPlayed(
        startMs: Long?,
        endMs: Long?,
        includeBackfill: Boolean,
        limit: Int = 20,
    ): List<RecentListenRow>

    /** Distinct local calendar days (yyyy-MM-dd) that have ≥1 honest listen, newest first. */
    @Query(
        """
        SELECT DISTINCT date(listened_at / 1000, 'unixepoch', 'localtime') AS day
        FROM listen_events
        WHERE is_backfill = 0
        ORDER BY day DESC
        LIMIT :limit
        """,
    )
    suspend fun distinctListenDays(limit: Int = 400): List<String>

    /** Honest minutes by local calendar day (yyyy-MM-dd). */
    @Query(
        """
        SELECT date(listened_at / 1000, 'unixepoch', 'localtime') AS bucket,
               COALESCE(SUM(listened_seconds), 0) AS seconds
        FROM listen_events
        WHERE is_backfill = 0
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        GROUP BY bucket
        ORDER BY bucket ASC
        """,
    )
    suspend fun sumListenedSecondsByDay(startMs: Long?, endMs: Long?): List<ListenBucketRow>

    /** Honest minutes by local calendar month (yyyy-MM). */
    @Query(
        """
        SELECT strftime('%Y-%m', listened_at / 1000, 'unixepoch', 'localtime') AS bucket,
               COALESCE(SUM(listened_seconds), 0) AS seconds
        FROM listen_events
        WHERE is_backfill = 0
          AND (:startMs IS NULL OR listened_at >= :startMs)
          AND (:endMs IS NULL OR listened_at < :endMs)
        GROUP BY bucket
        ORDER BY bucket ASC
        """,
    )
    suspend fun sumListenedSecondsByMonth(startMs: Long?, endMs: Long?): List<ListenBucketRow>
}

// ── Desired wishlist DAO (ADR-0129) ──────────────────────────────────────────

@Dao
interface DesiredItemDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: DesiredItemEntity)

    @Update
    suspend fun update(item: DesiredItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: DesiredItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<DesiredItemEntity>)

    @Query("DELETE FROM desired_items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM desired_items WHERE identity_key = :identityKey")
    suspend fun deleteByIdentityKey(identityKey: String)

    @Query("SELECT * FROM desired_items WHERE identity_key = :identityKey LIMIT 1")
    suspend fun getByIdentityKey(identityKey: String): DesiredItemEntity?

    @Query(
        """
        SELECT * FROM desired_items
        WHERE entity_type = :entityType
          AND musicbrainz_id IS NOT NULL
          AND LOWER(musicbrainz_id) = LOWER(:mbid)
        LIMIT 1
        """,
    )
    suspend fun getByMusicbrainzId(entityType: String, mbid: String): DesiredItemEntity?

    @Query(
        """
        SELECT * FROM desired_items
        WHERE entity_type = :entityType AND deezer_id = :deezerId
        LIMIT 1
        """,
    )
    suspend fun getByDeezerId(entityType: String, deezerId: String): DesiredItemEntity?

    /**
     * Cross-key bridge: find rows that share display title/artist even when
     * identity_key is dz:/mb: (detail surfaces often lack the external id).
     * Apostrophe fold mirrors [ArtistNameNormalizer] so curly/straight match.
     * Pass already-normalized [title]/[artistName] from Kotlin when possible.
     */
    @Query(
        """
        SELECT * FROM desired_items
        WHERE entity_type = :entityType
          AND LOWER(TRIM(
            REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
                title, '’', ''''), '‘', ''''), 'ʼ', ''''), '＇', ''''), '`', ''''), '´', '''')
          )) = LOWER(TRIM(:title))
          AND IFNULL(LOWER(TRIM(
            REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
                IFNULL(artist_name, ''), '’', ''''), '‘', ''''), 'ʼ', ''''), '＇', ''''), '`', ''''), '´', '''')
          )), '') = LOWER(TRIM(:artistName))
        LIMIT 8
        """,
    )
    suspend fun getByNormalizedTitleArtist(
        entityType: String,
        title: String,
        artistName: String,
    ): List<DesiredItemEntity>

    @Query("SELECT * FROM desired_items WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DesiredItemEntity?

    @Query("SELECT * FROM desired_items ORDER BY desired_at DESC")
    fun observeAll(): Flow<List<DesiredItemEntity>>

    @Query("SELECT * FROM desired_items ORDER BY desired_at DESC")
    suspend fun getAll(): List<DesiredItemEntity>

    @Query(
        """
        SELECT * FROM desired_items
        WHERE entity_type = :entityType
        ORDER BY desired_at DESC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun getByType(entityType: String, limit: Int, offset: Int): List<DesiredItemEntity>

    @Query(
        """
        SELECT * FROM desired_items
        WHERE (:query = '' OR title LIKE '%' || :query || '%' ESCAPE '\'
            OR IFNULL(artist_name, '') LIKE '%' || :query || '%' ESCAPE '\'
            OR IFNULL(album_name, '') LIKE '%' || :query || '%' ESCAPE '\')
        ORDER BY desired_at DESC
        """,
    )
    suspend fun search(query: String): List<DesiredItemEntity>

    @Query(
        """
        SELECT * FROM desired_items
        WHERE (:query = '' OR title LIKE '%' || :query || '%' ESCAPE '\'
            OR IFNULL(artist_name, '') LIKE '%' || :query || '%' ESCAPE '\'
            OR IFNULL(album_name, '') LIKE '%' || :query || '%' ESCAPE '\')
        ORDER BY desired_at DESC
        """,
    )
    fun observeSearch(query: String): Flow<List<DesiredItemEntity>>

    @Query("UPDATE desired_items SET matched_local_id = :localId WHERE id = :id")
    suspend fun setMatchedLocalId(id: String, localId: String?)

    @Query("SELECT COUNT(*) FROM desired_items")
    suspend fun count(): Int

    /**
     * Persist [winner] and delete [loserIds] (other rows that matched the same
     * logical entity under a weaker identity). Single transaction for upgrade safety.
     */
    @Transaction
    suspend fun mergeReplace(winner: DesiredItemEntity, loserIds: List<String>) {
        val existingStrong = getByIdentityKey(winner.identityKey)
        if (existingStrong != null && existingStrong.id != winner.id) {
            // Target key already owned — fold into that row, drop winner id + losers.
            val folded = existingStrong.copy(
                title = winner.title.ifBlank { existingStrong.title },
                artistName = winner.artistName ?: existingStrong.artistName,
                albumName = winner.albumName ?: existingStrong.albumName,
                musicbrainzId = winner.musicbrainzId ?: existingStrong.musicbrainzId,
                deezerId = winner.deezerId ?: existingStrong.deezerId,
                source = if (existingStrong.source == "manual") winner.source else existingStrong.source,
                desiredAt = minOf(existingStrong.desiredAt, winner.desiredAt),
                matchedLocalId = existingStrong.matchedLocalId ?: winner.matchedLocalId,
                note = winner.note ?: existingStrong.note,
                imageUrl = winner.imageUrl ?: existingStrong.imageUrl,
                description = winner.description ?: existingStrong.description,
                extraJson = winner.extraJson ?: existingStrong.extraJson,
            )
            update(folded)
            if (winner.id != folded.id) deleteById(winner.id)
            for (id in loserIds) {
                if (id != folded.id) deleteById(id)
            }
            return
        }
        val prior = getById(winner.id)
        if (prior == null) {
            insert(winner)
        } else {
            update(winner)
        }
        for (id in loserIds) {
            if (id != winner.id) deleteById(id)
        }
    }
}

// ── Sync skip album queue (ADR-0139) ───────────────────────────────────────────

@Dao
interface SyncSkipAlbumDao {
    companion object {
        /**
         * Permanent failure threshold. Rows at/above this stay in the table so
         * trackless poison albums are excluded from pending until force resync
         * (do not delete-to-suppress — that re-pends forever).
         */
        const val MAX_FAIL_COUNT = 10
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: SyncSkipAlbumEntity)

    @Query("SELECT * FROM sync_skip_albums WHERE album_id = :albumId")
    suspend fun get(albumId: String): SyncSkipAlbumEntity?

    /**
     * Record a failed getAlbum: insert or bump fail_count. Returns the new count.
     * Keep the row when count reaches [MAX_FAIL_COUNT] — [getRetryableIds] /
     * [getExhaustedIds] suppress retries until force.
     */
    @Transaction
    suspend fun recordFailure(albumId: String, reason: String, nowMs: Long = System.currentTimeMillis()): Int {
        val prior = get(albumId)
        val next = (prior?.failCount ?: 0) + 1
        upsert(
            SyncSkipAlbumEntity(
                albumId = albumId,
                failedAt = nowMs,
                reason = reason,
                failCount = next,
            ),
        )
        return next
    }

    /** Success path only — clear a skip row after a good getAlbum. */
    @Query("DELETE FROM sync_skip_albums WHERE album_id = :albumId")
    suspend fun delete(albumId: String)

    /** Retryable ids — excludes exhausted rows ([fail_count] >= [MAX_FAIL_COUNT]). */
    @Query(
        "SELECT album_id FROM sync_skip_albums WHERE fail_count < :maxFails ORDER BY failed_at ASC",
    )
    suspend fun getRetryableIds(maxFails: Int = MAX_FAIL_COUNT): List<String>

    /** Exhausted poison ids — excluded from pending unless force resync. */
    @Query(
        "SELECT album_id FROM sync_skip_albums WHERE fail_count >= :maxFails ORDER BY failed_at ASC",
    )
    suspend fun getExhaustedIds(maxFails: Int = MAX_FAIL_COUNT): List<String>

    @Query("SELECT album_id FROM sync_skip_albums ORDER BY failed_at ASC")
    suspend fun getAllIds(): List<String>

    @Query("SELECT COUNT(*) FROM sync_skip_albums")
    suspend fun count(): Int
}

// ── Collection cover library + genre covers (ADR 0151) ─────────────────────────

@Dao
interface UserCoverImageDao {
    @Query("SELECT * FROM user_cover_images ORDER BY last_used_at_ms DESC")
    suspend fun getAll(): List<UserCoverImageEntity>

    @Query("SELECT * FROM user_cover_images WHERE id = :id")
    suspend fun getById(id: String): UserCoverImageEntity?

    @Query("SELECT * FROM user_cover_images WHERE relative_path = :relativePath LIMIT 1")
    suspend fun getByRelativePath(relativePath: String): UserCoverImageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: UserCoverImageEntity)

    @Query("UPDATE user_cover_images SET last_used_at_ms = :usedAt WHERE id = :id")
    suspend fun touch(id: String, usedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM user_cover_images WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ArtPaletteCacheDao {
    @Query(
        "SELECT * FROM art_palette_cache WHERE server_scope = :serverScope AND art_key = :artKey LIMIT 1",
    )
    suspend fun get(serverScope: String, artKey: String): ArtPaletteCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: ArtPaletteCacheEntity)

    @Query("DELETE FROM art_palette_cache WHERE server_scope = :serverScope AND art_key = :artKey")
    suspend fun delete(serverScope: String, artKey: String)

    @Query("DELETE FROM art_palette_cache WHERE server_scope = :serverScope")
    suspend fun deleteScope(serverScope: String)

    @Query("DELETE FROM art_palette_cache")
    suspend fun deleteAll()
}

@Dao
interface GenreCoverDao {
    @Query("SELECT * FROM genre_covers WHERE genre_name = :name")
    suspend fun get(name: String): GenreCoverEntity?

    @Query("SELECT * FROM genre_covers")
    suspend fun getAll(): List<GenreCoverEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: GenreCoverEntity)

    @Query(
        "UPDATE genre_covers SET fixed_cover_kind = NULL, fixed_cover_value = NULL, " +
            "updated_at_ms = :updatedAt WHERE genre_name = :name",
    )
    suspend fun clear(name: String, updatedAt: Long = System.currentTimeMillis())

    @Query(
        "UPDATE genre_covers SET fixed_cover_kind = NULL, fixed_cover_value = NULL, " +
            "updated_at_ms = :updatedAt WHERE fixed_cover_kind = 'local' AND fixed_cover_value = :relativePath",
    )
    suspend fun clearPointersTo(relativePath: String, updatedAt: Long = System.currentTimeMillis())

    @Query(
        "SELECT COUNT(*) FROM genre_covers WHERE fixed_cover_kind = 'local' AND fixed_cover_value = :relativePath",
    )
    suspend fun countPointersTo(relativePath: String): Int
}
