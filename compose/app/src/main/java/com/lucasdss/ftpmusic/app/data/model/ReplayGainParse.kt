package com.lucasdss.ftpmusic.app.data.model

/**
 * OpenSubsonic `Child.replayGain` parser shared by album/search sync and densify.
 * Spec: specs/replaygain-loudness-spec.md
 */
object ReplayGainParse {
    data class Gains(
        val trackGain: Float? = null,
        val albumGain: Float? = null,
        val trackPeak: Float? = null,
        val albumPeak: Float? = null,
    ) {
        val hasAny: Boolean
            get() = trackGain != null || albumGain != null || trackPeak != null || albumPeak != null
    }

    fun fromSongMap(m: Map<*, *>?): Gains {
        if (m == null) return Gains()
        val rg = m["replayGain"] as? Map<*, *> ?: return Gains()
        return Gains(
            trackGain = finiteOrNull((rg["trackGain"] as? Number)?.toFloat()),
            albumGain = finiteOrNull((rg["albumGain"] as? Number)?.toFloat()),
            trackPeak = finiteOrNull((rg["trackPeak"] as? Number)?.toFloat())?.takeIf { it > 0f },
            albumPeak = finiteOrNull((rg["albumPeak"] as? Number)?.toFloat())?.takeIf { it > 0f },
        )
    }

    private fun finiteOrNull(value: Float?): Float? =
        value?.takeIf { it.isFinite() }

    fun Track.withReplayGain(gains: Gains): Track = copy(
        rgTrackGain = gains.trackGain,
        rgAlbumGain = gains.albumGain,
        rgTrackPeak = gains.trackPeak,
        rgAlbumPeak = gains.albumPeak,
    )

    /** Overlay Room tags / local LUFS / hasLocalAudio onto a playback [Track]. */
    fun Track.withRoomLoudness(
        rgTrackGain: Float? = null,
        rgAlbumGain: Float? = null,
        rgTrackPeak: Float? = null,
        rgAlbumPeak: Float? = null,
        rgLocalGain: Float? = null,
        rgLocalPeak: Float? = null,
        hasLocalAudio: Boolean = false,
    ): Track = copy(
        rgTrackGain = this.rgTrackGain ?: rgTrackGain,
        rgAlbumGain = this.rgAlbumGain ?: rgAlbumGain,
        rgTrackPeak = this.rgTrackPeak ?: rgTrackPeak,
        rgAlbumPeak = this.rgAlbumPeak ?: rgAlbumPeak,
        rgLocalGain = this.rgLocalGain ?: rgLocalGain,
        rgLocalPeak = this.rgLocalPeak ?: rgLocalPeak,
        hasLocalAudio = this.hasLocalAudio || hasLocalAudio,
    )
}
