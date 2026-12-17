package com.lucasdss.ftpmusic.app.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import com.lucasdss.ftpmusic.app.data.model.Track

/**
 * Pure helpers for Media3 [MediaSession.Callback.onPlaybackResumption] (ADR-0087/0088).
 * Builds local-metadata MediaItems from Room-saved queue — no network on critical path.
 */
object PlaybackResumptionMapper {

    /** Hard cap for onGetSession wait while BT restore seats (ADR-0088). */
    const val ON_GET_SESSION_WAIT_MS = 400L

    /** Android 17 = API 37 background-audio WIU gate. */
    const val ANDROID_17_API = 37

    /** True when MediaService should skip Room restore overwrite. */
    fun shouldSkipQueueRestore(mediaItemCount: Int, isCasting: Boolean): Boolean = isCasting || mediaItemCount > 0

    /**
     * ADR-0154: when Path B BT resume is enabled, background A2DP always attempts
     * `play()` after seat (Symfonium-class Bluetooth auto play), including API ≥37.
     * AudioHardening mute is handled by [PlaySuppressionWatch] + seated media notif.
     * [sdkInt] retained for call-site compatibility / tests.
     */
    @Suppress("UNUSED_PARAMETER")
    fun shouldBackgroundAutoplay(sdkInt: Int): Boolean = true

    /**
     * After BT seat: play when background autoplay is allowed **or** the wake was
     * a Resume-notification tap (user-initiated WIU; ADR-0133).
     */
    fun shouldPlayAfterBtSeat(sdkInt: Int, userInitiated: Boolean): Boolean =
        userInitiated || shouldBackgroundAutoplay(sdkInt)

    /**
     * Migrate persisted stream URLs (legacy pipe / 127.0.0.1:9000 proxy) to a
     * playable remote URL aligned with [trackId] — same rules as PlaybackManager.
     */
    fun migrateStreamUrl(trackId: String, serverUrl: String): String {
        val cleanUrl = serverUrl.substringBefore("|")
        val migrated = if (cleanUrl.contains("127.0.0.1:9000/stream") && cleanUrl.contains("url=")) {
            val urlIdx = cleanUrl.indexOf("url=")
            val encoded = cleanUrl.substring(urlIdx + 4).substringBefore('&')
            try {
                java.net.URLDecoder.decode(encoded, "UTF-8")
            } catch (_: Exception) {
                cleanUrl
            }
        } else {
            cleanUrl
        }
        return alignStreamUrlToTrackId(trackId, migrated)
    }

    /**
     * Build resumption playlist from [saved]. Returns null when queue empty
     * (caller should fail the future — never return empty MediaItemsWithStartPosition).
     */
    fun toMediaItemsWithStartPosition(
        saved: SavedQueueState,
        artworkUriFor: (Track) -> Uri? = { null },
    ): MediaSession.MediaItemsWithStartPosition? {
        if (saved.tracks.isEmpty()) return null
        val urls = saved.urls
        val items = saved.tracks.mapIndexed { index, track ->
            val rawUrl = urls.getOrNull(index).orEmpty()
            val isRadio = AutoBrowseIds.isRadioMediaId(track.id)
            // ADR-0136: radio streams keep raw URL — migrateStreamUrl is Subsonic-only.
            val url = when {
                rawUrl.isBlank() -> ""
                isRadio -> rawUrl
                else -> migrateStreamUrl(track.id, rawUrl)
            }
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album ?: "")
                .apply {
                    if (isRadio) {
                        setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    }
                    artworkUriFor(track)?.let { setArtworkUri(it) }
                    setExtras(
                        Bundle().apply {
                            putLong("duration", (track.duration ?: 0) * 1000L)
                            putString("type", if (isRadio) "radio" else "music")
                            putString("artistId", track.artistId)
                            putString("albumId", track.albumId)
                            with(ReplayGainUtil) {
                                putReplayGainExtras(
                                    trackGain = track.rgTrackGain,
                                    albumGain = track.rgAlbumGain,
                                    trackPeak = track.rgTrackPeak,
                                    albumPeak = track.rgAlbumPeak,
                                    localGain = track.rgLocalGain,
                                    localPeak = track.rgLocalPeak,
                                    hasLocalAudio = track.hasLocalAudio,
                                )
                            }
                        },
                    )
                }
                .build()
            val builder = MediaItem.Builder()
                .setMediaId(track.id)
                .setMediaMetadata(metadata)
            if (url.isNotBlank()) {
                builder.setUri(url)
            }
            builder.build()
        }
        val startIndex = saved.currentIndex.coerceIn(0, items.lastIndex)
        return MediaSession.MediaItemsWithStartPosition(
            items,
            startIndex,
            saved.positionMs.coerceAtLeast(0L),
        )
    }

    /** Snapshot already-seated player as resumption playlist (skip overwrite). */
    fun fromPlayer(player: Player): MediaSession.MediaItemsWithStartPosition? {
        val count = player.mediaItemCount
        if (count <= 0) return null
        val items = (0 until count).map { player.getMediaItemAt(it) }
        val index = player.currentMediaItemIndex.coerceIn(0, items.lastIndex)
        return MediaSession.MediaItemsWithStartPosition(
            items,
            index,
            player.currentPosition.coerceAtLeast(0L),
        )
    }

    fun applyTransportExtras(player: Player, repeatMode: Int, shuffleEnabled: Boolean) {
        player.repeatMode = repeatMode
        player.shuffleModeEnabled = shuffleEnabled
    }

    /** Pure gate: binder may wait only while restore in flight and player empty. */
    fun shouldWaitForRestoreOnGetSession(playerEmpty: Boolean, restoreInFlight: Boolean): Boolean =
        playerEmpty && restoreInFlight
}
