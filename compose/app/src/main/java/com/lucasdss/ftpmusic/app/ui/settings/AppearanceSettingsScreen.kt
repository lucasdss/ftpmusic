package com.lucasdss.ftpmusic.app.ui.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cache.CellularMediaPolicy
import com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort
import com.lucasdss.ftpmusic.app.playback.BatteryOptimizationHelper
import com.lucasdss.ftpmusic.app.playback.DefaultMusicRoleHelper
import com.lucasdss.ftpmusic.app.ui.BrandBg
import com.lucasdss.ftpmusic.app.ui.BrandPurple
import com.lucasdss.ftpmusic.app.ui.BrandTeal
import com.lucasdss.ftpmusic.app.ui.Muted
import com.lucasdss.ftpmusic.app.ui.NavUnselected
import com.lucasdss.ftpmusic.app.ui.Surface
import com.lucasdss.ftpmusic.app.ui.adp
import com.lucasdss.ftpmusic.app.ui.components.ConfirmationSheet
import com.lucasdss.ftpmusic.app.ui.components.MetricRow
import com.lucasdss.ftpmusic.app.ui.components.OverwriteBehaviorOption
import com.lucasdss.ftpmusic.app.ui.components.SectionCard
import com.lucasdss.ftpmusic.app.ui.components.SectionDivider
import com.lucasdss.ftpmusic.app.ui.components.SectionLabel
import com.lucasdss.ftpmusic.app.ui.components.SectionRow
import com.lucasdss.ftpmusic.app.ui.components.SectionToggleRow
import com.lucasdss.ftpmusic.app.ui.components.SegmentedChip
import com.lucasdss.ftpmusic.app.ui.components.SegmentedChipRow
import com.lucasdss.ftpmusic.app.ui.components.SettingsPageScaffold
import com.lucasdss.ftpmusic.app.ui.components.SystemStatusRow
import com.lucasdss.ftpmusic.app.ui.components.UpdateCheckRow
import com.lucasdss.ftpmusic.app.ui.components.formatBytes
import com.lucasdss.ftpmusic.app.ui.components.formatDurationMs
import com.lucasdss.ftpmusic.app.ui.components.openPlayStoreListing
import com.lucasdss.ftpmusic.app.ui.components.settingsTextFieldColors
import com.lucasdss.ftpmusic.app.ui.components.timeAgo
import com.lucasdss.ftpmusic.app.ui.cornerL
import com.lucasdss.ftpmusic.app.ui.cornerS
import com.lucasdss.ftpmusic.app.ui.iconSmall
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL
import com.lucasdss.ftpmusic.app.ui.spacingXS
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingL
import com.lucasdss.ftpmusic.app.ui.textHeadingM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelL
import com.lucasdss.ftpmusic.app.ui.textLabelM
import com.lucasdss.ftpmusic.app.ui.textLabelS

