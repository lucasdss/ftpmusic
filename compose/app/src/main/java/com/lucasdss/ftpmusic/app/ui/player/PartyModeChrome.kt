package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.ui.BrandPurple
import com.lucasdss.ftpmusic.app.ui.BrandTeal

/** Top-bar / banner chrome tokens for an active party listening mode. */
object PartyModeChrome {
    enum class IconKind {
        Speaker,
        Headphones,
    }

    fun accent(mode: PartyListeningMode): Color =
        when (mode) {
            PartyListeningMode.HostSpeaker -> BrandTeal
            PartyListeningMode.ListenAlong -> BrandPurple
        }

    fun iconKind(mode: PartyListeningMode): IconKind =
        when (mode) {
            PartyListeningMode.HostSpeaker -> IconKind.Speaker
            PartyListeningMode.ListenAlong -> IconKind.Headphones
        }

    fun icon(mode: PartyListeningMode): ImageVector =
        when (iconKind(mode)) {
            IconKind.Speaker -> Icons.Default.Speaker
            IconKind.Headphones -> Icons.Default.Headphones
        }

    fun modeLabelRes(mode: PartyListeningMode): Int =
        when (mode) {
            PartyListeningMode.HostSpeaker -> R.string.player_party_mode_host_speaker
            PartyListeningMode.ListenAlong -> R.string.player_party_mode_listen_along
        }

    /** "Party live · Shared speaker" or with join code suffix. */
    fun liveBannerText(live: String, modeLabel: String, joinCodeLabel: String?): String {
        val base = "$live · $modeLabel"
        return if (!joinCodeLabel.isNullOrBlank()) "$base · $joinCodeLabel" else base
    }
}

@Composable
fun partyLiveBannerLabel(
    mode: PartyListeningMode,
    joinCode: String?,
): String {
    val live = stringResource(R.string.player_party_live)
    val modeLabel = stringResource(PartyModeChrome.modeLabelRes(mode))
    val join = if (!joinCode.isNullOrBlank()) {
        stringResource(R.string.player_party_join_code, joinCode)
    } else {
        null
    }
    return PartyModeChrome.liveBannerText(live, modeLabel, join)
}
