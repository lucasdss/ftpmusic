package com.lucasdss.ftpmusic.app.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.lucasdss.ftpmusic.app.party.PartyHostState
import com.lucasdss.ftpmusic.app.party.PartyListeningMode

/**
 * Android Auto Party browse nodes (party-create-readability-auto-spec).
 * Pure MediaItem builders — no catalog / DAO coupling. Lifecycle stays in
 * [MediaSessionCallback] + [com.lucasdss.ftpmusic.app.party.PartySessionController].
 */
object AutoPartyBrowse {
    fun partyFolder(state: PartyHostState): MediaItem {
        val subtitle = when {
            state.active -> state.joinCode?.takeIf { it.isNotBlank() }?.let { "Code $it" } ?: "Live"
            state.starting -> "Starting…"
            else -> "Start a party"
        }
        return folder(
            mediaId = AutoBrowseIds.PARTY,
            title = "Party",
            subtitle = subtitle,
            playable = false,
            browsable = true,
        )
    }

    fun children(state: PartyHostState): List<MediaItem> {
        if (state.active || state.starting) {
            return listOf(activeInfoItem(state))
        }
        return listOf(
            startModeItem(
                mediaId = AutoBrowseIds.PARTY_START_LISTEN_ALONG,
                title = "Listen along",
                subtitle = "Guests hear in their browser",
            ),
            startModeItem(
                mediaId = AutoBrowseIds.PARTY_START_HOST_SPEAKER,
                title = "Shared speaker",
                subtitle = "Guests control this phone",
            ),
        )
    }

    fun item(mediaId: String, state: PartyHostState): MediaItem? = when (mediaId) {
        AutoBrowseIds.PARTY -> partyFolder(state)
        AutoBrowseIds.PARTY_ACTIVE_INFO -> activeInfoItem(state)
        AutoBrowseIds.PARTY_START_LISTEN_ALONG -> startModeItem(
            mediaId = AutoBrowseIds.PARTY_START_LISTEN_ALONG,
            title = "Listen along",
            subtitle = "Guests hear in their browser",
        )
        AutoBrowseIds.PARTY_START_HOST_SPEAKER -> startModeItem(
            mediaId = AutoBrowseIds.PARTY_START_HOST_SPEAKER,
            title = "Shared speaker",
            subtitle = "Guests control this phone",
        )
        else -> null
    }

    fun modeForStartMediaId(mediaId: String): PartyListeningMode? = when (mediaId) {
        AutoBrowseIds.PARTY_START_LISTEN_ALONG -> PartyListeningMode.ListenAlong
        AutoBrowseIds.PARTY_START_HOST_SPEAKER -> PartyListeningMode.HostSpeaker
        else -> null
    }

    fun isPartyMediaId(mediaId: String): Boolean = AutoBrowseIds.isPartyNode(mediaId)

    private fun activeInfoItem(state: PartyHostState): MediaItem {
        val code = state.joinCode?.takeIf { it.isNotBlank() }
        val modeLabel = when (state.listeningMode) {
            PartyListeningMode.ListenAlong -> "Listen along"
            PartyListeningMode.HostSpeaker -> "Shared speaker"
        }
        val title = when {
            state.starting && code == null -> "Starting party…"
            code != null -> "Join code $code"
            else -> "Party active"
        }
        val subtitle = when {
            code != null -> modeLabel
            state.starting -> "Please wait"
            else -> modeLabel
        }
        return folder(
            mediaId = AutoBrowseIds.PARTY_ACTIVE_INFO,
            title = title,
            subtitle = subtitle,
            playable = false,
            browsable = false,
        )
    }

    private fun startModeItem(mediaId: String, title: String, subtitle: String): MediaItem =
        folder(
            mediaId = mediaId,
            title = title,
            subtitle = subtitle,
            playable = true,
            browsable = false,
        )

    private fun folder(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        playable: Boolean,
        browsable: Boolean = true,
    ): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(subtitle)
            .setIsBrowsable(browsable)
            .setIsPlayable(playable)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build()
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(metadata)
            .build()
    }
}