@Composable
fun AppearanceSettingsScreen(
    onBack: () -> Unit = {},
    scrollToAnchor: String? = null,
    viewModel: SettingsViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SettingsPageScaffold(title = stringResource(R.string.settings_page_appearance), onBack = onBack) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            SectionLabel("List chrome")
            SectionCard {
                SectionToggleRow(
                    label = "Like and dislike on track lists",
                    subtitle = "Hide to give titles more room; Now Playing keeps thumbs",
                    checked = state.listChromePrefs.showListReactions,
                    onToggle = { viewModel.setShowListReactions(it) },
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Duration on track lists",
                    subtitle = "Show track length on the title line",
                    checked = state.listChromePrefs.showListDuration,
                    onToggle = { viewModel.setShowListDuration(it) },
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Track numbers on albums",
                    subtitle = "Show album disc/track tags; hide to free title space",
                    checked = state.listChromePrefs.showAlbumTrackNumbers,
                    onToggle = { viewModel.setShowAlbumTrackNumbers(it) },
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Numbers on playlists and mixes",
                    subtitle = "Sequence order on playlists, Daily Mix, and artist songs",
                    checked = state.listChromePrefs.showListSequence,
                    onToggle = { viewModel.setShowListSequence(it) },
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Scroll lists to now playing",
                    subtitle = "Center the playing track in playlists, albums, mixes, and queue",
                    checked = state.listChromePrefs.autoCenterNowPlaying,
                    onToggle = { viewModel.setAutoCenterNowPlaying(it) },
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Prefer iTunes album art",
                    subtitle = "Use iTunes artwork instead of Navidrome when available",
                    checked = state.preferItunesArt,
                    onToggle = { viewModel.setPreferItunesArt(it) },
                )
            }

            Spacer(Modifier.height(spacingXL()))

            // ═══ Collection cover style packs (ADR-0151 / ADR-0173 radios) ═══
            Column(Modifier.settingsScrollAnchor(SettingsAnchors.COVER_STYLE_PACK, scrollToAnchor)) {
                SectionLabel("Covers")
                SectionCard {
                    Text(
                        "Used for genres and for mixes/playlists without a custom cover. Mixes default to the active style pack; choose Track collage or an album cover anytime. Change pack anytime — your uploads stay.",
                        color = Color(0xFF888888),
                        fontSize = textLabelS(),
                        modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
                    )
                    val packs = state.coverStylePacks.ifEmpty {
                        listOf(
                            "anime" to "Anime",
                            "futuristic" to "Futuristic",
                            "vintage" to "Vintage",
                            "watercolor" to "Watercolor",
                            "noir" to "Noir",
                        )
                    }
                    packs.forEachIndexed { index, (id, label) ->
                        CoverStylePackOption(
                            packId = id,
                            label = label,
                            subtitle = if (state.coverStylePackId == id) "Active" else "Tap to use this pack",
                            selected = state.coverStylePackId == id,
                            onClick = { viewModel.setCoverStylePack(id) },
                        )
                        if (index < packs.lastIndex) SectionDivider()
                    }
                }
            }

            Spacer(Modifier.height(spacingXL()))

            SectionLabel("Chrome & feedback")
            SectionCard {
                SectionToggleRow(
                    label = "Search lyrics",
                    subtitle = "Include cached lyrics in local search (rebuilds within ~500ms)",
                    checked = state.searchLyricsEnabled,
                    onToggle = { viewModel.setSearchLyricsEnabled(it) },
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Hide navigation labels",
                    subtitle = "Show icons only in the bottom bar",
                    checked = state.hideNavLabels,
                    onToggle = { viewModel.setHideNavLabels(it) },
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Player haptics",
                    subtitle = "Subtle vibration when scrubbing and on play/pause",
                    checked = state.playerHapticsEnabled,
                    onToggle = { viewModel.setPlayerHapticsEnabled(it) },
                )
            }

            Spacer(Modifier.height(spacingXL()))

            // ═══ Album track order (ADR-0152) ═══
            Column(Modifier.settingsScrollAnchor(SettingsAnchors.ALBUM_TRACK_SORT, scrollToAnchor)) {
                SectionLabel(stringResource(R.string.settings_album_track_order_title))
                SectionCard {
                    Text(
                        stringResource(R.string.settings_album_track_order_sub),
                        color = Color(0xFF888888),
                        fontSize = textLabelS(),
                        modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
                    )
                    val trackSort = state.albumTrackSort
                    AlbumTrackSortOption(
                        sort = AlbumTrackSort.DISC_TRACK,
                        label = stringResource(R.string.settings_album_track_order_disc),
                        subtitle = stringResource(R.string.settings_album_track_order_disc_sub),
                        selected = trackSort == AlbumTrackSort.DISC_TRACK,
                        onClick = { viewModel.setAlbumTrackSort(AlbumTrackSort.DISC_TRACK) },
                    )
                    SectionDivider()
                    AlbumTrackSortOption(
                        sort = AlbumTrackSort.PLAY_COUNT_DESC,
                        label = stringResource(R.string.settings_album_track_order_most),
                        subtitle = stringResource(R.string.settings_album_track_order_most_sub),
                        selected = trackSort == AlbumTrackSort.PLAY_COUNT_DESC,
                        onClick = { viewModel.setAlbumTrackSort(AlbumTrackSort.PLAY_COUNT_DESC) },
                    )
                    SectionDivider()
                    AlbumTrackSortOption(
                        sort = AlbumTrackSort.PLAY_COUNT_ASC,
                        label = stringResource(R.string.settings_album_track_order_least),
                        subtitle = stringResource(R.string.settings_album_track_order_least_sub),
                        selected = trackSort == AlbumTrackSort.PLAY_COUNT_ASC,
                        onClick = { viewModel.setAlbumTrackSort(AlbumTrackSort.PLAY_COUNT_ASC) },
                    )
                }
            }
        }
    }
}

/**
 * Thin wrapper so each album-order row gets a stable test tag
 * ([OverwriteBehaviorOption] does not accept a modifier).
 */
@Composable
private fun AlbumTrackSortOption(
    sort: AlbumTrackSort,
    label: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(Modifier.testTag("settings_album_track_sort_${sort.key}")) {
        OverwriteBehaviorOption(
            label = label,
            subtitle = subtitle,
            selected = selected,
            onClick = onClick,
        )
    }
}

/** Exclusive cover-pack radio (ADR-0173) — same pattern as album track order. */
@Composable
private fun CoverStylePackOption(
    packId: String,
    label: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(Modifier.testTag("settings_cover_pack_$packId")) {
        OverwriteBehaviorOption(
            label = label,
            subtitle = subtitle,
            selected = selected,
            onClick = onClick,
        )
    }
}
