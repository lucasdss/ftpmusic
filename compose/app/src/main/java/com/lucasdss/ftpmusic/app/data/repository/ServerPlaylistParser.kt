package com.lucasdss.ftpmusic.app.data.repository

import com.lucasdss.ftpmusic.app.data.db.PlaylistEntryEntity
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.ReplayGainParse
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.ui.library.PlaylistView

/** Parsed song row from a Subsonic playlist payload. */
data class ServerPlaylistSong(
    val id: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumId: String?,
    val artistId: String?,
    val duration: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val bitrate: Int?,
    val suffix: String?,
    val contentType: String?,
    val coverArt: String?,
    val path: String?,
    val userRating: Int?,
    val gains: ReplayGainParse.Gains,
) {
    fun toTrackEntity(): TrackEntity = TrackEntity(
        id = id,
        title = title ?: id,
        artist = artist,
        album = album,
        albumId = albumId,
        artistId = artistId,
        durationSeconds = duration,
        trackNumber = trackNumber,
        discNumber = discNumber,
        bitrate = bitrate,
        suffix = suffix,
        contentType = contentType,
        coverArtUrl = coverArt,
        path = path,
        userRating = userRating,
        rgTrackGain = gains.trackGain,
        rgAlbumGain = gains.albumGain,
        rgTrackPeak = gains.trackPeak,
        rgAlbumPeak = gains.albumPeak,
    )

    fun toTrack(): Track = with(ReplayGainParse) {
        Track(
            id = id,
            title = title ?: "Unknown",
            artist = artist,
            artistId = artistId,
            album = album,
            albumId = albumId,
            duration = duration,
            trackNumber = trackNumber,
            discNumber = discNumber,
            bitrate = bitrate,
            suffix = suffix,
            contentType = contentType,
            path = path,
            coverArt = coverArt,
            userRating = userRating,
        ).withReplayGain(gains)
    }
}

/** Parsed `getPlaylist` envelope. */
data class ParsedServerPlaylist(
    val id: String,
    val name: String?,
    val comment: String?,
    val owner: String?,
    val isPublic: Boolean?,
    val songCount: Int?,
    val coverArt: String?,
    val songs: List<ServerPlaylistSong>,
) {
    val effectiveSongCount: Int get() = songCount ?: songs.size

    /** Claimed songs but no parseable entries — never wipe local rows. */
    val isMalformed: Boolean get() = songs.isEmpty() && (songCount ?: 0) > 0
}

/** Parsed `getPlaylists` inventory row. */
data class ServerPlaylistSummary(
    val id: String,
    val name: String,
    val trackCount: Int,
)

/**
 * Single parser for Subsonic playlist payloads shared by import, silent refresh,
 * detail refresh/sync, and the server import picker.
 */
object ServerPlaylistParser {
    fun parsePlaylist(response: Map<String, Any>, fallbackId: String): ParsedServerPlaylist? {
        val sr = response["subsonic-response"] as? Map<*, *> ?: return null
        val pl = sr["playlist"] as? Map<*, *> ?: return null
        val songs = asList(pl["entry"]).mapNotNull { parseSong(it) }
        return ParsedServerPlaylist(
            id = pl["id"] as? String ?: fallbackId,
            name = pl["name"] as? String,
            comment = pl["comment"] as? String,
            owner = pl["owner"] as? String,
            isPublic = pl["public"] as? Boolean,
            songCount = (pl["songCount"] as? Number)?.toInt(),
            coverArt = pl["coverArt"] as? String,
            songs = songs,
        )
    }

    fun parseInventory(response: Map<String, Any>): List<ServerPlaylistSummary> {
        val sr = response["subsonic-response"] as? Map<*, *> ?: return emptyList()
        val pls = sr["playlists"] as? Map<*, *> ?: return emptyList()
        return asList(pls["playlist"]).mapNotNull { p ->
            val m = p as? Map<*, *> ?: return@mapNotNull null
            val id = m["id"] as? String ?: return@mapNotNull null
            ServerPlaylistSummary(
                id = id,
                name = m["name"] as? String ?: "",
                trackCount = (m["songCount"] as? Number)?.toInt() ?: 0,
            )
        }
    }

    fun toPlaylistViews(response: Map<String, Any>): List<PlaylistView> =
        parseInventory(response).map { PlaylistView(id = it.id, name = it.name, trackCount = it.trackCount) }

    private fun parseSong(raw: Any?): ServerPlaylistSong? {
        val m = raw as? Map<*, *> ?: return null
        val id = m["id"] as? String ?: return null
        return ServerPlaylistSong(
            id = id,
            title = m["title"] as? String,
            artist = m["artist"] as? String,
            album = m["album"] as? String,
            albumId = m["albumId"] as? String,
            artistId = m["artistId"] as? String,
            duration = (m["duration"] as? Number)?.toInt(),
            trackNumber = (m["track"] as? Number)?.toInt(),
            discNumber = (m["discNumber"] as? Number)?.toInt(),
            bitrate = (m["bitRate"] as? Number)?.toInt(),
            suffix = m["suffix"] as? String,
            contentType = m["contentType"] as? String,
            coverArt = m["coverArt"] as? String,
            path = m["path"] as? String,
            userRating = (m["userRating"] as? Number)?.toInt(),
            gains = ReplayGainParse.fromSongMap(m),
        )
    }

    /** Subsonic JSON servers may emit a single element as an object or array. */
    internal fun asList(value: Any?): List<*> = when (value) {
        is List<*> -> value
        is Map<*, *> -> listOf<Any?>(value)
        else -> emptyList<Any?>()
    }
}

internal fun List<PlaylistEntryEntity>.entrySnapshot(): List<Pair<String, Int>> =
    map { it.trackId to it.position }
