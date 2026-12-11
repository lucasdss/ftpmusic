package com.lucasdss.ftpmusic.app.playback

import android.util.Log
import com.lucasdss.ftpmusic.app.data.db.CachedMetadataDao
import com.lucasdss.ftpmusic.app.data.db.TrackDao
import com.lucasdss.ftpmusic.app.data.security.SecureStorage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * True when skip did not leave the banned item.
 * Cast mid-queue is excluded: the local index can still show the old item
 * while queueNext is in flight. Cast at the end of the queue does pause.
 */
internal fun shouldPauseAfterDislikeSkip(
    casting: Boolean,
    beforeIndex: Int,
    beforeCount: Int,
    beforeMediaId: String?,
    afterIndex: Int,
    afterMediaId: String?,
): Boolean {
    val noNext = beforeCount <= 1 || beforeIndex < 0 || beforeIndex >= beforeCount - 1
    val same = !beforeMediaId.isNullOrBlank() &&
        beforeMediaId == afterMediaId &&
        beforeIndex == afterIndex
    return same && (!casting || noNext)
}

/**
 * After a dislike lands in Room: drop later autoplay copies, optionally skip
 * the current song, and tell the shell to show Undo. Does not seek backward.
 */
@Singleton
class DislikeFollowUp @Inject constructor(
    private val storage: SecureStorage,
    private val playbackManager: PlaybackManager,
    private val playback: PlaybackStateProvider,
    private val trackDao: TrackDao,
    private val metadataDao: CachedMetadataDao,
    private val noticeBus: DislikeNoticeBus,
) {
    suspend fun after(ban: DislikeBan, clearedStar: Boolean, announce: Boolean) {
        val notice = noticeFor(ban, clearedStar)
        try {
            val state = playback.playbackState.value
            val currentId = state.currentTrackId?.takeIf { it.isNotBlank() }
            val entity = currentId?.let { trackDao.getTrack(it) }
            val subject = DislikeSubject(
                trackId = currentId,
                albumId = state.albumId?.takeIf { it.isNotBlank() } ?: entity?.albumId,
                artistId = state.artistId?.takeIf { it.isNotBlank() } ?: entity?.artistId,
                artistName = state.artist?.takeIf { it.isNotBlank() } ?: entity?.artist,
            )
            val banArtistName = (ban as? DislikeBan.Artist)?.artistId
                ?.takeIf { it.isNotBlank() }
                ?.let { metadataDao.getArtistLedgerName(it) }
            val enabled = DislikeSkipPolicy.enabled(storage.get(SecureStorage.KEY_DISLIKE_SKIP_CURRENT))
            withContext(Dispatchers.Main.immediate) {
                playbackManager.removeLaterAutoplayMatches(ban, banArtistName)
                if (DislikeSkipPolicy.shouldSkip(enabled, subject, ban, banArtistName)) {
                    val player = PlayerHolder.player
                    val beforeIndex = player?.currentMediaItemIndex ?: -1
                    val beforeCount = player?.mediaItemCount ?: 0
                    val beforeId = player?.currentMediaItem?.mediaId
                    val casting = PlayerHolder.isCasting
                    playback.skipNext()
                    val after = PlayerHolder.player
                    if (!playbackManager.blocksNativeQueueMutation() &&
                        shouldPauseAfterDislikeSkip(
                            casting = casting,
                            beforeIndex = beforeIndex,
                            beforeCount = beforeCount,
                            beforeMediaId = beforeId,
                            afterIndex = after?.currentMediaItemIndex ?: -1,
                            afterMediaId = after?.currentMediaItem?.mediaId,
                        )
                    ) {
                        after?.pause()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("ftpmusic-fav", "dislike follow-up failed: ${e.message}")
        }
        if (announce) noticeBus.emit(notice)
    }

    private fun noticeFor(ban: DislikeBan, clearedStar: Boolean): DislikeNotice = when (ban) {
        is DislikeBan.Track -> DislikeNotice(
            DislikeNoticeKind.Mixes,
            DislikeUndo.Track(ban.trackId, clearedStar),
        )
        is DislikeBan.Album -> DislikeNotice(
            DislikeNoticeKind.Mixes,
            DislikeUndo.Album(ban.albumId, clearedStar),
        )
        is DislikeBan.Artist -> DislikeNotice(
            DislikeNoticeKind.Artist,
            DislikeUndo.Artist(ban.artistId, clearedStar),
        )
    }
}
