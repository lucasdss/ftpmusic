package com.lucasdss.ftpmusic.app.playback

/** What the user just banned. */
sealed interface DislikeBan {
    data class Track(val trackId: String) : DislikeBan
    data class Album(val albumId: String) : DislikeBan
    data class Artist(val artistId: String) : DislikeBan
}

/** The song that is on, or one later queue row. */
data class DislikeSubject(
    val trackId: String?,
    val albumId: String?,
    val artistId: String?,
    val artistName: String?,
)

/** One merged-queue row used to decide autoplay-tail removal. */
data class QueueDislikeRow(
    val index: Int,
    val mediaId: String,
    val albumId: String?,
    val artistId: String?,
    val artistName: String?,
    val autoplay: Boolean,
)

/**
 * Skip-on-dislike rules. Missing or unreadable pref means on.
 * A name match applies only when a current id or the banned artist id is absent.
 */
object DislikeSkipPolicy {
    fun enabled(raw: String?): Boolean = raw?.toBooleanStrictOrNull() ?: true

    fun shouldSkip(
        enabled: Boolean,
        subject: DislikeSubject,
        ban: DislikeBan,
        banArtistName: String?,
    ): Boolean = enabled && matches(ban, subject, banArtistName)

    fun matches(ban: DislikeBan, subject: DislikeSubject, banArtistName: String?): Boolean = when (ban) {
        is DislikeBan.Track -> {
            val id = subject.trackId?.takeIf { it.isNotBlank() }
            id != null && id == ban.trackId
        }
        is DislikeBan.Album -> {
            val album = subject.albumId?.takeIf { it.isNotBlank() }
            ban.albumId.isNotBlank() && album == ban.albumId
        }
        is DislikeBan.Artist -> {
            val currentId = subject.artistId?.takeIf { it.isNotBlank() }
            val banId = ban.artistId.takeIf { it.isNotBlank() }
            if (currentId != null && banId != null) {
                currentId == banId
            } else {
                val left = subject.artistName?.trim().orEmpty()
                val right = banArtistName?.trim().orEmpty()
                left.isNotEmpty() && right.isNotEmpty() && left.equals(right, ignoreCase = true)
            }
        }
    }

    /** Later autoplay rows the ban covers. The current index stays. */
    fun laterAutoplayIndices(
        rows: List<QueueDislikeRow>,
        currentIndex: Int,
        ban: DislikeBan,
        banArtistName: String?,
    ): List<Int> {
        if (currentIndex < 0) return emptyList()
        return rows.mapNotNull { row ->
            if (!row.autoplay || row.index <= currentIndex) return@mapNotNull null
            val subject = DislikeSubject(row.mediaId, row.albumId, row.artistId, row.artistName)
            if (matches(ban, subject, banArtistName)) row.index else null
        }
    }
}

/** Party playback keeps its queue. Otherwise return later autoplay matches. */
internal fun dislikeTrimIndices(
    partyBlocks: Boolean,
    rows: List<QueueDislikeRow>,
    currentIndex: Int,
    ban: DislikeBan,
    banArtistName: String?,
): List<Int> {
    if (partyBlocks) return emptyList()
    return DislikeSkipPolicy.laterAutoplayIndices(rows, currentIndex, ban, banArtistName)
}
