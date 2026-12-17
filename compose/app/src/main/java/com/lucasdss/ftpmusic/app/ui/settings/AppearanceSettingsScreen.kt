package com.lucasdss.ftpmusic.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.ThemeCatalog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.sort.AlbumTrackSort
import com.lucasdss.ftpmusic.app.playback.PlaybackViewModel
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.PlayerSeekStyle
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.OverwriteBehaviorOption
import com.lucasdss.ftpmusic.app.ui.components.SectionCard
import com.lucasdss.ftpmusic.app.ui.components.SectionDivider
import com.lucasdss.ftpmusic.app.ui.components.SectionLabel
import com.lucasdss.ftpmusic.app.ui.components.SectionToggleRow
import com.lucasdss.ftpmusic.app.ui.components.SettingsPageScaffold
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingXL
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelM
import com.lucasdss.ftpmusic.app.ui.textLabelS
import com.lucasdss.ftpmusic.app.ui.textMicro

@Composable
fun AppearanceSettingsScreen(
    onBack: () -> Unit = {},
    scrollToAnchor: String? = null,
    viewModel: SettingsViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    ),
    playbackViewModel: PlaybackViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var systemTouch by remember {
        mutableStateOf(SystemTouchFeedback.read(context.contentResolver))
    }
    var showSystemHapticsDialog by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                systemTouch = SystemTouchFeedback.read(context.contentResolver)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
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

            // ═══ Coupled app themes (ADR-0194 / ADR-0151 covers) ═══
            Column(Modifier.settingsScrollAnchor(SettingsAnchors.COVER_STYLE_PACK, scrollToAnchor)) {
                SectionLabel(stringResource(R.string.settings_theme_section))
                SectionCard {
                    Text(
                        stringResource(R.string.settings_theme_section_sub),
                        color = LocalFtpColors.current.muted,
                        fontSize = textLabelS(),
                        modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
                    )
                    val packs = state.coverStylePacks.ifEmpty {
                        listOf(
                            "classic" to "Classic",
                            "anime" to "Anime",
                            "futuristic" to "Futuristic",
                            "vintage" to "Vintage",
                            "watercolor" to "Watercolor",
                            "noir" to "Noir",
                        )
                    }
                    packs.forEach { (id, label) ->
                        val displayLabel = if (id == "classic") {
                            stringResource(R.string.settings_theme_classic_label)
                        } else {
                            label
                        }
                        CoverStylePackOption(
                            packId = id,
                            label = displayLabel,
                            subtitle = if (state.coverStylePackId == id) {
                                stringResource(R.string.settings_theme_active)
                            } else {
                                stringResource(R.string.settings_theme_tap)
                            },
                            selected = state.coverStylePackId == id,
                            onClick = { viewModel.setCoverStylePack(id) },
                        )
                    }
                    SectionDivider()
                    SectionToggleRow(
                        label = stringResource(R.string.settings_themed_cover_art),
                        subtitle = stringResource(R.string.settings_themed_cover_art_sub),
                        checked = state.themedCoverArt,
                        onToggle = { viewModel.setThemedCoverArt(it) },
                        testTagId = "settings_themed_cover_art",
                    )
                }
            }

            Spacer(Modifier.height(spacingXL()))

            SectionLabel(stringResource(R.string.settings_player_chrome_title))
            SectionCard {
                SectionToggleRow(
                    label = stringResource(R.string.settings_player_chrome_sleep),
                    subtitle = stringResource(R.string.settings_player_chrome_sleep_sub),
                    checked = state.playerChromePrefs.showSleepTimer,
                    onToggle = { enabled ->
                        if (!enabled) playbackViewModel.cancelSleepTimer()
                        viewModel.setShowSleepTimer(enabled)
                    },
                    testTagId = "settings_player_show_sleep",
                )
                SectionDivider()
                SectionToggleRow(
                    label = stringResource(R.string.settings_player_chrome_lyrics),
                    subtitle = stringResource(R.string.settings_player_chrome_lyrics_sub),
                    checked = state.playerChromePrefs.showLyricsChip,
                    onToggle = { viewModel.setShowLyricsChip(it) },
                    testTagId = "settings_player_show_lyrics",
                )
                SectionDivider()
                SectionToggleRow(
                    label = stringResource(R.string.settings_player_chrome_reactions),
                    subtitle = stringResource(R.string.settings_player_chrome_reactions_sub),
                    checked = state.playerChromePrefs.showReactionsAndRating,
                    onToggle = { viewModel.setShowReactionsAndRating(it) },
                    testTagId = "settings_player_show_reactions",
                )
            }

            Spacer(Modifier.height(spacingXL()))

            SectionLabel(stringResource(R.string.settings_player_seek_style_title))
            SectionCard {
                Text(
                    stringResource(R.string.settings_player_seek_style_sub),
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelS(),
                    modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
                )
                val seekStyle = state.playerChromePrefs.seekStyle
                PlayerSeekStyleOption(
                    style = PlayerSeekStyle.Waveform,
                    label = stringResource(R.string.settings_player_seek_waveform),
                    subtitle = stringResource(R.string.settings_player_seek_waveform_sub),
                    selected = seekStyle == PlayerSeekStyle.Waveform,
                    onClick = { viewModel.setPlayerSeekStyle(PlayerSeekStyle.Waveform) },
                )
                SectionDivider()
                PlayerSeekStyleOption(
                    style = PlayerSeekStyle.GradientLinear,
                    label = stringResource(R.string.settings_player_seek_gradient),
                    subtitle = stringResource(R.string.settings_player_seek_gradient_sub),
                    selected = seekStyle == PlayerSeekStyle.GradientLinear,
                    onClick = { viewModel.setPlayerSeekStyle(PlayerSeekStyle.GradientLinear) },
                )
                SectionDivider()
                PlayerSeekStyleOption(
                    style = PlayerSeekStyle.CapsuleThin,
                    label = stringResource(R.string.settings_player_seek_capsule),
                    subtitle = stringResource(R.string.settings_player_seek_capsule_sub),
                    selected = seekStyle == PlayerSeekStyle.CapsuleThin,
                    onClick = { viewModel.setPlayerSeekStyle(PlayerSeekStyle.CapsuleThin) },
                )
                SectionDivider()
                PlayerSeekStyleOption(
                    style = PlayerSeekStyle.AppleCapsule,
                    label = stringResource(R.string.settings_player_seek_apple),
                    subtitle = stringResource(R.string.settings_player_seek_apple_sub),
                    selected = seekStyle == PlayerSeekStyle.AppleCapsule,
                    onClick = { viewModel.setPlayerSeekStyle(PlayerSeekStyle.AppleCapsule) },
                )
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
                    label = stringResource(R.string.settings_player_haptics),
                    subtitle = if (
                        SystemTouchFeedback.systemOffWhileEnabled(
                            state.playerHapticsEnabled,
                            systemTouch,
                        )
                    ) {
                        stringResource(R.string.settings_player_haptics_sub_system_off)
                    } else {
                        stringResource(R.string.settings_player_haptics_sub)
                    },
                    checked = state.playerHapticsEnabled,
                    onToggle = { enabled ->
                        viewModel.setPlayerHapticsEnabled(enabled)
                        if (SystemTouchFeedback.shouldExplainOnEnable(enabled, systemTouch)) {
                            showSystemHapticsDialog = true
                        }
                    },
                )
            }

            Spacer(Modifier.height(spacingXL()))

            // ═══ Album track order (ADR-0152) ═══
            Column(Modifier.settingsScrollAnchor(SettingsAnchors.ALBUM_TRACK_SORT, scrollToAnchor)) {
                SectionLabel(stringResource(R.string.settings_album_track_order_title))
                SectionCard {
                    Text(
                        stringResource(R.string.settings_album_track_order_sub),
                        color = LocalFtpColors.current.muted,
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
    if (showSystemHapticsDialog) {
        AlertDialog(
            onDismissRequest = { showSystemHapticsDialog = false },
            title = { Text(stringResource(R.string.settings_player_haptics_system_title)) },
            text = { Text(stringResource(R.string.settings_player_haptics_system_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSystemHapticsDialog = false
                        val intent = Intent(Settings.ACTION_SOUND_SETTINGS)
                        try {
                            context.startActivity(intent)
                        } catch (_: ActivityNotFoundException) {
                            // Sound settings is the public screen. Some devices have no match.
                        }
                    },
                    modifier = Modifier.testTag("settings_player_haptics_system_open"),
                ) {
                    Text(stringResource(R.string.settings_player_haptics_system_open))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSystemHapticsDialog = false }) {
                    Text(stringResource(R.string.settings_player_haptics_system_dismiss))
                }
            },
        )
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

/**
 * Exclusive theme radio (ADR-0194) — swatch lives inside the same selectable
 * so TalkBack treats mark + label + preview as one radio.
 */
@Composable
private fun CoverStylePackOption(
    packId: String,
    label: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = remember(packId) { ThemeCatalog.colors(packId) }
    Column {
        Row(
            Modifier
                .testTag("settings_cover_pack_$packId")
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                )
                .padding(horizontal = spacingL(), vertical = spacingM())
                .semantics {
                    stateDescription = if (selected) "Selected" else "Not selected"
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .border(
                        2.dp,
                        if (selected) MaterialTheme.colorScheme.primary else LocalFtpColors.current.dimmed,
                        CircleShape,
                    )
                    .padding(3.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                FittingText(
                    text = label,
                    color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                    fontSize = textHeadingS(),
                    minFontSize = textMicro(),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
                FittingText(
                    text = subtitle,
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelM(),
                    minFontSize = textMicro(),
                    maxLines = 2,
                )
            }
            ThemeSwatch(
                packId = packId,
                primary = colors.primary,
                secondary = colors.secondary,
                surface = colors.surface,
            )
        }
        SectionDivider()
    }
}

@Composable
private fun ThemeSwatch(
    packId: String,
    primary: Color,
    secondary: Color,
    surface: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        // Preview dots are decorative; radio label carries theme identity.
        // Keep testTag only so compose tests can prove silence (no CD / not selectable).
        modifier = modifier.clearAndSetSemantics {
            testTag = "theme_swatch_$packId"
        },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(primary),
        )
        Box(
            Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(secondary),
        )
        Box(
            Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(surface)
                .border(1.dp, LocalFtpColors.current.dimmed, CircleShape),
        )
    }
}

/** Exclusive seek-style radio (ADR-0183). */
@Composable
private fun PlayerSeekStyleOption(
    style: PlayerSeekStyle,
    label: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(Modifier.testTag("settings_player_seek_${style.key}")) {
        OverwriteBehaviorOption(
            label = label,
            subtitle = subtitle,
            selected = selected,
            onClick = onClick,
        )
    }
}
