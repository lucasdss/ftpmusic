package com.lucasdss.ftpmusic.app.ui.player

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material3.*
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.BrandPurple
import com.lucasdss.ftpmusic.app.ui.BrandTeal
import com.lucasdss.ftpmusic.app.ui.NavUnselected
import com.lucasdss.ftpmusic.app.ui.Surface
import com.lucasdss.ftpmusic.app.ui.SurfaceElevated
import com.lucasdss.ftpmusic.app.ui.art.ArtBackdrop
import com.lucasdss.ftpmusic.app.ui.components.CoverArtImage
import com.lucasdss.ftpmusic.app.ui.components.DownloadDot
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.InteractiveStarRating
import com.lucasdss.ftpmusic.app.ui.components.ScrollToNowPlayingEffect
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackSheet
import com.lucasdss.ftpmusic.app.ui.player.CastButton
import com.lucasdss.ftpmusic.app.ui.theme.LocalReduceMotion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Unified player UI — adapts between mini (bottom bar) and full (now-playing screen).
 *
 * Mini mode: cover art, title/artist, thin progress (display only — no seek),
 * prev/play/pause/next. Full mode: gradient album art background, large cover,
 * seek/waveform, transport, cast volume, in-player queue sheet + lyrics overlay.
 *
 * Cast picker lives in [CastButton] (header) + [CastDevicePickerDialog] (NavHost).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PlayerBar(
    state: PlayerBarState,
    // High-frequency progress (hoisted out of PlayerBarState: position ticks
    // every 200ms — keeping them in the state object would break parameter
    // equality and recompose the whole player tree 5x/sec. Only the seek-bar
    // region reads these two.)
    position: Long = 0L,
    duration: Long = 0L,
    // Callbacks
    onPlayPause: () -> Unit = {},
    onSkipPrev: () -> Unit = {},
    onSkipNext: () -> Unit = {},
    onSeek: (Float) -> Unit = {},
    onVolumeChange: (Float) -> Unit = {},
    onRepeatToggle: () -> Unit = {},
    onShuffleToggle: () -> Unit = {},
    onToggleLike: () -> Unit = {},
    onToggleDislike: () -> Unit = {},
    onRate: (Int) -> Unit = {},
    onArtistClick: () -> Unit = {},
    onAlbumClick: () -> Unit = {},
    onBack: () -> Unit = {},
    onClick: () -> Unit = {},
    onClearQueue: () -> Unit = {},
    onClearAutoplayQueue: () -> Unit = {},
    onContinuousPlayChange: (Boolean) -> Unit = {},
    onRemoveFromQueue: (Int) -> Unit = {},
    onPlayQueueItem: (Int) -> Unit = {},
    onSleepTimer: () -> Unit = {},
    onCast: () -> Unit = {},
    onMoveQueueItem: (Int, Int) -> Unit = { _, _ -> },
    onBeginQueueReorder: (entryId: Int, fromIndex: Int) -> Unit = { _, _ -> },
    onCommitQueueReorder: () -> Unit = {},
    onShareQueue: () -> Unit = {},
    onSaveQueueAsPlaylist: (String) -> Unit = {},
    onSaveTrackToPlaylist: () -> Unit = {},
    onShareTrack: (
        trackId: String,
        title: String,
        artist: String?,
        action: ShareTrackAction,
        onComplete: () -> Unit,
    ) -> Unit = { _, _, _, _, _ -> },
    onPlayHistoryTrack: (String) -> Unit = {},
    onRemoveFromQueueBatch: (Set<Int>) -> Unit = {},
    onQueueSheetOpened: () -> Unit = {},
    onDismissPlaybackError: () -> Unit = {},
    defaultQueuePlaylistName: String = "Queue",
    partyAvailable: Boolean = false,
    partyActive: Boolean = false,
    partyStarting: Boolean = false,
    partyJoinCode: String? = null,
    partyListeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    onStartParty: () -> Unit = {},
    onEndParty: () -> Unit = {},
    onCopyPartyLink: () -> Unit = {},
    onSharePartyLink: () -> Unit = {},
    onOpenPartyInvite: () -> Unit = {},
    partySuggestionCount: Int = 0,
    onOpenPartySuggestions: () -> Unit = {},
    partyQueuedByByTrackId: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    with(state) {
        if (!expanded) {
            PlayerMiniBar(
                state = state,
                position = position,
                duration = duration,
                onPlayPause = onPlayPause,
                onSkipPrev = onSkipPrev,
                onSkipNext = onSkipNext,
                onClick = onClick,
                partyActive = partyActive,
                partyListeningMode = partyListeningMode,
                partySuggestionCount = partySuggestionCount,
                onOpenPartyInvite = onOpenPartyInvite,
                onOpenPartySuggestions = onOpenPartySuggestions,
                modifier = modifier,
            )
        } else {
            // ═══ FULL SCREEN (NOW PLAYING) — design v4: no tabs, overlays + swipe ════════
            // Hoisted UI state: the sheet/lyrics overlays and the queue drag-follow
            // animation live here so sub-composables stay stateless and skippable.
            var showQueue by remember(state.title, state.artist) { mutableStateOf(false) }
            var showLyrics by remember(state.title, state.artist) { mutableStateOf(false) }
            var showShareTrack by remember(state.title, state.artist) { mutableStateOf(false) }
            // Queue sheet drag-follow: 0f = closed, 1f = fully open. The sheet
            // translates with the finger during the swipe and springs to an anchor
            // on release — the boolean above only gates composition + dismiss.
            val queueOffset = remember(state.title, state.artist) { Animatable(0f) }
            val queueScope = rememberCoroutineScope()
            // Density/config reads hoisted out of the remembers (composable reads
            // are illegal inside remember's calculation lambda).
            val density = LocalDensity.current
            val screenHeightDp = LocalConfiguration.current.screenHeightDp
            val queueSheetHeightPx = remember(density, screenHeightDp) {
                with(density) { screenHeightDp.dp.toPx() }
            }

            // Nested dismiss (ADR-0063): Lyrics → Queue → NP pop. Last-registered
            // callback wins when enabled, so lyrics is registered after queue.
            // PredictiveBackHandler drives finger-follow progress; commit uses the
            // same dismiss path as chrome / swipe (flag on MainActivity).
            val reduceMotion = LocalReduceMotion.current
            var lyricsPredictiveProgress by remember { mutableFloatStateOf(0f) }
            fun openQueueSheet() {
                if (showLyrics) showLyrics = false
                showQueue = true
                onQueueSheetOpened()
            }
            fun openLyrics() {
                if (showQueue) {
                    queueScope.launch {
                        queueOffset.stop()
                        queueOffset.snapTo(0f)
                    }
                    showQueue = false
                }
                showLyrics = true
            }
            PredictiveBackHandler(enabled = showQueue) { progress ->
                try {
                    progress.collect { event ->
                        queueOffset.snapTo((1f - event.progress).coerceIn(0f, 1f))
                    }
                } catch (e: CancellationException) {
                    if (reduceMotion) {
                        queueOffset.snapTo(1f)
                    } else {
                        queueOffset.animateTo(
                            1f,
                            spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                        )
                    }
                    throw e
                }
                queueOffset.snapTo(0f)
                showQueue = false
            }
            PredictiveBackHandler(enabled = showLyrics) { progress ->
                try {
                    progress.collect { event ->
                        lyricsPredictiveProgress = event.progress
                    }
                } catch (e: CancellationException) {
                    lyricsPredictiveProgress = 0f
                    throw e
                }
                showLyrics = false
                lyricsPredictiveProgress = 0f
            }

            // drawBehind ArtBackdrop only — no layout/measure change vs prior full-bleed Box.
            ArtBackdrop(
                scheme = state.colors.coverScheme,
                modifier = modifier.fillMaxSize(),
            ) {
                // Swipe-down + ↓ chrome share onBack (PlayerDragDismissBox).
                // Disabled while queue / lyrics / share sheet is open.
                PlayerDragDismissBox(
                    enabled = npDragDismissEnabled(showQueue, showLyrics, showShareTrack),
                    onDismiss = onBack,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                    ) {
                        PlayerFullHeader(
                            state = state,
                            onBack = onBack,
                            onArtistClick = onArtistClick,
                            onAlbumClick = onAlbumClick,
                            onSleepTimer = onSleepTimer,
                            partyAvailable = partyAvailable,
                            partyActive = partyActive,
                            partyStarting = partyStarting,
                            partyJoinCode = partyJoinCode,
                            partyListeningMode = partyListeningMode,
                            onStartParty = onStartParty,
                            onCopyPartyLink = onCopyPartyLink,
                            onSharePartyLink = onSharePartyLink,
                            onEndParty = onEndParty,
                            onOpenPartyInvite = onOpenPartyInvite,
                            partySuggestionCount = partySuggestionCount,
                            onOpenPartySuggestions = onOpenPartySuggestions,
                        )

                        // ── Main body — fixed layout, no scrolling (design v4) ──
                        PlayerMainBody(
                            state = state,
                            position = position,
                            duration = duration,
                            onPlayPause = onPlayPause,
                            onSkipPrev = onSkipPrev,
                            onSkipNext = onSkipNext,
                            onSeek = onSeek,
                            onVolumeChange = onVolumeChange,
                            onRepeatToggle = onRepeatToggle,
                            onShuffleToggle = onShuffleToggle,
                            onToggleLike = onToggleLike,
                            onToggleDislike = onToggleDislike,
                            onSaveTrackToPlaylist = onSaveTrackToPlaylist,
                            onShareTrack = {
                                if (!state.trackId.isNullOrBlank()) showShareTrack = true
                            },
                            onRate = onRate,
                            onShowLyrics = { openLyrics() },
                            onDismissPlaybackError = onDismissPlaybackError,
                        )
                    }

                    if (showShareTrack) {
                        state.trackId?.takeIf { it.isNotBlank() }?.let { shareId ->
                            ShareTrackSheet(
                                title = state.title.orEmpty(),
                                artist = state.artist,
                                onConfirm = { action, onComplete ->
                                    onShareTrack(
                                        shareId,
                                        state.title.orEmpty(),
                                        state.artist,
                                        action,
                                        onComplete,
                                    )
                                },
                                onDismiss = { showShareTrack = false },
                            )
                        }
                    }

                    // Lyrics under queue peek so peek remains tappable to open
                    // queue (mutual exclusion closes lyrics). Full queue sheet
                    // still covers lyrics when open.
                    PlayerLyricsOverlay(
                        state = state,
                        positionMs = position,
                        durationMs = duration,
                        visible = showLyrics,
                        predictiveProgress = lyricsPredictiveProgress,
                        onDismiss = { showLyrics = false },
                        onSeek = onSeek,
                    )

                    PlayerQueuePanel(
                        state = state,
                        duration = duration,
                        showQueue = showQueue,
                        queueOffset = queueOffset,
                        queueScope = queueScope,
                        queueSheetHeightPx = queueSheetHeightPx,
                        onShowQueueChange = { open ->
                            if (open) openQueueSheet() else {
                                showQueue = false
                            }
                        },
                        onPlayQueueItem = onPlayQueueItem,
                        onRemoveFromQueue = onRemoveFromQueue,
                        onClearQueue = onClearQueue,
                        onClearAutoplayQueue = onClearAutoplayQueue,
                        onContinuousPlayChange = onContinuousPlayChange,
                        onShuffleToggle = onShuffleToggle,
                        onRepeatToggle = onRepeatToggle,
                        onSleepTimer = onSleepTimer,
                        onMoveQueueItem = onMoveQueueItem,
                        onBeginQueueReorder = onBeginQueueReorder,
                        onCommitQueueReorder = onCommitQueueReorder,
                        onShareQueue = onShareQueue,
                        onSaveQueueAsPlaylist = onSaveQueueAsPlaylist,
                        onPlayHistoryTrack = onPlayHistoryTrack,
                        onRemoveFromQueueBatch = onRemoveFromQueueBatch,
                        defaultQueuePlaylistName = defaultQueuePlaylistName,
                        partyAvailable = partyAvailable,
                        partyActive = partyActive,
                        partyListeningMode = partyListeningMode,
                        partySuggestionCount = partySuggestionCount,
                        onStartParty = onStartParty,
                        onEndParty = onEndParty,
                        onCopyPartyLink = onCopyPartyLink,
                        onSharePartyLink = onSharePartyLink,
                        onOpenPartyInvite = onOpenPartyInvite,
                        onOpenPartySuggestions = onOpenPartySuggestions,
                        partyQueuedByByTrackId = partyQueuedByByTrackId,
                    )
                } // closes PlayerDragDismissBox
            }
        }
    } // closes with(state)
}

// ═══ Extracted PlayerBar regions ═══════════════════════════════════════
// The PlayerBar monolith exceeded ART's 64K method-compiler instruction limit
// (33,410 instructions logged every second, flooding logcat). Each region
// below owns a narrow slice of the UI so a 200ms position tick only
// recomposes the regions that read position/duration.

/** Mini (collapsed bottom-bar) mode. */
@Composable
private fun PlayerMiniBar(
    state: PlayerBarState,
    position: Long,
    duration: Long,
    onPlayPause: () -> Unit,
    onSkipPrev: () -> Unit,
    onSkipNext: () -> Unit,
    onClick: () -> Unit,
    partyActive: Boolean = false,
    partyListeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    partySuggestionCount: Int = 0,
    onOpenPartyInvite: () -> Unit = {},
    onOpenPartySuggestions: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    with(state) {
        val miniBgBrush = remember(colors.darkMuted, colors.vibrant) {
            if (colors.darkMuted != null && colors.vibrant != null) {
                Brush.verticalGradient(listOf(colors.darkMuted!!, colors.vibrant!!))
            } else {
                Brush.linearGradient(
                    listOf(Color(0xFF1A1A2E), Color(0xFF1E1A30)),
                    start = Offset(0f, 0f),
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                )
            }
        }
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = spacingS())
                .height(miniPlayerHeight())
                .clip(RoundedCornerShape(cornerL()))
                .background(miniBgBrush)
                .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(cornerL()))
                .clickable { onClick() },
        ) {
            // Progress strip at TOP of mini player (display-only; style from prefs).
            if (duration > 0) {
                val chrome = LocalPlayerChromePrefs.current
                val accent = colors.vibrant ?: BrandTeal
                MiniProgressStrip(
                    style = chrome.seekStyle,
                    fraction = (position.toFloat() / duration).coerceIn(0f, 1f),
                    accent = accent,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = spacingS()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Skip Back button (left) — per updated design spec
                Box(
                    Modifier.size(adp(40f)).background(Color.White.copy(alpha = 0.07f), CircleShape).clickable {
                        onSkipPrev()
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.SkipPrevious,
                        stringResource(R.string.player_previous),
                        modifier = Modifier.size(iconSmall()),
                    )
                }
                Spacer(Modifier.width(spacingXS()))
                // Cover art (small) with cast indicator dot
                Box(Modifier.size(adp(44f))) {
                    if (coverArtUrl != null) {
                        AsyncImage(
                            model = coverArtUrl,
                            contentDescription = "Cover",
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(cornerS())),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Icon(
                            Icons.Default.MusicNote,
                            "No cover",
                            modifier = Modifier.fillMaxSize().padding(spacingS()),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Cast indicator dot — bottom-right when casting
                    if (isCasting) {
                        Box(
                            modifier = Modifier
                                .size(adp(6f))
                                .clip(CircleShape)
                                .background(BrandTeal)
                                .align(Alignment.BottomEnd),
                        )
                    }
                }
                Spacer(Modifier.width(spacingS()))
                // Track info
                Column(modifier = Modifier.weight(1f)) {
                    FittingText(
                        text = title ?: stringResource(R.string.player_no_track),
                        fontSize = textHeadingS(),
                        minFontSize = textMicro(),
                        fontWeight = primaryTextWeight(),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val artistLine = artist ?: ""
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isCasting) {
                            // Casting — show EQ bars + device name per design spec
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                listOf(3, 5, 7).forEach { h ->
                                    Box(
                                        Modifier.width(2.dp).height(adp(h.toFloat() * 1.5f))
                                            .clip(RoundedCornerShape(1.dp))
                                            .background(if (!isQueueSynced) Color(0xFFF0A040) else BrandTeal),
                                    )
                                }
                            }
                            Spacer(Modifier.width(spacingXS()))
                            FittingText(
                                text = castDeviceName
                                    ?: stringResource(R.string.player_casting),
                                color = if (!isQueueSynced) Color(0xFFF0A040) else BrandTeal,
                                fontSize = textMicro(),
                                minFontSize = textMicro(),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f, fill = false),
                                fillMaxWidth = false,
                            )
                        } else {
                            FittingText(
                                text = artistLine.ifEmpty { "" },
                                fontSize = textLabelM(),
                                minFontSize = textMicro(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f, fill = false),
                                fillMaxWidth = false,
                            )
                        }
                        if (priorityQueueSize > 0) {
                            Spacer(Modifier.width(spacingXS()))
                            Surface(color = BrandPurple.copy(alpha = 0.2f), shape = RoundedCornerShape(cornerS())) {
                                Text(
                                    "+$priorityQueueSize",
                                    modifier = Modifier.padding(horizontal = spacingXS(), vertical = 1.dp),
                                    color = BrandPurple,
                                    fontSize = textMicro(),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
                if (partyActive) {
                    Spacer(Modifier.width(spacingXS()))
                    val partyAccent = PartyModeChrome.accent(partyListeningMode)
                    val modeCd = stringResource(PartyModeChrome.modeLabelRes(partyListeningMode))
                    Box(
                        Modifier
                            .size(adp(36f))
                            .clip(CircleShape)
                            .background(partyAccent.copy(alpha = 0.22f))
                            .clickable { onOpenPartyInvite() }
                            .testTag("party_mini_invite"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            PartyModeChrome.icon(partyListeningMode),
                            contentDescription = stringResource(R.string.player_party_mini_invite_cd, modeCd),
                            tint = partyAccent,
                            modifier = Modifier.size(adp(18f)),
                        )
                    }
                    if (partySuggestionCount > 0) {
                        Spacer(Modifier.width(spacingXS()))
                        BadgedBox(
                            badge = {
                                Badge(
                                    containerColor = partyAccent,
                                    contentColor = Color.White,
                                ) {
                                    Text(
                                        if (partySuggestionCount > 9) "9+" else partySuggestionCount.toString(),
                                        fontSize = textMicro(),
                                    )
                                }
                            },
                            modifier = Modifier
                                .clickable { onOpenPartySuggestions() }
                                .testTag("party_mini_suggestions"),
                        ) {
                            Icon(
                                Icons.Default.Notifications,
                                stringResource(
                                    R.string.player_party_suggestion_badge_cd,
                                    partySuggestionCount,
                                ),
                                tint = partyAccent,
                                modifier = Modifier.size(adp(28f)),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(spacingS()))
                // Controls — Play/Pause (+ buffering) + Skip Next
                val miniView = LocalView.current
                Box(
                    Modifier.size(adp(48f)).background(Color.White.copy(alpha = 0.08f), CircleShape).clickable {
                        PlayerHaptics.fire(miniView, playerHapticsEnabled, PlayerHapticsPolicy.playPauseKind())
                        onPlayPause()
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(iconSmall()),
                            color = BrandTeal,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (isPlaying) {
                                stringResource(R.string.player_pause)
                            } else {
                                stringResource(R.string.player_play)
                            },
                            modifier = Modifier.size(iconSmall()),
                        )
                    }
                }
                Spacer(Modifier.width(spacingXS()))
                Box(
                    Modifier.size(adp(48f)).background(Color.White.copy(alpha = 0.08f), CircleShape).clickable {
                        PlayerHaptics.fire(miniView, playerHapticsEnabled, PlayerHapticsPolicy.playPauseKind())
                        onSkipNext()
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.SkipNext,
                        stringResource(R.string.player_next),
                        modifier = Modifier.size(iconSmall()),
                    )
                }
            }
        }
    }
}

/** Full-mode header: cast/party banners + back/title/artist/album top bar + sleep timer. */
@Composable
private fun PlayerFullHeader(
    state: PlayerBarState,
    onBack: () -> Unit,
    onArtistClick: () -> Unit,
    onAlbumClick: () -> Unit,
    onSleepTimer: () -> Unit = {},
    partyAvailable: Boolean = false,
    partyActive: Boolean = false,
    partyStarting: Boolean = false,
    partyJoinCode: String? = null,
    partyListeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    onStartParty: () -> Unit = {},
    onCopyPartyLink: () -> Unit = {},
    onSharePartyLink: () -> Unit = {},
    onEndParty: () -> Unit = {},
    onOpenPartyInvite: () -> Unit = {},
    partySuggestionCount: Int = 0,
    onOpenPartySuggestions: () -> Unit = {},
) {
    with(state) {
        if (partyStarting) {
            Row(
                Modifier.fillMaxWidth()
                    .background(BrandPurple.copy(alpha = 0.10f))
                    .padding(horizontal = spacingXL(), vertical = spacingS())
                    .testTag("party_starting_banner"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(adp(14f)),
                    strokeWidth = 2.dp,
                    color = BrandPurple,
                )
                Spacer(Modifier.width(spacingS()))
                FittingText(
                    text = stringResource(R.string.player_party_starting),
                    color = BrandPurple,
                    fontSize = textLabelS(),
                    minFontSize = textMicro(),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (partyActive) {
            val partyAccent = PartyModeChrome.accent(partyListeningMode)
            val partyIcon = PartyModeChrome.icon(partyListeningMode)
            val modeCd = stringResource(PartyModeChrome.modeLabelRes(partyListeningMode))
            Row(
                Modifier.fillMaxWidth()
                    .background(partyAccent.copy(alpha = 0.14f))
                    .padding(horizontal = spacingXL(), vertical = spacingS())
                    .testTag("party_live_banner"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clickable(
                            onClick = onOpenPartyInvite,
                            onClickLabel = stringResource(R.string.player_party_open_invite_cd),
                        )
                        .testTag("party_live_banner_invite"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        partyIcon,
                        modeCd,
                        tint = partyAccent,
                        modifier = Modifier
                            .size(adp(12f))
                            .testTag("party_live_mode_icon"),
                    )
                    Spacer(Modifier.width(spacingS()))
                    FittingText(
                        text = partyLiveBannerLabel(partyListeningMode, partyJoinCode),
                        color = partyAccent,
                        fontSize = textLabelS(),
                        minFontSize = textMicro(),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                }
                BadgedBox(
                    badge = {
                        if (partySuggestionCount > 0) {
                            Badge(
                                containerColor = partyAccent,
                                contentColor = Color.White,
                            ) {
                                Text(
                                    if (partySuggestionCount > 9) "9+" else partySuggestionCount.toString(),
                                    fontSize = 10.sp,
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .clickable { onOpenPartySuggestions() }
                        .padding(end = spacingXS())
                        .testTag("party_banner_suggestions"),
                ) {
                    Icon(
                        Icons.Default.Notifications,
                        stringResource(
                            R.string.player_party_suggestion_badge_cd,
                            partySuggestionCount,
                        ),
                        tint = partyAccent,
                        modifier = Modifier
                            .size(adp(28f))
                            .padding(adp(4f)),
                    )
                }
                Icon(
                    Icons.Default.ContentCopy,
                    stringResource(R.string.player_party_copy_link),
                    tint = partyAccent,
                    modifier = Modifier
                        .size(adp(28f))
                        .clickable { onCopyPartyLink() }
                        .padding(adp(4f))
                        .testTag("party_banner_copy"),
                )
                Icon(
                    Icons.Default.Share,
                    stringResource(R.string.player_party_share_link),
                    tint = partyAccent,
                    modifier = Modifier
                        .size(adp(28f))
                        .clickable { onSharePartyLink() }
                        .padding(adp(4f))
                        .testTag("party_banner_share"),
                )
                Text(
                    stringResource(R.string.player_party_end),
                    color = DestructiveRed,
                    fontSize = textLabelS(),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clickable { onEndParty() }
                        .padding(start = spacingS())
                        .testTag("party_banner_end"),
                )
            }
        }
        if (isCasting) {
            Row(
                Modifier.fillMaxWidth()
                    .background(BrandTeal.copy(alpha = 0.12f))
                    .padding(horizontal = spacingXL(), vertical = spacingS()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Cast, null, tint = BrandTeal, modifier = Modifier.size(adp(12f)))
                Spacer(Modifier.width(spacingS()))
                FittingText(
                    text = if (castDeviceName != null) {
                        stringResource(R.string.player_casting_to, castDeviceName!!)
                    } else {
                        stringResource(R.string.player_casting)
                    },
                    color = BrandTeal,
                    fontSize = textLabelS(),
                    minFontSize = textMicro(),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (!isQueueSynced) {
                    val reduceMotion = LocalReduceMotion.current
                    if (reduceMotion) {
                        Icon(
                            Icons.Default.Refresh,
                            null,
                            tint = Color(0xFFF0A040),
                            modifier = Modifier.size(adp(10f)),
                        )
                    } else {
                        val rotation = rememberInfiniteTransition(label = "castSync").animateFloat(
                            0f,
                            360f,
                            infiniteRepeatable(tween(1000, easing = LinearEasing)),
                            "syncSpin",
                        )
                        Icon(
                            Icons.Default.Refresh,
                            null,
                            tint = Color(0xFFF0A040),
                            modifier = Modifier.size(adp(10f)).rotate(rotation.value),
                        )
                    }
                }
            }
        }
        val playerChrome = LocalPlayerChromePrefs.current
        // Sleep timer countdown strip (teal, mirrors the cast banner).
        if (playerChrome.showSleepTimer && sleepTimerEndMs > 0L) {
            val remainingSec by produceSleepCountdown(sleepTimerEndMs)
            if (remainingSec > 0L) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(BrandTeal.copy(alpha = 0.10f))
                        .padding(horizontal = spacingXL(), vertical = spacingS())
                        .clickable { onSleepTimer() },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Timer, null, tint = BrandTeal, modifier = Modifier.size(adp(12f)))
                    Spacer(Modifier.width(spacingS()))
                    FittingText(
                        text = stringResource(
                            R.string.player_sleep_timer_remaining,
                            formatPlayerBarTime(remainingSec * 1000),
                        ),
                        color = BrandTeal,
                        fontSize = textLabelS(),
                        minFontSize = textMicro(),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        // Top bar with back, title, sleep timer, cast
        Row(
            Modifier.fillMaxWidth().padding(horizontal = spacingL(), vertical = spacingS()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(adp(48f))
                    .clip(RoundedCornerShape(cornerL()))
                    .background(Color.White.copy(alpha = 0.1f))
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.KeyboardArrowDown,
                    stringResource(R.string.player_minimize),
                    tint = Color.White,
                    modifier = Modifier.size(adp(22f)),
                )
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.player_now_playing),
                    color = Color.White,
                    fontSize = textBodyM(),
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(adp(6f))) {
                    if (artist != null) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = BrandTeal.copy(alpha = 0.15f),
                            modifier = Modifier.padding(top = spacingXS()).clickable { onArtistClick() },
                        ) {
                            Text(
                                artist ?: "",
                                color = BrandTeal,
                                fontSize = textMicro(),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(
                                    horizontal = spacingS(),
                                    vertical = adp(2f),
                                ).widthIn(max = adp(110f)),
                            )
                        }
                    }
                    if (album != null) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = Color.White.copy(alpha = 0.08f),
                            modifier = Modifier.padding(top = spacingXS()).clickable { onAlbumClick() },
                        ) {
                            Text(
                                album ?: "",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = textMicro(),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(
                                    horizontal = spacingS(),
                                    vertical = adp(2f),
                                ).widthIn(max = adp(110f)),
                            )
                        }
                    }
                }
            }
            if (playerChrome.showSleepTimer) {
                Box(
                    Modifier.size(adp(48f))
                        .clip(CircleShape)
                        .clickable { onSleepTimer() }
                        .testTag("sleep_timer_entry"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Timer,
                        stringResource(R.string.player_sleep_timer),
                        tint = if (sleepTimerEndMs > 0L) BrandTeal else Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(iconSmall()),
                    )
                }
            }
            if (partyAvailable || partyActive || partyStarting) {
                Box(
                    Modifier.size(adp(48f))
                        .clip(CircleShape)
                        .clickable(enabled = !partyStarting) {
                            when {
                                partyActive -> onOpenPartyInvite()
                                else -> onStartParty()
                            }
                        }
                        .testTag(if (partyActive) "party_np_invite" else "party_np_start"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (partyStarting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(adp(18f)),
                            strokeWidth = 2.dp,
                            color = BrandPurple,
                        )
                    } else {
                        Icon(
                            if (partyActive) {
                                PartyModeChrome.icon(partyListeningMode)
                            } else {
                                Icons.Default.Groups
                            },
                            if (partyActive) {
                                stringResource(PartyModeChrome.modeLabelRes(partyListeningMode))
                            } else {
                                stringResource(R.string.player_party_start)
                            },
                            tint = if (partyActive) {
                                PartyModeChrome.accent(partyListeningMode)
                            } else {
                                Color.White.copy(alpha = 0.85f)
                            },
                            modifier = Modifier.size(iconSmall()),
                        )
                    }
                }
            }
            CastButton()
        }
    }
}

/** 1 Hz countdown of seconds remaining until [endMs] (0 once expired). Local
 *  state so the 1 s tick recomposes only this chip, not the player tree. */
@Composable
private fun produceSleepCountdown(endMs: Long): State<Long> {
    val remaining = remember { mutableLongStateOf(((endMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0)) }
    LaunchedEffect(endMs) {
        while (isActive) {
            remaining.longValue = ((endMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            delay(1000)
        }
    }
    return remaining
}

/** Full-mode main body: album art, track info, seek bar, transport, cast volume.
 *  ColumnScope extension — its root Column uses `weight(1f)` inside the parent
 *  full-mode Column. */
@Composable
private fun ColumnScope.PlayerMainBody(
    state: PlayerBarState,
    position: Long,
    duration: Long,
    onPlayPause: () -> Unit,
    onSkipPrev: () -> Unit,
    onSkipNext: () -> Unit,
    onSeek: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onRepeatToggle: () -> Unit,
    onShuffleToggle: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleDislike: () -> Unit,
    onSaveTrackToPlaylist: () -> Unit = {},
    onShareTrack: () -> Unit = {},
    onRate: (Int) -> Unit,
    onShowLyrics: () -> Unit,
    onDismissPlaybackError: () -> Unit = {},
) {
    val transportView = LocalView.current
    with(state) {
        // Clear overlaid queue peek (~handle + up-next row) so transport never sits under it.
        Column(Modifier.weight(1f).padding(bottom = nowPlayingQueuePeekClearance())) {
            // Playback errors: AppHeader IssueStatusIcon + sheet (ADR-0120).
            // Swipeable album art — left = next, right = prev.
            // Flexible area: art expands to fill the available square (never scrolls).
            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                val sideInset = spacing2XL()
                val artSizeDp = nowPlayingArtSize(maxWidth, maxHeight, sideInset)
                // Neighboring track art for the swipe preview (nextTracks
                // starts at index 0, so prev/current/next are all present).
                val currentIdx = nextTracks.indexOfFirst { it.isCurrent }
                val nextArt = nextTracks.getOrNull(currentIdx + 1)?.coverArtUrl
                val prevArt = nextTracks.getOrNull(currentIdx - 1)?.coverArtUrl
                SwipeableAlbumArt(
                    coverArtUrl = coverArtUrl,
                    nextCoverArtUrl = nextArt,
                    prevCoverArtUrl = prevArt,
                    isCasting = isCasting,
                    canSwipe = queueSize > 1,
                    onNext = {
                        PlayerHaptics.fire(
                            transportView,
                            playerHapticsEnabled,
                            PlayerHapticsPolicy.playPauseKind(),
                        )
                        onSkipNext()
                    },
                    onPrev = {
                        PlayerHaptics.fire(
                            transportView,
                            playerHapticsEnabled,
                            PlayerHapticsPolicy.playPauseKind(),
                        )
                        onSkipPrev()
                    },
                    artSize = artSizeDp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Track info row — title / artist+actions / rating
            Row(Modifier.fillMaxWidth().padding(horizontal = spacingL()), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    FittingText(
                        text = title ?: "",
                        color = Color.White,
                        fontSize = textHeadingL(),
                        minFontSize = textMicro(),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val playerChrome = LocalPlayerChromePrefs.current
                    Row(Modifier.padding(top = spacingXS()), verticalAlignment = Alignment.CenterVertically) {
                        FittingText(
                            text = artist ?: "",
                            color = NavUnselected,
                            fontSize = textBodyM(),
                            minFontSize = textMicro(),
                            modifier = Modifier.weight(1f),
                            fillMaxWidth = false,
                        )
                        if (playerChrome.showLyricsChip) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = BrandTeal.copy(alpha = 0.1f),
                                border = BorderStroke(1.dp, BrandTeal.copy(alpha = 0.25f)),
                                modifier = Modifier.padding(start = spacingXS()).clickable { onShowLyrics() },
                            ) {
                                Row(
                                    Modifier.padding(horizontal = spacingS(), vertical = adp(2f)),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Filled.Mic,
                                        null,
                                        tint = BrandTeal,
                                        modifier = Modifier.size(adp(10f)),
                                    )
                                    Spacer(Modifier.width(adp(3f)))
                                    Text(
                                        stringResource(R.string.player_lyrics_chip),
                                        color = BrandTeal,
                                        fontSize = textMicro(),
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        if (playerChrome.showReactionsAndRating) {
                            ReactionCircle(
                                active = isStarred,
                                activeColor = BrandTeal,
                                icon = { tint ->
                                    Icon(
                                        Icons.Filled.ThumbUp,
                                        if (isStarred) "Unlike" else "Like",
                                        tint = tint,
                                        modifier = Modifier.size(reactionGlyphSize()),
                                    )
                                },
                                onClick = onToggleLike,
                                modifier = Modifier.padding(start = spacingXS()),
                            )
                            ReactionCircle(
                                active = isDisliked,
                                activeColor = Color(0xFFE84040),
                                icon = { tint ->
                                    Icon(
                                        Icons.Filled.ThumbDown,
                                        if (isDisliked) "Remove dislike" else "Dislike",
                                        tint = tint,
                                        modifier = Modifier.size(reactionGlyphSize()),
                                    )
                                },
                                onClick = onToggleDislike,
                                modifier = Modifier.padding(start = spacingXS()),
                            )
                        }
                        Icon(
                            Icons.Default.PlaylistAdd,
                            contentDescription = "Save to playlist",
                            tint = NavUnselected,
                            modifier = Modifier
                                .padding(start = spacingXS())
                                .size(adp(36f))
                                .clickable(onClick = onSaveTrackToPlaylist)
                                .padding(adp(6f))
                                .testTag("player_save_to_playlist"),
                        )
                        Icon(
                            Icons.Default.Share,
                            contentDescription = stringResource(R.string.player_share_track),
                            tint = NavUnselected,
                            modifier = Modifier
                                .padding(start = spacingXS())
                                .size(adp(36f))
                                .clickable(onClick = onShareTrack)
                                .padding(adp(6f))
                                .testTag("player_share_track"),
                        )
                    }
                    if (playerChrome.showReactionsAndRating) {
                        InteractiveStarRating(
                            rating = trackRating,
                            onRate = onRate,
                            modifier = Modifier.padding(top = spacingS()),
                        )
                    }
                }
            }
            Spacer(Modifier.height(adp(16f)))

            // Seek bar: only for tracks with known duration (skip live/radio)
            if (duration > 0) {
                val seekStyle = LocalPlayerChromePrefs.current.seekStyle
                val accent = com.lucasdss.ftpmusic.app.ui.art.PlayerCoverScheme.accentOrFallback(
                    colors.vibrant,
                    colors.coverScheme.bgTop,
                )
                PlayerSeekBar(
                    style = seekStyle,
                    waveformBars = waveformBars,
                    position = position,
                    duration = duration,
                    onSeek = onSeek,
                    modifier = Modifier.padding(horizontal = spacing2XL()),
                    accent = accent,
                    playedEnd = BrandPurple,
                    hapticsEnabled = playerHapticsEnabled,
                )
            }
            Spacer(Modifier.height(spacingM()))
            // Transport controls
            Row(
                Modifier.fillMaxWidth().padding(horizontal = spacing2XL()),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onShuffleToggle) {
                    Icon(
                        Icons.Default.Shuffle,
                        stringResource(R.string.player_shuffle),
                        tint = if (shuffleModeEnabled) BrandTeal else Color.White.copy(alpha = 0.4f),
                        modifier = Modifier.size(iconSmall()),
                    )
                }
                IconButton(onClick = {
                    PlayerHaptics.fire(
                        transportView,
                        playerHapticsEnabled,
                        PlayerHapticsPolicy.playPauseKind(),
                    )
                    onSkipPrev()
                }) {
                    Icon(
                        Icons.Default.SkipPrevious,
                        stringResource(R.string.player_previous),
                        tint = Color.White,
                        modifier = Modifier.size(iconMedium()),
                    )
                }
                Box(
                    Modifier.size(playButtonSize())
                        .clip(RoundedCornerShape(cornerL()))
                        .background(
                            Brush.linearGradient(
                                listOf(BrandTeal, BrandPurple),
                                start = Offset(0f, 0f),
                                end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                            ),
                        )
                        .clickable {
                            PlayerHaptics.fire(
                                transportView,
                                playerHapticsEnabled,
                                PlayerHapticsPolicy.playPauseKind(),
                            )
                            onPlayPause()
                        }
                        .testTag("transport_play"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(iconMedium()).testTag("transport_buffering"),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (isPlaying) {
                                stringResource(R.string.player_pause)
                            } else {
                                stringResource(R.string.player_play)
                            },
                            tint = Color.White,
                            modifier = Modifier.size(iconMedium()),
                        )
                    }
                }
                IconButton(onClick = {
                    PlayerHaptics.fire(
                        transportView,
                        playerHapticsEnabled,
                        PlayerHapticsPolicy.playPauseKind(),
                    )
                    onSkipNext()
                }) {
                    Icon(
                        Icons.Default.SkipNext,
                        stringResource(R.string.player_next),
                        tint = Color.White,
                        modifier = Modifier.size(iconMedium()),
                    )
                }
                IconButton(onClick = onRepeatToggle) {
                    val repeatIcon = if (repeatMode ==
                        androidx.media3.common.Player.REPEAT_MODE_ONE
                    ) {
                        Icons.Filled.RepeatOne
                    } else {
                        Icons.Default.Repeat
                    }
                    Icon(
                        repeatIcon,
                        stringResource(R.string.player_repeat),
                        tint = if (repeatMode > 0) BrandTeal else Color.White.copy(alpha = 0.4f),
                        modifier = Modifier.size(iconSmall()),
                    )
                }
            }

            // Cast volume slider — after transport per design
            if (isCasting) {
                var volumeDragging by remember { mutableStateOf(false) }
                var volumeDragValue by remember { mutableFloatStateOf(volumeToDisplay(volume)) }
                LaunchedEffect(volume) {
                    if (!volumeDragging) {
                        volumeDragValue = volumeToDisplay(volume)
                    }
                }
                var lastVolumeSendMs by remember { mutableLongStateOf(0L) }
                var dragStartVolume by remember { mutableFloatStateOf(0f) }
                var dragStartDisplay by remember { mutableFloatStateOf(0f) }
                var hasDragged by remember { mutableStateOf(false) }
                val displayVolume = when {
                    volumeDragging -> volumeDragValue
                    else -> volumeToDisplay(volume)
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = spacing3XL()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.VolumeDown,
                        "Volume",
                        tint = Color(0xFF888888),
                        modifier = Modifier.size(knobSize()),
                    )
                    Spacer(Modifier.width(8.dp))
                    Slider(
                        value = displayVolume,
                        onValueChange = { display ->
                            if (!volumeDragging) {
                                // ADR-0123: prefer holder when UI still shows stale
                                // local/default 1.0 (or false 0) after cast seed.
                                val baseline = resolveCastDragBaseline(volume)
                                val baselineDisplay = volumeToDisplay(baseline)
                                // M3 Slider can emit display=0 on first press
                                // (zero-width / press quirk). That plus the
                                // delta formula sends SET_VOLUME(0). Ignore
                                // only before drag-start; a real slide-to-0
                                // after drag started must still send.
                                if (isSpuriousZeroDisplay(display, baselineDisplay)) {
                                    return@Slider
                                }
                                volumeDragging = true
                                dragStartVolume = baseline
                                dragStartDisplay = baselineDisplay
                                val staleUi = kotlin.math.abs(baseline - volume) > 0.05f
                                if (staleUi) {
                                    // Snap to holder baseline; ignore press at stale
                                    // thumb so first send is not absolute ~1.0.
                                    volumeDragValue = baselineDisplay
                                    return@Slider
                                }
                            }
                            hasDragged = true
                            volumeDragValue = display
                            val now = System.currentTimeMillis()
                            if (now - lastVolumeSendMs >= 250L) {
                                lastVolumeSendMs = now
                                onVolumeChange(
                                    volumeForDrag(display, dragStartVolume, dragStartDisplay),
                                )
                            }
                        },
                        onValueChangeFinished = {
                            volumeDragging = false
                            if (hasDragged) {
                                hasDragged = false
                                onVolumeChange(
                                    volumeForDrag(volumeDragValue, dragStartVolume, dragStartDisplay),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = BrandTeal,
                            inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                        ),
                    )
                }
            }
            Spacer(Modifier.height(adp(72f))) // clearance for the queue peek strip
        }
    }
}

/**
 * Queue peek strip + sheet. Declared as a BoxScope extension so the sheet can
 * `align(BottomCenter)` inside the dismiss wrapper.
 */
@Composable
private fun BoxScope.PlayerQueuePanel(
    state: PlayerBarState,
    duration: Long,
    showQueue: Boolean,
    queueOffset: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    queueScope: CoroutineScope,
    queueSheetHeightPx: Float,
    onShowQueueChange: (Boolean) -> Unit,
    onPlayQueueItem: (Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onClearAutoplayQueue: () -> Unit,
    onContinuousPlayChange: (Boolean) -> Unit,
    onShuffleToggle: () -> Unit,
    onRepeatToggle: () -> Unit,
    onSleepTimer: () -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onBeginQueueReorder: (entryId: Int, fromIndex: Int) -> Unit,
    onCommitQueueReorder: () -> Unit,
    onShareQueue: () -> Unit,
    onSaveQueueAsPlaylist: (String) -> Unit,
    onPlayHistoryTrack: (String) -> Unit,
    onRemoveFromQueueBatch: (Set<Int>) -> Unit,
    defaultQueuePlaylistName: String,
    partyAvailable: Boolean = false,
    partyActive: Boolean = false,
    partyListeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    partySuggestionCount: Int = 0,
    onStartParty: () -> Unit = {},
    onEndParty: () -> Unit = {},
    onCopyPartyLink: () -> Unit = {},
    onSharePartyLink: () -> Unit = {},
    onOpenPartyInvite: () -> Unit = {},
    onOpenPartySuggestions: () -> Unit = {},
    partyQueuedByByTrackId: Map<String, String> = emptyMap(),
) {
    with(state) {
        var selectionMode by remember { mutableStateOf(false) }

        /** Selection keyed by [queueRowKey] (entryId preferred) — ADR audit remediation. */
        var selectedKeys by remember { mutableStateOf(setOf<Any>()) }
        var showSaveDialog by remember { mutableStateOf(false) }
        val reduceMotion = LocalReduceMotion.current
        // Selection is a nested back layer above sheet dismiss (ADR-0063).
        androidx.activity.compose.BackHandler(enabled = showQueue && selectionMode) {
            selectionMode = false
            selectedKeys = emptySet()
        }
        LaunchedEffect(showQueue) {
            if (!showQueue) {
                selectionMode = false
                selectedKeys = emptySet()
                showSaveDialog = false
            }
        }
        // Drop stale selection keys when the upcoming queue identity changes.
        val upcomingSelectionKeys = remember(nextTracks) {
            nextTracks.filter { !it.isCurrent }.map { queueRowKey(it) }
        }
        LaunchedEffect(upcomingSelectionKeys) {
            if (selectionMode) {
                val valid = upcomingSelectionKeys.toSet()
                selectedKeys = selectedKeys.intersect(valid)
            }
        }
        // ── Queue peek strip — always composed (the sheet covers it when
        // open). Swipe up with finger-follow: the sheet translates live
        // during the drag and springs to an anchor on release. ──
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .testTag("queue_peek_strip")
                .clickable {
                    // Tap to open — settle fully open
                    queueScope.launch {
                        onShowQueueChange(true)
                        queueOffset.stop()
                        queueOffset.snapTo(0f)
                        if (reduceMotion) {
                            queueOffset.snapTo(1f)
                        } else {
                            queueOffset.animateTo(
                                1f,
                                spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                            )
                        }
                    }
                }
                .pointerInput(reduceMotion) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            // Compose the sheet immediately so it tracks the
                            // finger from the first movement.
                            queueScope.launch {
                                queueOffset.stop()
                                onShowQueueChange(true)
                            }
                        },
                        onDragEnd = {
                            queueScope.launch {
                                if (queueOffset.value > 0.05f) {
                                    if (reduceMotion) {
                                        queueOffset.snapTo(1f)
                                    } else {
                                        queueOffset.animateTo(
                                            1f,
                                            spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                                        )
                                    }
                                } else {
                                    if (reduceMotion) {
                                        queueOffset.snapTo(0f)
                                    } else {
                                        queueOffset.animateTo(
                                            0f,
                                            spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                                        )
                                    }
                                    onShowQueueChange(false)
                                }
                            }
                        },
                        onDragCancel = {
                            queueScope.launch {
                                if (reduceMotion) {
                                    queueOffset.snapTo(0f)
                                } else {
                                    queueOffset.animateTo(
                                        0f,
                                        spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                                    )
                                }
                                onShowQueueChange(false)
                            }
                        },
                        onVerticalDrag = { _, dragAmount ->
                            // dragAmount < 0 = finger up (opening) → fraction grows
                            queueScope.launch {
                                queueOffset.snapTo(
                                    (queueOffset.value - dragAmount / queueSheetHeightPx).coerceIn(0f, 1f),
                                )
                            }
                        },
                    )
                },
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = spacingL(), vertical = spacingM()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.width(
                        adp(36f),
                    ).height(adp(4f)).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.2f)),
                )
                Spacer(Modifier.height(spacingM()))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val hasNext = nextTrackTitle != null
                    Text(
                        if (hasNext) {
                            val nextTrack = nextTracks.firstOrNull { it.queueIndex == trackIndex + 1 }
                            val nextIsPriority = nextTrack?.isPriority == true
                            if (nextIsPriority) {
                                stringResource(R.string.player_queue_next)
                            } else {
                                stringResource(R.string.player_up_next)
                            }
                        } else {
                            stringResource(R.string.player_end_of_queue)
                        },
                        color = NavUnselected,
                        fontSize = textMicro(),
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.weight(1f))
                    if (hasNext) {
                        // Single line "TrackName (artist)" — same font,
                        // artist slightly dimmed for separation.
                        Text(
                            buildAnnotatedString {
                                append(nextTrackTitle ?: "")
                                if (!nextTrackArtist.isNullOrEmpty()) {
                                    append(" (")
                                    withStyle(SpanStyle(color = NavUnselected)) {
                                        append(nextTrackArtist)
                                    }
                                    append(")")
                                }
                            },
                            color = Color.White,
                            fontSize = textBodyM(),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(spacingS()))
                        Icon(
                            Icons.Default.KeyboardArrowUp,
                            "Expand queue",
                            tint = NavUnselected,
                            modifier = Modifier.size(adp(18f)),
                        )
                    }
                }
            }
        }

        // ── Queue sheet — translates with the finger (fraction 0..1), springs
        // to an anchor on release. Composed only while open/opening so the
        // queue rows' art is not loaded while closed. ──
        if (showQueue) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxSize()
                    .offset { IntOffset(0, ((1f - queueOffset.value) * queueSheetHeightPx).roundToInt()) },
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .testTag("queue_sheet")
                        .background(SurfaceElevated)
                        .clip(RoundedCornerShape(topStart = cornerL(), topEnd = cornerL()))
                        .border(
                            1.dp,
                            Color.White.copy(alpha = 0.07f),
                            RoundedCornerShape(topStart = cornerL(), topEnd = cornerL()),
                        )
                        .navigationBarsPadding(),
                ) {
                    // Drag handle + ↓ — tap/swipe share onShowQueueChange(false)
                    val closeQueueCd = stringResource(R.string.player_close_queue)
                    fun dismissQueueAnimated() {
                        queueScope.launch {
                            queueOffset.stop()
                            if (reduceMotion) {
                                queueOffset.snapTo(0f)
                            } else {
                                queueOffset.animateTo(
                                    0f,
                                    spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                                )
                            }
                            onShowQueueChange(false)
                        }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .testTag("queue_sheet_handle")
                            .height(adp(48f))
                            .semantics(mergeDescendants = true) {
                                contentDescription = closeQueueCd
                                role = Role.Button
                            }
                            .clickable(onClick = { dismissQueueAnimated() })
                            .pointerInput(reduceMotion) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        queueScope.launch {
                                            if (shouldCloseSheetFraction(queueOffset.value)) {
                                                if (reduceMotion) {
                                                    queueOffset.snapTo(0f)
                                                } else {
                                                    queueOffset.animateTo(
                                                        0f,
                                                        spring(
                                                            dampingRatio = 0.8f,
                                                            stiffness = Spring.StiffnessMediumLow,
                                                        ),
                                                    )
                                                }
                                                onShowQueueChange(false)
                                            } else {
                                                if (reduceMotion) {
                                                    queueOffset.snapTo(1f)
                                                } else {
                                                    queueOffset.animateTo(
                                                        1f,
                                                        spring(
                                                            dampingRatio = 0.8f,
                                                            stiffness = Spring.StiffnessMediumLow,
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        queueScope.launch {
                                            if (reduceMotion) {
                                                queueOffset.snapTo(1f)
                                            } else {
                                                queueOffset.animateTo(
                                                    1f,
                                                    spring(
                                                        dampingRatio = 0.8f,
                                                        stiffness = Spring.StiffnessMediumLow,
                                                    ),
                                                )
                                            }
                                        }
                                    },
                                    onVerticalDrag = { _, dragAmount ->
                                        queueScope.launch {
                                            queueOffset.snapTo(
                                                (queueOffset.value - dragAmount / queueSheetHeightPx)
                                                    .coerceIn(0f, 1f),
                                            )
                                        }
                                    },
                                )
                            }
                            .padding(horizontal = spacingL()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(adp(40f))
                                .clip(RoundedCornerShape(cornerL()))
                                .background(Color.White.copy(alpha = 0.1f))
                                .testTag("queue_dismiss_down")
                                .clickable(onClick = { dismissQueueAnimated() }),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(adp(22f)),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Box(
                            Modifier
                                .width(adp(40f))
                                .height(adp(4f))
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color(0xFF444444)),
                        )
                        Spacer(Modifier.weight(1f))
                        Spacer(Modifier.size(adp(40f)))
                    }

                    // Sleep / repeat strip (ADR-0076) — mirrors NP header; hide in selection.
                    if (!selectionMode) {
                        val showSleep = LocalPlayerChromePrefs.current.showSleepTimer
                        val remainingSec by produceSleepCountdown(sleepTimerEndMs)
                        val sleepActive = showSleep && sleepTimerEndMs > 0L && remainingSec > 0L
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = spacingXL(), vertical = spacingXS()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacingS()),
                        ) {
                            if (showSleep) {
                                Row(
                                    Modifier
                                        .heightIn(min = adp(48f))
                                        .clip(RoundedCornerShape(cornerM()))
                                        .clickable(onClick = onSleepTimer)
                                        .padding(horizontal = spacingS())
                                        .testTag("queue_sheet_sleep"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Timer,
                                        stringResource(R.string.player_sleep_timer),
                                        tint = if (sleepActive) BrandTeal else NavUnselected,
                                        modifier = Modifier.size(adp(22f)),
                                    )
                                    if (sleepActive) {
                                        Spacer(Modifier.width(spacingXS()))
                                        Text(
                                            formatPlayerBarTime(remainingSec * 1000),
                                            color = BrandTeal,
                                            fontSize = textLabelS(),
                                            fontFamily = interFontFamily(),
                                        )
                                    }
                                }
                            }
                            val repeatIcon = if (repeatMode ==
                                androidx.media3.common.Player.REPEAT_MODE_ONE
                            ) {
                                Icons.Filled.RepeatOne
                            } else {
                                Icons.Default.Repeat
                            }
                            Box(
                                Modifier
                                    .size(adp(48f))
                                    .clickable(onClick = onRepeatToggle)
                                    .testTag("queue_sheet_repeat"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    repeatIcon,
                                    stringResource(R.string.player_repeat),
                                    tint = if (repeatMode > 0) BrandTeal else NavUnselected,
                                    modifier = Modifier.size(adp(22f)),
                                )
                            }
                        }
                    }

                    // Scrollable content below the fixed drag handle.
                    // ADR-0135 / Dual merge: PRIORITY → Next from → Autoplay → Queued later.
                    // Up Next = strictly after playhead (Apple/Spotify); past rows → history.
                    val currentQueueIdx = nextTracks.firstOrNull { it.isCurrent }?.queueIndex
                        ?: trackIndex
                    val sheetBands = QueueSheetGrouping.groupUpcoming(
                        nextTracks,
                        isPriority = { it.isPriority },
                        isLate = { it.isLate },
                        isAutoplay = { it.isAutoplay },
                        include = { !it.isCurrent && it.queueIndex > currentQueueIdx },
                    )
                    val priorityTracks = sheetBands.priority
                    val continueTracks = sheetBands.continuePlaying
                    val autoplayTracks = sheetBands.autoplay
                    val lateTracks = sheetBands.late
                    val reorderableTracks = sheetBands.reorderable
                    val queueListState = rememberLazyListState()
                    val autoCenterQueue = LocalListChromePrefs.current.autoCenterNowPlaying
                    // cast-notice (always present) then now-playing-anchor
                    val nowPlayingAnchorIndex = 1
                    ScrollToNowPlayingEffect(
                        enabled = autoCenterQueue && showQueue,
                        listState = queueListState,
                        targetLazyIndex = nowPlayingAnchorIndex,
                        scrollKey = trackId,
                        // ADR-0126: re-center only if user left the anchor area.
                        onlyIfNotVisible = true,
                    )
                    val reorderableState = rememberReorderableLazyListState(
                        lazyListState = queueListState,
                        onMove = { from, to ->
                            val fromIdx = reorderableTracks.firstOrNull {
                                queueRowKey(it) == from.key
                            }?.queueIndex ?: return@rememberReorderableLazyListState
                            val toIdx = reorderableTracks.firstOrNull {
                                queueRowKey(it) == to.key
                            }?.queueIndex ?: return@rememberReorderableLazyListState
                            onMoveQueueItem(fromIdx, toIdx)
                        },
                    )
                    LazyColumn(
                        state = queueListState,
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("queue_scroll"),
                    ) {
                        // Cast flatten notice
                        item(key = "cast-notice") {
                            if (isCasting) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingXL(), vertical = spacingS())
                                        .clip(RoundedCornerShape(cornerM()))
                                        .background(BrandTeal.copy(alpha = 0.07f))
                                        .border(
                                            1.dp,
                                            BrandTeal.copy(alpha = 0.18f),
                                            RoundedCornerShape(cornerM()),
                                        )
                                        .padding(horizontal = spacingM(), vertical = spacingS())
                                        .testTag("queue_cast_flatten_notice"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.CastConnected,
                                        null,
                                        tint = BrandTeal,
                                        modifier = Modifier.size(adp(11f)),
                                    )
                                    Spacer(Modifier.width(spacingS()))
                                    FittingText(
                                        text = stringResource(R.string.player_cast_flatten_notice),
                                        color = BrandTeal,
                                        fontSize = textLabelS(),
                                        minFontSize = textMicro(),
                                        maxLines = 2,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        // Now Playing anchor
                        item(key = "now-playing-anchor") {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = spacingXL(), vertical = spacingS())
                                    .clip(RoundedCornerShape(cornerM()))
                                    .border(1.dp, BrandTeal.copy(alpha = 0.25f), RoundedCornerShape(cornerM()))
                                    .background(BrandTeal.copy(alpha = 0.05f)),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingM(), vertical = spacingXS()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isPlaying) {
                                        NowPlayingEqBars(label = "eq_anchor")
                                    }
                                    Spacer(Modifier.width(spacingS()))
                                    Text(
                                        stringResource(R.string.player_now_playing_label),
                                        color = BrandTeal,
                                        fontSize = textMicro(),
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp,
                                    )
                                }
                                Spacer(
                                    Modifier.height(adp(1f)).fillMaxWidth()
                                        .background(BrandTeal.copy(alpha = 0.15f)),
                                )
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingM(), vertical = spacingS()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (coverArtUrl != null) {
                                        AsyncImage(
                                            model = coverArtUrl,
                                            contentDescription = null,
                                            modifier = Modifier.size(adp(44f)).clip(RoundedCornerShape(cornerS())),
                                            contentScale = ContentScale.Crop,
                                        )
                                    } else {
                                        Box(
                                            Modifier.size(adp(44f))
                                                .clip(RoundedCornerShape(cornerS()))
                                                .background(Color(0xFF1E1E1E)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                Icons.Default.MusicNote,
                                                null,
                                                tint = NavUnselected,
                                                modifier = Modifier.size(adp(20f)),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(spacingM()))
                                    Column(Modifier.weight(1f)) {
                                        FittingText(
                                            text = title ?: stringResource(R.string.player_no_track),
                                            color = Color.White,
                                            fontSize = textHeadingS(),
                                            minFontSize = textMicro(),
                                            fontWeight = primaryTextWeight(),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        FittingText(
                                            text = artist ?: "",
                                            color = NavUnselected,
                                            fontSize = textLabelM(),
                                            minFontSize = textMicro(),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    if (duration > 0) {
                                        Text(
                                            formatPlayerBarTime(duration),
                                            color = NavUnselected,
                                            fontSize = textLabelM(),
                                            fontFamily = interFontFamily(),
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "playing-from") {
                            if (contextSource != null) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingXL(), vertical = spacingXS()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.List,
                                        null,
                                        tint = NavUnselected,
                                        modifier = Modifier.size(adp(12f)),
                                    )
                                    Spacer(Modifier.width(spacingXS()))
                                    FittingText(
                                        text = "Playing from: $contextSource",
                                        color = NavUnselected,
                                        fontSize = textLabelS(),
                                        minFontSize = textMicro(),
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        item(key = "up-next-header") {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = spacingXL()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.player_up_next),
                                    color = NavUnselected,
                                    fontSize = textBodyM(),
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 4.sp,
                                    modifier = Modifier.padding(vertical = spacingS()),
                                )
                                if (isOffline) {
                                    Row(
                                        Modifier.padding(horizontal = spacingS(), vertical = spacingXS())
                                            .clip(RoundedCornerShape(cornerS()))
                                            .background(OfflineYellow.copy(alpha = 0.12f))
                                            .padding(horizontal = spacingS(), vertical = adp(3f)),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Default.CloudOff,
                                            null,
                                            tint = OfflineYellow,
                                            modifier = Modifier.size(adp(10f)),
                                        )
                                        Spacer(Modifier.width(spacingXS()))
                                        Text(
                                            stringResource(R.string.player_offline),
                                            color = OfflineYellow,
                                            fontSize = textMicro(),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                } else if (isQueueSynced) {
                                    Row(
                                        Modifier.padding(horizontal = spacingS(), vertical = spacingXS())
                                            .clip(RoundedCornerShape(cornerS()))
                                            .background(BrandTeal.copy(alpha = 0.1f))
                                            .padding(horizontal = spacingS(), vertical = adp(3f)),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Default.Wifi,
                                            null,
                                            tint = BrandTeal,
                                            modifier = Modifier.size(adp(10f)),
                                        )
                                        Spacer(Modifier.width(spacingXS()))
                                        Text(
                                            stringResource(R.string.player_synced),
                                            color = BrandTeal,
                                            fontSize = textMicro(),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                } else {
                                    Row(
                                        Modifier.padding(horizontal = spacingS(), vertical = spacingXS())
                                            .clip(RoundedCornerShape(cornerS()))
                                            .background(OfflineYellow.copy(alpha = 0.1f))
                                            .padding(horizontal = spacingS(), vertical = adp(3f)),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Default.ErrorOutline,
                                            null,
                                            tint = OfflineYellow,
                                            modifier = Modifier.size(adp(10f)),
                                        )
                                        Spacer(Modifier.width(spacingXS()))
                                        Text(
                                            stringResource(R.string.player_saving),
                                            color = OfflineYellow,
                                            fontSize = textMicro(),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                if (selectionMode) {
                                    Text(
                                        stringResource(R.string.player_cancel_select),
                                        color = NavUnselected,
                                        fontSize = textLabelM(),
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clickable {
                                                selectionMode = false
                                                selectedKeys = emptySet()
                                            }
                                            .padding(spacingS())
                                            .heightIn(min = adp(48f))
                                            .wrapContentHeight(Alignment.CenterVertically)
                                            .testTag("queue_select_cancel"),
                                    )
                                    Text(
                                        stringResource(R.string.player_remove_selected),
                                        color = DestructiveRed,
                                        fontSize = textLabelM(),
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clickable(enabled = selectedKeys.isNotEmpty()) {
                                                val indices = reorderableTracks
                                                    .filter { queueRowKey(it) in selectedKeys }
                                                    .map { it.queueIndex }
                                                    .toSet()
                                                onRemoveFromQueueBatch(indices)
                                                selectionMode = false
                                                selectedKeys = emptySet()
                                            }
                                            .padding(spacingS())
                                            .heightIn(min = adp(48f))
                                            .wrapContentHeight(Alignment.CenterVertically)
                                            .testTag("queue_select_remove"),
                                    )
                                } else {
                                    if (reorderableTracks.isNotEmpty()) {
                                        Text(
                                            stringResource(R.string.player_select),
                                            color = NavUnselected,
                                            fontSize = textLabelM(),
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clickable { selectionMode = true }
                                                .padding(spacingS())
                                                .heightIn(min = adp(48f))
                                                .wrapContentHeight(Alignment.CenterVertically)
                                                .testTag("queue_select_enter"),
                                        )
                                    }
                                    Icon(
                                        Icons.Default.Shuffle,
                                        stringResource(R.string.player_shuffle),
                                        tint = if (shuffleModeEnabled) BrandTeal else NavUnselected,
                                        modifier = Modifier
                                            .size(adp(48f))
                                            .padding(end = spacingXS())
                                            .clickable { onShuffleToggle() }
                                            .testTag("queue_sheet_shuffle"),
                                    )
                                    Icon(
                                        Icons.Default.PlaylistAdd,
                                        stringResource(R.string.player_save_queue),
                                        tint = NavUnselected,
                                        modifier = Modifier
                                            .size(adp(48f))
                                            .padding(end = spacingXS())
                                            .clickable { showSaveDialog = true }
                                            .testTag("queue_sheet_save"),
                                    )
                                    Icon(
                                        Icons.Default.Share,
                                        stringResource(R.string.player_share_queue),
                                        tint = NavUnselected,
                                        modifier = Modifier
                                            .size(adp(48f))
                                            .padding(end = spacingXS())
                                            .clickable { onShareQueue() }
                                            .testTag("queue_sheet_share"),
                                    )
                                    if (partyAvailable || partyActive) {
                                        if (partyActive) {
                                            val partyAccent = PartyModeChrome.accent(partyListeningMode)
                                            Icon(
                                                PartyModeChrome.icon(partyListeningMode),
                                                stringResource(R.string.player_party_open_invite_cd),
                                                tint = partyAccent,
                                                modifier = Modifier
                                                    .size(adp(48f))
                                                    .padding(end = spacingXS())
                                                    .clickable { onOpenPartyInvite() }
                                                    .testTag("queue_sheet_party_invite"),
                                            )
                                            BadgedBox(
                                                badge = {
                                                    if (partySuggestionCount > 0) {
                                                        Badge(
                                                            containerColor = partyAccent,
                                                            contentColor = Color.White,
                                                        ) {
                                                            Text(
                                                                if (partySuggestionCount > 9) {
                                                                    "9+"
                                                                } else {
                                                                    partySuggestionCount.toString()
                                                                },
                                                                fontSize = 9.sp,
                                                            )
                                                        }
                                                    }
                                                },
                                                modifier = Modifier
                                                    .padding(end = spacingXS())
                                                    .clickable { onOpenPartySuggestions() }
                                                    .testTag("queue_sheet_party_suggestions"),
                                            ) {
                                                Icon(
                                                    Icons.Default.Notifications,
                                                    stringResource(
                                                        R.string.player_party_suggestion_badge_cd,
                                                        partySuggestionCount,
                                                    ),
                                                    tint = partyAccent,
                                                    modifier = Modifier.size(adp(40f)),
                                                )
                                            }
                                            Icon(
                                                Icons.Default.ContentCopy,
                                                stringResource(R.string.player_party_copy_link),
                                                tint = partyAccent,
                                                modifier = Modifier
                                                    .size(adp(48f))
                                                    .padding(end = spacingXS())
                                                    .clickable { onCopyPartyLink() }
                                                    .testTag("queue_sheet_party_copy"),
                                            )
                                            Icon(
                                                Icons.Default.Share,
                                                stringResource(R.string.player_party_share_link),
                                                tint = partyAccent,
                                                modifier = Modifier
                                                    .size(adp(48f))
                                                    .padding(end = spacingXS())
                                                    .clickable { onSharePartyLink() }
                                                    .testTag("queue_sheet_party_share"),
                                            )
                                            Icon(
                                                Icons.Default.Close,
                                                stringResource(R.string.player_party_end),
                                                tint = DestructiveRed,
                                                modifier = Modifier
                                                    .size(adp(48f))
                                                    .padding(end = spacingXS())
                                                    .clickable { onEndParty() }
                                                    .testTag("queue_sheet_party_end"),
                                            )
                                        } else {
                                            Icon(
                                                Icons.Default.Groups,
                                                stringResource(R.string.player_party_start),
                                                tint = BrandTeal,
                                                modifier = Modifier
                                                    .size(adp(48f))
                                                    .padding(end = spacingXS())
                                                    .clickable { onStartParty() }
                                                    .testTag("queue_sheet_party_start"),
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.width(spacingS()))
                                Text(
                                    stringResource(R.string.player_tracks_count, queueSize),
                                    color = NavUnselected,
                                    fontSize = textLabelM(),
                                )
                            }
                        }

                        if (priorityTracks.isNotEmpty()) {
                            item(key = "hdr-priority") {
                                Spacer(Modifier.height(spacingS()))
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingXL())
                                        .testTag("queue_section_priority")
                                        .clip(RoundedCornerShape(cornerM()))
                                        .border(
                                            1.dp,
                                            BrandPurple.copy(alpha = 0.3f),
                                            RoundedCornerShape(cornerM()),
                                        )
                                        .background(BrandPurple.copy(alpha = 0.06f)),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(
                                            horizontal = spacingM(),
                                            vertical = spacingXS(),
                                        ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.QueueMusic,
                                            null,
                                            tint = BrandPurple,
                                            modifier = Modifier.size(adp(14f)),
                                        )
                                        Spacer(Modifier.width(spacingS()))
                                        Text(
                                            stringResource(R.string.player_queue_section, priorityTracks.size),
                                            color = BrandPurple,
                                            fontSize = textLabelS(),
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.5.sp,
                                        )
                                        Spacer(Modifier.weight(1f))
                                        // Spotify/Apple: Clear removes manual Next in Queue only.
                                        // Hidden in selection mode (ADR-0075 / audit).
                                        if (!selectionMode) {
                                            Text(
                                                stringResource(R.string.player_clear_queue),
                                                color = DestructiveRed,
                                                fontSize = textLabelM(),
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clickable { onClearQueue() }
                                                    .padding(spacingS())
                                                    .heightIn(min = adp(48f))
                                                    .wrapContentHeight(Alignment.CenterVertically)
                                                    .testTag("queue_clear_priority"),
                                            )
                                        }
                                    }
                                    Spacer(
                                        Modifier.height(adp(1f)).fillMaxWidth()
                                            .background(BrandPurple.copy(alpha = 0.15f)),
                                    )
                                }
                            }
                            items(priorityTracks, key = { queueRowKey(it) }, contentType = { "queue" }) { track ->
                                val key = queueRowKey(track)
                                ReorderableItem(state = reorderableState, key = key) { isDragging ->
                                    QueueDismissTrackRow(
                                        track = track,
                                        isPlaying = isPlaying,
                                        isDragging = isDragging && !selectionMode,
                                        downloadedTrackIds = downloadedTrackIds,
                                        onPlayQueueItem = onPlayQueueItem,
                                        onRemoveFromQueue = onRemoveFromQueue,
                                        selectionMode = selectionMode,
                                        selected = key in selectedKeys,
                                        onToggleSelect = {
                                            selectedKeys = if (key in selectedKeys) {
                                                selectedKeys - key
                                            } else {
                                                selectedKeys + key
                                            }
                                        },
                                        onLongPressSelect = {
                                            if (!selectionMode) {
                                                selectionMode = true
                                                selectedKeys = setOf(key)
                                            }
                                        },
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.draggableHandle(
                                                onDragStarted = {
                                                    onBeginQueueReorder(track.entryId, track.queueIndex)
                                                },
                                                onDragStopped = { onCommitQueueReorder() },
                                            )
                                        },
                                        queuedByLabel = track.trackId?.let { partyQueuedByByTrackId[it] },
                                    )
                                }
                            }
                            item(key = "spacer-priority") { Spacer(Modifier.height(spacingS())) }
                        }

                        if (continueTracks.isNotEmpty()) {
                            item(key = "hdr-next-from") {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = spacingXL(), vertical = spacingS())
                                        .testTag("queue_section_next_from"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.List,
                                        null,
                                        tint = NavUnselected,
                                        modifier = Modifier.size(adp(14f)),
                                    )
                                    Spacer(Modifier.width(spacingS()))
                                    Text(
                                        if (contextSource != null) {
                                            stringResource(
                                                R.string.player_next_from_source_section,
                                                contextSource!!,
                                                continueTracks.size,
                                            )
                                        } else {
                                            stringResource(R.string.player_next_from_section, continueTracks.size)
                                        },
                                        color = NavUnselected,
                                        fontSize = textLabelS(),
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp,
                                    )
                                }
                            }
                            items(continueTracks, key = { queueRowKey(it) }, contentType = { "queue" }) { track ->
                                val key = queueRowKey(track)
                                ReorderableItem(state = reorderableState, key = key) { isDragging ->
                                    QueueDismissTrackRow(
                                        track = track,
                                        isPlaying = isPlaying,
                                        isDragging = isDragging && !selectionMode,
                                        downloadedTrackIds = downloadedTrackIds,
                                        onPlayQueueItem = onPlayQueueItem,
                                        onRemoveFromQueue = onRemoveFromQueue,
                                        selectionMode = selectionMode,
                                        selected = key in selectedKeys,
                                        onToggleSelect = {
                                            selectedKeys = if (key in selectedKeys) {
                                                selectedKeys - key
                                            } else {
                                                selectedKeys + key
                                            }
                                        },
                                        onLongPressSelect = {
                                            if (!selectionMode) {
                                                selectionMode = true
                                                selectedKeys = setOf(key)
                                            }
                                        },
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.draggableHandle(
                                                onDragStarted = {
                                                    onBeginQueueReorder(track.entryId, track.queueIndex)
                                                },
                                                onDragStopped = { onCommitQueueReorder() },
                                            )
                                        },
                                        queuedByLabel = track.trackId?.let { partyQueuedByByTrackId[it] },
                                    )
                                }
                            }
                        }

                        // Apple: Autoplay band + in-queue toggle always visible (ADR-0074).
                        // ADR-0093: Cast CP append enabled — switch stays interactive while casting.
                        // Placement before LATE matches Dual merge (ADR-0135).
                        item(key = "hdr-autoplay") {
                            var continuousPlayOn by remember(continuousPlayEnabled) {
                                mutableStateOf(continuousPlayEnabled)
                            }
                            val autoplayAccent = BrandTeal
                            Spacer(Modifier.height(spacingS()))
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = spacingXL())
                                    .testTag("queue_section_autoplay")
                                    .clip(RoundedCornerShape(cornerM()))
                                    .border(
                                        1.dp,
                                        autoplayAccent.copy(alpha = 0.28f),
                                        RoundedCornerShape(cornerM()),
                                    )
                                    .background(autoplayAccent.copy(alpha = 0.05f)),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(
                                        horizontal = spacingM(),
                                        vertical = spacingXS(),
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        null,
                                        tint = autoplayAccent,
                                        modifier = Modifier.size(adp(14f)),
                                    )
                                    Spacer(Modifier.width(spacingS()))
                                    Text(
                                        when {
                                            autoplayTracks.isNotEmpty() ->
                                                stringResource(
                                                    R.string.player_autoplay_section,
                                                    autoplayTracks.size,
                                                )
                                            !continuousPlayOn ->
                                                stringResource(R.string.player_autoplay_session_off)
                                            else ->
                                                stringResource(R.string.player_autoplay_empty)
                                        },
                                        color = autoplayAccent,
                                        fontSize = textLabelS(),
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (autoplayTracks.isNotEmpty() && !selectionMode) {
                                        Text(
                                            stringResource(R.string.player_clear_autoplay),
                                            color = BrandTeal,
                                            fontSize = textLabelM(),
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clickable { onClearAutoplayQueue() }
                                                .padding(spacingS())
                                                .heightIn(min = adp(48f))
                                                .wrapContentHeight(Alignment.CenterVertically)
                                                .testTag("queue_clear_autoplay"),
                                        )
                                    }
                                    Switch(
                                        checked = continuousPlayOn,
                                        onCheckedChange = {
                                            continuousPlayOn = it
                                            onContinuousPlayChange(it)
                                        },
                                        enabled = true,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Foreground,
                                            checkedTrackColor = BrandTeal,
                                            uncheckedThumbColor = NavUnselected,
                                            uncheckedTrackColor = Dimmed,
                                            disabledCheckedThumbColor = Foreground.copy(alpha = 0.5f),
                                            disabledCheckedTrackColor = BrandTeal.copy(alpha = 0.35f),
                                            disabledUncheckedThumbColor = NavUnselected.copy(alpha = 0.5f),
                                            disabledUncheckedTrackColor = Dimmed.copy(alpha = 0.5f),
                                        ),
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = adp(48f))
                                            .testTag("queue_continuous_play_switch"),
                                    )
                                }
                            }
                        }
                        if (autoplayTracks.isNotEmpty()) {
                            items(autoplayTracks, key = { queueRowKey(it) }, contentType = { "queue" }) { track ->
                                val key = queueRowKey(track)
                                ReorderableItem(state = reorderableState, key = key) { isDragging ->
                                    QueueDismissTrackRow(
                                        track = track,
                                        isPlaying = isPlaying,
                                        isDragging = isDragging && !selectionMode,
                                        downloadedTrackIds = downloadedTrackIds,
                                        onPlayQueueItem = onPlayQueueItem,
                                        onRemoveFromQueue = onRemoveFromQueue,
                                        selectionMode = selectionMode,
                                        selected = key in selectedKeys,
                                        onToggleSelect = {
                                            selectedKeys = if (key in selectedKeys) {
                                                selectedKeys - key
                                            } else {
                                                selectedKeys + key
                                            }
                                        },
                                        onLongPressSelect = {
                                            if (!selectionMode) {
                                                selectionMode = true
                                                selectedKeys = setOf(key)
                                            }
                                        },
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.draggableHandle(
                                                onDragStarted = {
                                                    onBeginQueueReorder(track.entryId, track.queueIndex)
                                                },
                                                onDragStopped = { onCommitQueueReorder() },
                                            )
                                        },
                                        queuedByLabel = track.trackId?.let { partyQueuedByByTrackId[it] },
                                    )
                                }
                            }
                        }

                        // ADR-0135: LATE after Autoplay — matches Dual [CTX][PRI][CTX after][LATE].
                        if (lateTracks.isNotEmpty()) {
                            item(key = "hdr-late") {
                                Spacer(Modifier.height(spacingS()))
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingXL())
                                        .testTag("queue_section_late")
                                        .clip(RoundedCornerShape(cornerM()))
                                        .border(
                                            1.dp,
                                            BrandPurple.copy(alpha = 0.22f),
                                            RoundedCornerShape(cornerM()),
                                        )
                                        .background(BrandPurple.copy(alpha = 0.06f))
                                        .padding(horizontal = spacingM(), vertical = spacingXS()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        null,
                                        tint = BrandPurple,
                                        modifier = Modifier.size(adp(14f)),
                                    )
                                    Spacer(Modifier.width(spacingS()))
                                    Text(
                                        stringResource(
                                            R.string.player_queued_later_section,
                                            lateTracks.size,
                                        ),
                                        color = BrandPurple,
                                        fontSize = textLabelS(),
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp,
                                    )
                                }
                            }
                            items(lateTracks, key = { queueRowKey(it) }, contentType = { "queue" }) { track ->
                                val key = queueRowKey(track)
                                ReorderableItem(state = reorderableState, key = key) { isDragging ->
                                    QueueDismissTrackRow(
                                        track = track,
                                        isPlaying = isPlaying,
                                        isDragging = isDragging && !selectionMode,
                                        downloadedTrackIds = downloadedTrackIds,
                                        onPlayQueueItem = onPlayQueueItem,
                                        onRemoveFromQueue = onRemoveFromQueue,
                                        selectionMode = selectionMode,
                                        selected = key in selectedKeys,
                                        onToggleSelect = {
                                            selectedKeys = if (key in selectedKeys) {
                                                selectedKeys - key
                                            } else {
                                                selectedKeys + key
                                            }
                                        },
                                        onLongPressSelect = {
                                            if (!selectionMode) {
                                                selectionMode = true
                                                selectedKeys = setOf(key)
                                            }
                                        },
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.draggableHandle(
                                                onDragStarted = {
                                                    onBeginQueueReorder(track.entryId, track.queueIndex)
                                                },
                                                onDragStopped = { onCommitQueueReorder() },
                                            )
                                        },
                                        queuedByLabel = track.trackId?.let { partyQueuedByByTrackId[it] },
                                    )
                                }
                            }
                        }

                        if (queueHistory.isNotEmpty() && !selectionMode) {
                            item(key = "hdr-history") {
                                Spacer(Modifier.height(spacingM()))
                                Text(
                                    stringResource(R.string.player_recently_played_section, queueHistory.size),
                                    color = NavUnselected,
                                    fontSize = textLabelS(),
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp,
                                    modifier = Modifier
                                        .padding(horizontal = spacingXL(), vertical = spacingS())
                                        .testTag("queue_section_history"),
                                )
                            }
                            items(queueHistory, key = { "hist-${it.id}" }, contentType = { "history" }) { hist ->
                                QueueHistoryRow(
                                    track = hist,
                                    onPlayNext = { onPlayHistoryTrack(hist.id) },
                                )
                            }
                        }

                        if (sheetBands.isEmptyUpcoming) {
                            item(key = "empty-queue") {
                                Spacer(Modifier.height(spacing2XL()))
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingXL()),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        null,
                                        tint = Color(0xFF2A2A3E),
                                        modifier = Modifier.size(adp(36f)),
                                    )
                                    Spacer(Modifier.height(spacingM()))
                                    Text(
                                        stringResource(R.string.player_queue_empty),
                                        color = NavUnselected,
                                        fontSize = textBodyM(),
                                    )
                                    Spacer(Modifier.height(spacingXS()))
                                    Text(
                                        stringResource(R.string.player_queue_empty_hint),
                                        color = Dimmed,
                                        fontSize = textLabelM(),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    )
                                }
                            }
                        }
                        item(key = "footer-spacer") { Spacer(Modifier.height(spacing3XL())) }
                    }
                }
                if (showSaveDialog) {
                    QueueSavePlaylistDialog(
                        initialName = defaultQueuePlaylistName,
                        onSave = { name ->
                            showSaveDialog = false
                            onSaveQueueAsPlaylist(name)
                        },
                        onDismiss = { showSaveDialog = false },
                    )
                }
            }
        }
    }
}

/** Lyrics overlay — SHEET class: handle swipe + ↓ chrome share [onDismiss]. */
@Composable
private fun PlayerLyricsOverlay(
    state: PlayerBarState,
    positionMs: Long,
    durationMs: Long,
    visible: Boolean,
    predictiveProgress: Float = 0f,
    onDismiss: () -> Unit,
    onSeek: (Float) -> Unit,
) {
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { adp(48f).toPx() }
    val predictiveMaxPx = with(density) { adp(200f).toPx() }
    var handleDragPx by remember { mutableFloatStateOf(0f) }
    val reduceMotion = LocalReduceMotion.current

    AnimatedVisibility(
        visible = visible,
        enter = if (reduceMotion) fadeIn() else slideInVertically { it } + fadeIn(),
        exit = if (reduceMotion) fadeOut() else slideOutVertically { it } + fadeOut(),
        modifier = Modifier.fillMaxSize(),
    ) {
        with(state) {
            Column(
                Modifier
                    .fillMaxSize()
                    .testTag("lyrics_overlay")
                    .graphicsLayer {
                        translationY = predictiveProgress.coerceIn(0f, 1f) * predictiveMaxPx
                    }
                    .background(Color(0xFF0A0A12).copy(alpha = 0.97f)),
            ) {
                // Handle — tap or swipe-down past NP threshold → same onDismiss as ↓
                Column(
                    Modifier
                        .fillMaxWidth()
                        .testTag("lyrics_sheet_handle")
                        .height(adp(40f))
                        .clickable(onClick = onDismiss)
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragEnd = {
                                    if (shouldDismissVerticalDrag(handleDragPx, dismissThresholdPx)) {
                                        onDismiss()
                                    }
                                    handleDragPx = 0f
                                },
                                onDragCancel = { handleDragPx = 0f },
                                onVerticalDrag = { _, dragAmount ->
                                    if (dragAmount > 0) {
                                        handleDragPx = (handleDragPx + dragAmount).coerceAtLeast(0f)
                                    }
                                },
                            )
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier
                            .width(adp(40f))
                            .height(adp(4f))
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0xFF444444)),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = spacingL(), vertical = spacingS()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(adp(40f))
                            .clip(RoundedCornerShape(cornerL()))
                            .background(Color.White.copy(alpha = 0.1f))
                            .testTag("lyrics_dismiss_down")
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.KeyboardArrowDown,
                            stringResource(R.string.player_close_lyrics),
                            tint = Color.White,
                            modifier = Modifier.size(adp(22f)),
                        )
                    }
                    Spacer(Modifier.width(spacingS()))
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Mic, null, tint = BrandTeal, modifier = Modifier.size(adp(15f)))
                        Spacer(Modifier.width(spacingS()))
                        Text(
                            stringResource(R.string.player_lyrics),
                            color = Color.White,
                            fontSize = textHeadingM(),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                LyricsContent(
                    artist = artist,
                    title = title,
                    trackId = trackId,
                    positionMs = positionMs,
                    lyricsText = lyricsText,
                    lyricLines = lyricLines,
                    isLoading = lyricsLoading,
                    onSeekToMs = { seekMs ->
                        val fraction = if (durationMs > 0) seekMs.toFloat() / durationMs else 0f
                        onSeek(fraction)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** All non-callback state parameters for PlayerBar packed into one class
 *  to avoid exceeding the dex method signature limit (30+ params). */
@androidx.compose.runtime.Immutable
data class PlayerBarState(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val coverArtUrl: String? = null,
    val coverArtId: String? = null,
    val isCasting: Boolean = false,
    val castDeviceName: String? = null,
    val volume: Float = 1.0f,
    val repeatMode: Int = 0,
    val shuffleModeEnabled: Boolean = false,
    val sleepTimerEndMs: Long = 0L,
    val isStarred: Boolean = false,
    /** v41: local thumbs-down. Mutually exclusive with isStarred (like). */
    val isDisliked: Boolean = false,
    /** 0-5 user rating for the current track. */
    val trackRating: Int = 0,
    val nextTrackTitle: String? = null,
    val nextTrackArtist: String? = null,
    val trackIndex: Int = 0,
    val queueSize: Int = 0,
    val isOffline: Boolean = false,
    val isQueueSynced: Boolean = true,
    val downloadedTrackIds: Set<String> = emptySet(),
    val nextTracks: List<com.lucasdss.ftpmusic.app.playback.UpcomingTrack> = emptyList(),
    val expanded: Boolean = false,
    val colors: PlayerBarColors = PlayerBarColors(),
    val trackId: String? = null,
    val lyricsText: String? = null,
    val lyricLines: List<LyricLine> = emptyList(),
    val lyricsLoading: Boolean = false,
    val contextSource: String? = null,
    val priorityQueueSize: Int = 0,
    /**
     * Session Autoplay for this queue (Queue kill switch). Settings master lives
     * in Playback settings; this flag is per album/playlist context.
     */
    val continuousPlayEnabled: Boolean = true,
    /** Recently played for history band (ADR-0075); empty = hide section. */
    val queueHistory: List<com.lucasdss.ftpmusic.app.playback.QueueHistoryTrack> = emptyList(),
    val waveformBars: List<Float> = emptyList(),
    /** NP playback error strip (ADR-0094). */
    val playbackError: String? = null,
    /** Appearance: scrub and transport haptics. Default ON. */
    val playerHapticsEnabled: Boolean = true,
)

/** A single synced lyric line with timestamp (milliseconds from song start). */
data class LyricLine(val timeMs: Long, val text: String)

/** Strip HTML tags and LRC timestamps from lyrics text. */
fun cleanLyricText(text: String): String = text
    .replace(Regex("\\[[0-9]{2}:[0-9]{2}\\.[0-9]{2,3}]"), "") // strip LRC timestamps [mm:ss.xx]
    .replace("\\n", "\n") // literal backslash-n from JSON → actual newline
    .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("<[^>]*>"), "")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .trim()

/** Parse LRC-format text into synced LyricLines. Example: "[00:15.23]Line one\n[00:32.50]Line two" */
fun parseLrcText(text: String): List<LyricLine> {
    val regex = Regex("\\[([0-9]{2}):([0-9]{2})(?:\\.([0-9]{1,3}))?\\]([^\\[]*)")
    val lines = regex.findAll(text).map { match ->
        val min = match.groupValues[1].toLong()
        val sec = match.groupValues[2].toLong()
        val rawMs = match.groupValues[3]
        val msPart = rawMs.ifEmpty { "0" }.padEnd(3, '0').take(3).toLong()
        val timeMs = min * 60_000 + sec * 1000 + msPart
        val lyricText = cleanLyricText(match.groupValues[4])
        LyricLine(timeMs, lyricText)
    }.toList()

    // Capture text before the first timestamp (untimed intro stanza)
    val preText = text.substringBefore("[", "").trim()
    return if (preText.isNotEmpty() && preText.any { it.isLetter() }) {
        listOf(LyricLine(0, cleanLyricText(preText))) + lines
    } else {
        lines
    }
}

/** Strip HTML tags from lyrics text (legacy, delegates to cleanLyricText). */
internal fun stripHtmlTags(text: String): String = cleanLyricText(text)

/**
 * Binary search: index of the last line whose timeMs <= positionMs, or -1.
 * Lines must be time-sorted (see LyricsContent). Replaces the O(n) indexOfLast
 * scan that ran on every 200 ms position tick (P4).
 */
internal fun lastLyricIndexBefore(lines: List<LyricLine>, positionMs: Long): Int {
    var lo = 0
    var hi = lines.size - 1
    var result = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].timeMs <= positionMs) {
            result = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return result
}

/** Colors extracted from album cover art for gradient backgrounds. */
@androidx.compose.runtime.Immutable
data class PlayerBarColors(
    val darkMuted: Color? = null,
    val vibrant: Color? = null,
    val coverScheme: com.lucasdss.ftpmusic.app.ui.art.CoverScheme =
        com.lucasdss.ftpmusic.app.ui.art.CoverScheme.neutral(),
)

/** Formats milliseconds as m:ss for display on seek bars. */
@VisibleForTesting
fun formatPlayerBarTime(ms: Long): String {
    val seconds = (ms / 1000) % 60
    val minutes = (ms / 1000) / 60
    return "%d:%02d".format(minutes, seconds)
}

/** Album-art swipe resolution. Negative offset (finger left) = next track. */
internal enum class SwipeDecision { NEXT, PREV, NONE }

internal fun swipeDecision(offsetPx: Float, thresholdPx: Float): SwipeDecision = when {
    abs(offsetPx) <= thresholdPx -> SwipeDecision.NONE
    offsetPx < 0f -> SwipeDecision.NEXT
    else -> SwipeDecision.PREV
}

/**
 * Square art size for the Now Playing hero: fill the flexible slot up to
 * [maxWidth] − 2×[sideInset], limited by [maxHeight]. Never exceeds either axis.
 */
@VisibleForTesting
internal fun nowPlayingArtSize(maxWidth: Dp, maxHeight: Dp, sideInset: Dp): Dp {
    val widthBudget = (maxWidth - sideInset * 2).coerceAtLeast(0.dp)
    return minOf(widthBudget, maxHeight).coerceAtLeast(0.dp)
}

/** Bottom pad so title/seek/transport clear the overlaid queue peek strip. */
@Composable
private fun nowPlayingQueuePeekClearance(): Dp = adp(92f)

/**
 * Design v4 swipeable album art: left swipe = next track, right swipe = prev.
 * The art follows the finger at 25% translate + a slight rotation, with spring
 * overshoot back to center on release under the threshold (55dp). Next/prev
 * album art render as near-full-size decorative cards at the screen edges,
 * barely visible at rest (~4% hairline), sliding in at 50% of the drag.
 * Disabled while casting or with a single-item queue.
 */
@Composable
private fun SwipeableAlbumArt(
    coverArtUrl: String?,
    isCasting: Boolean,
    canSwipe: Boolean,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    modifier: Modifier = Modifier,
    artSize: Dp = nowPlayingArtSize(
        maxWidth = LocalConfiguration.current.screenWidthDp.dp,
        maxHeight = LocalConfiguration.current.screenWidthDp.dp,
        sideInset = spacing2XL(),
    ),
    nextCoverArtUrl: String? = null,
    prevCoverArtUrl: String? = null,
) {
    val density = LocalDensity.current
    val maxDragPx = with(density) { adp(200f).toPx() }
    val thresholdPx = with(density) { adp(55f).toPx() }
    // YT Music-style neighbors: near-full-size cards (0.9x the main art),
    // almost fully off-screen at rest (~4% hairline visible), sliding in
    // decisively (0.5x follow) while dragging.
    val peekSize = ((artSize * 0.9f).coerceAtLeast(adp(48f))).coerceAtMost(artSize)
    val peekSizePx = with(density) { peekSize.toPx() }
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    val albumArtShape = RoundedCornerShape(16.dp)
    val albumArtGlowColor = BrandTeal.copy(alpha = if (isCasting) 0.45f else 0.30f)
    val albumArtElevation = if (isCasting) 30.dp else 24.dp
    val context = androidx.compose.ui.platform.LocalContext.current
    val artPx = with(density) { artSize.roundToPx().coerceAtLeast(1) }
    val currentPainter = rememberAsyncImagePainter(
        ImageRequest.Builder(context).data(coverArtUrl).size(artPx).build(),
    )
    val prevPainter = rememberAsyncImagePainter(
        ImageRequest.Builder(context).data(prevCoverArtUrl).size(artPx).build(),
    )
    val nextPainter = rememberAsyncImagePainter(
        ImageRequest.Builder(context).data(nextCoverArtUrl).size(artPx).build(),
    )
    val reduceMotion = LocalReduceMotion.current
    val touchSlop = LocalViewConfiguration.current.touchSlop

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // Prev art peek — screen-left edge, drawn behind the current card.
        // Idle: ~4% hairline visible; swipe right pulls it inward. Decorative
        // (no pointer input), so it never blocks the drag on the current card.
        if (canSwipe && prevCoverArtUrl != null) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .size(peekSize)
                    .offset { IntOffset((-peekSizePx * 0.96f + offset.value * 0.5f).roundToInt(), 0) }
                    .clip(albumArtShape)
                    .testTag("now_playing_prev_peek"),
            ) {
                androidx.compose.foundation.Image(
                    painter = prevPainter,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        // Next art peek — screen-right edge. Swipe left pulls it inward.
        if (canSwipe && nextCoverArtUrl != null) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .size(peekSize)
                    .offset { IntOffset((peekSizePx * 0.96f + offset.value * 0.5f).roundToInt(), 0) }
                    .clip(albumArtShape)
                    .testTag("now_playing_next_peek"),
            ) {
                androidx.compose.foundation.Image(
                    painter = nextPainter,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        // Current art card — renders exactly as it did pre-carousel (proven to
        // load); clip + shadow keep it visually on top of the peek cards.
        Box(
            Modifier
                .size(artSize)
                .shadow(
                    elevation = albumArtElevation,
                    shape = albumArtShape,
                    ambientColor = albumArtGlowColor,
                    spotColor = albumArtGlowColor,
                )
                .clip(albumArtShape)
                .pointerInput(canSwipe, touchSlop, thresholdPx, maxDragPx, reduceMotion) {
                    // Axis-lock horizontal after touch slop so NP vertical dismiss
                    // wins diagonal-down gestures (ADR-0063).
                    if (!canSwipe) return@pointerInput
                    fun settleArt() {
                        scope.launch {
                            if (reduceMotion) {
                                offset.snapTo(0f)
                            } else {
                                offset.animateTo(
                                    0f,
                                    spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
                                )
                            }
                        }
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var totalX = 0f
                        var totalY = 0f
                        var lockedHorizontal: Boolean? = null
                        var dragging = true
                        while (dragging) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                dragging = false
                                break
                            }
                            val delta = change.positionChange()
                            when (lockedHorizontal) {
                                null -> {
                                    totalX += delta.x
                                    totalY += delta.y
                                    if (pastTouchSlop(totalX, totalY, touchSlop)) {
                                        lockedHorizontal = !dominantAxisIsVertical(totalX, totalY)
                                        if (lockedHorizontal == true) {
                                            change.consume()
                                            scope.launch {
                                                offset.snapTo(
                                                    totalX.coerceIn(-maxDragPx, maxDragPx),
                                                )
                                            }
                                        } else {
                                            dragging = false
                                            break
                                        }
                                    }
                                }
                                true -> {
                                    change.consume()
                                    scope.launch {
                                        offset.snapTo(
                                            (offset.value + delta.x).coerceIn(-maxDragPx, maxDragPx),
                                        )
                                    }
                                }
                                false -> {
                                    dragging = false
                                    break
                                }
                            }
                        }
                        if (lockedHorizontal == true) {
                            when (swipeDecision(offset.value, thresholdPx)) {
                                SwipeDecision.NEXT -> onNext()
                                SwipeDecision.PREV -> onPrev()
                                SwipeDecision.NONE -> {}
                            }
                            settleArt()
                        }
                    }
                },
        ) {
            // Current art — translated/rotated by the drag (25% follow).
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    translationX = offset.value * 0.25f
                    rotationZ = offset.value * 0.015f
                },
            ) {
                if (coverArtUrl != null) {
                    androidx.compose.foundation.Image(
                        painter = currentPainter,
                        contentDescription = "Cover",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(Modifier.fillMaxSize().background(Color(0xFF1E1E1E)), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Album,
                            null,
                            tint = Color(0xFF444444),
                            modifier = Modifier.size(miniPlayerHeight()),
                        )
                    }
                }
            }
        }
    }
}

/** EQ bars that animate only when [LocalReduceMotion] is false. */
@Composable
private fun NowPlayingEqBars(label: String) {
    Row(
        Modifier.width(adp(16f)).height(adp(14f)),
        horizontalArrangement = Arrangement.spacedBy(adp(2f)),
        verticalAlignment = Alignment.Bottom,
    ) {
        if (LocalReduceMotion.current) {
            listOf(0.45f, 0.75f, 0.55f).forEach { h ->
                Box(
                    Modifier.width(adp(3f))
                        .fillMaxHeight(h)
                        .clip(RoundedCornerShape(adp(1f)))
                        .background(BrandTeal),
                )
            }
        } else {
            val eqAnim = rememberInfiniteTransition(label = label)
            listOf(0.4f, 0.7f, 1.0f).forEachIndexed { j, h ->
                val anim by eqAnim.animateFloat(
                    initialValue = h * 0.3f,
                    targetValue = h,
                    animationSpec = infiniteRepeatable(
                        animation = tween(400 + j * 150, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "bar$j",
                )
                Box(
                    Modifier.width(adp(3f))
                        .fillMaxHeight(anim)
                        .clip(RoundedCornerShape(adp(1f)))
                        .background(BrandTeal),
                )
            }
        }
    }
}

/** Design v4 round reaction button — market hit [reactionHitSize]. */
@Composable
private fun ReactionCircle(
    active: Boolean,
    activeColor: Color,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(reactionHitSize())
            .clip(CircleShape)
            .then(
                if (active) {
                    Modifier.background(activeColor.copy(alpha = 0.18f))
                        .border(1.dp, activeColor.copy(alpha = 0.4f), CircleShape)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        icon(if (active) activeColor else NavUnselected)
    }
}

@VisibleForTesting
internal fun queueRowKey(track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack): Any = when {
    track.entryId > 0 -> track.entryId
    track.trackId != null -> "id-${track.trackId}"
    else -> "qi-${track.queueIndex}-${track.title}"
}

/** Idle (non-drag) fill for queue rows — opaque so swipe-delete red cannot bleed. */
@VisibleForTesting
internal val QueueTrackRowIdleBackground = SurfaceElevated

/** Swipe-to-remove wrapper around [QueueTrackRow] for the prod queue sheet. */
@Composable
private fun QueueDismissTrackRow(
    track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack,
    isPlaying: Boolean,
    isDragging: Boolean,
    downloadedTrackIds: Set<String>,
    onPlayQueueItem: (Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onLongPressSelect: () -> Unit = {},
    dragHandleModifier: Modifier = Modifier,
    queuedByLabel: String? = null,
) {
    if (selectionMode) {
        QueueTrackRow(
            index = track.queueIndex,
            track = track,
            isPlaying = isPlaying,
            onPlayQueueItem = onPlayQueueItem,
            onRemoveFromQueue = onRemoveFromQueue,
            downloadedTrackIds = downloadedTrackIds,
            isDragging = isDragging,
            selectionMode = true,
            selected = selected,
            onToggleSelect = onToggleSelect,
            onLongPressSelect = onLongPressSelect,
            dragHandleModifier = dragHandleModifier,
            queuedByLabel = queuedByLabel,
        )
        return
    }
    SwipeToDismissBox(
        state = rememberSwipeToDismissBoxState(
            confirmValueChange = { value ->
                if (value == SwipeToDismissBoxValue.EndToStart) {
                    onRemoveFromQueue(track.queueIndex)
                    true
                } else {
                    false
                }
            },
        ),
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(DestructiveRed),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(
                    Icons.Default.Delete,
                    stringResource(R.string.player_remove),
                    tint = Foreground,
                    modifier = Modifier.padding(end = spacingXL()),
                )
            }
        },
        enableDismissFromStartToEnd = false,
    ) {
        QueueTrackRow(
            index = track.queueIndex,
            track = track,
            isPlaying = isPlaying,
            onPlayQueueItem = onPlayQueueItem,
            onRemoveFromQueue = onRemoveFromQueue,
            downloadedTrackIds = downloadedTrackIds,
            isDragging = isDragging,
            selectionMode = false,
            selected = false,
            onToggleSelect = onToggleSelect,
            onLongPressSelect = onLongPressSelect,
            dragHandleModifier = dragHandleModifier,
            queuedByLabel = queuedByLabel,
        )
    }
}

/** Reusable queue track row for both priority and context sections. */
@Composable
private fun QueueTrackRow(
    index: Int,
    track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack,
    isPlaying: Boolean,
    onPlayQueueItem: (Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    downloadedTrackIds: Set<String>,
    dimmed: Boolean = false,
    isDragging: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onLongPressSelect: () -> Unit = {},
    dragHandleModifier: Modifier = Modifier,
    queuedByLabel: String? = null,
) {
    val rowBg = when {
        selected -> MaterialTheme.colorScheme.surfaceVariant
        isDragging -> MaterialTheme.colorScheme.surfaceVariant
        else -> QueueTrackRowIdleBackground
    }
    Row(
        Modifier.fillMaxWidth()
            .background(rowBg)
            .testTag("queue_track_row")
            .pointerInput(selectionMode, selected) {
                detectTapGestures(
                    onLongPress = { onLongPressSelect() },
                    onTap = {
                        if (selectionMode) onToggleSelect() else onPlayQueueItem(index)
                    },
                )
            }
            .padding(vertical = adp(6f), horizontal = spacingS()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() },
                colors = CheckboxDefaults.colors(
                    checkedColor = BrandTeal,
                    uncheckedColor = NavUnselected,
                    checkmarkColor = Foreground,
                ),
                modifier = Modifier
                    .size(adp(48f))
                    .testTag("queue_select_checkbox"),
            )
        } else {
            Icon(
                Icons.Default.DragHandle,
                stringResource(R.string.player_drag_handle),
                tint = NavUnselected,
                modifier = Modifier
                    .size(adp(48f))
                    .padding(spacingS())
                    .then(dragHandleModifier)
                    .testTag("queue_drag_handle"),
            )
        }
        Spacer(Modifier.width(spacingXS()))
        Box(Modifier.size(adp(40f)).clip(RoundedCornerShape(cornerS())), contentAlignment = Alignment.Center) {
            if (track.coverArtUrl != null) {
                CoverArtImage(
                    url = track.coverArtUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    decodeSize = adp(40f),
                )
            } else {
                Box(Modifier.fillMaxSize().background(Surface), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.MusicNote, null, tint = NavUnselected, modifier = Modifier.size(adp(16f)))
                }
            }
            if (track.isCurrent && !dimmed && isPlaying) {
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    NowPlayingEqBars(label = "eq_pb_${track.trackId ?: "q$index"}")
                }
            }
        }
        Spacer(Modifier.width(spacingM()))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = if (dimmed) NavUnselected else Foreground,
                fontSize = textHeadingS(),
                fontWeight = primaryTextWeight(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            track.artist?.let {
                Text(
                    text = it,
                    color = NavUnselected,
                    fontSize = textLabelM(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (!queuedByLabel.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.player_party_added_by, queuedByLabel),
                    color = BrandPurple.copy(alpha = 0.9f),
                    fontSize = textLabelS(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("queue_track_queued_by"),
                )
            }
            if (track.durationMs > 0) {
                Text(
                    formatPlayerBarTime(track.durationMs),
                    color = NavUnselected,
                    fontSize = textLabelS(),
                    fontFamily = interFontFamily(),
                )
            }
        }
        if (track.trackId != null && track.trackId in downloadedTrackIds) {
            DownloadDot("downloaded")
            Spacer(Modifier.width(spacingS()))
        }
        if (!selectionMode) {
            Box(
                Modifier
                    .size(adp(48f))
                    .clickable { onRemoveFromQueue(index) }
                    .testTag("queue_remove"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Close,
                    stringResource(R.string.player_remove),
                    tint = NavUnselected,
                    modifier = Modifier.size(iconSmall()),
                )
            }
        }
    }
}

/** Recently Played band row — no drag; tap / Play Next → PRIORITY insert. */
@Composable
private fun QueueHistoryRow(track: com.lucasdss.ftpmusic.app.playback.QueueHistoryTrack, onPlayNext: () -> Unit) {
    val coverUrl = com.lucasdss.ftpmusic.app.ui.library.rememberCoverArtUrl(track.coverArtId, size = 80)
    Row(
        Modifier
            .fillMaxWidth()
            .background(QueueTrackRowIdleBackground)
            .clickable(onClick = onPlayNext)
            .padding(vertical = adp(6f), horizontal = spacingS())
            .testTag("queue_history_row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(adp(40f)).clip(RoundedCornerShape(cornerS())),
            contentAlignment = Alignment.Center,
        ) {
            if (coverUrl != null) {
                CoverArtImage(
                    url = coverUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    decodeSize = adp(40f),
                )
            } else {
                Box(Modifier.fillMaxSize().background(Surface), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.MusicNote, null, tint = NavUnselected, modifier = Modifier.size(adp(16f)))
                }
            }
        }
        Spacer(Modifier.width(spacingM()))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = Foreground,
                fontSize = textHeadingS(),
                fontWeight = primaryTextWeight(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            track.artist?.let {
                Text(
                    text = it,
                    color = NavUnselected,
                    fontSize = textLabelM(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Box(
            Modifier
                .size(adp(48f))
                .clickable(onClick = onPlayNext)
                .testTag("queue_history_play_next"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.PlaylistPlay,
                stringResource(R.string.player_play_next),
                tint = NavUnselected,
                modifier = Modifier.size(iconSmall()),
            )
        }
    }
}

/** Compact save-queue-as-playlist dialog (mirrors Album CreatePlaylistDialog). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSavePlaylistDialog(initialName: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var saving by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(Modifier.padding(horizontal = spacingXL(), vertical = spacingM())) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .width(adp(32f))
                        .height(adp(4f))
                        .clip(RoundedCornerShape(adp(2f)))
                        .background(Color(0xFF444444)),
                )
            }
            Spacer(Modifier.height(spacingL()))
            Text(
                stringResource(R.string.player_save_queue_title),
                color = Foreground,
                fontSize = textHeadingM(),
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(spacingL()))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = {
                    Text(stringResource(R.string.player_save_queue), color = Color(0xFF666666))
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Foreground,
                    unfocusedTextColor = Foreground,
                    focusedBorderColor = BrandTeal,
                    unfocusedBorderColor = Foreground.copy(alpha = 0.1f),
                    focusedContainerColor = Color(0xFF252538),
                    unfocusedContainerColor = Color(0xFF252538),
                    cursorColor = BrandTeal,
                ),
                modifier = Modifier.fillMaxWidth().testTag("queue_save_name_field"),
                shape = RoundedCornerShape(cornerM()),
                singleLine = true,
            )
            Spacer(Modifier.height(spacingL()))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacingM())) {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF252538)),
                    modifier = Modifier.weight(1f).height(adp(48f)),
                ) {
                    Text(
                        stringResource(R.string.player_cancel_select),
                        color = NavUnselected,
                        fontSize = textBodyM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Button(
                    onClick = {
                        saving = true
                        onSave(name.trim())
                    },
                    enabled = name.isNotBlank() && !saving,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent.copy(alpha = 0.4f),
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(adp(48f))
                        .background(
                            Brush.linearGradient(listOf(BrandTeal, BrandPurple)),
                            RoundedCornerShape(cornerM()),
                        )
                        .testTag("queue_save_confirm"),
                ) {
                    Text(
                        stringResource(R.string.player_save_queue),
                        color = Foreground,
                        fontSize = textBodyM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.height(spacingXL()))
        }
    }
}

/** Synced lyrics display with time-based highlighting. Fetches via getLyrics API. */
@Composable
private fun LyricsContent(
    artist: String?,
    title: String?,
    trackId: String? = null,
    positionMs: Long,
    lyricsText: String? = null,
    lyricLines: List<LyricLine> = emptyList(),
    isLoading: Boolean = false,
    onSeekToMs: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // Reset scroll when track changes (not first-line timeMs — collisions across tracks).
    val listState = remember(trackId) { androidx.compose.foundation.lazy.LazyListState() }

    // Keep screen on while viewing lyrics
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val sortedLines = remember(lyricLines) { lyricLines.sortedBy { it.timeMs } }
    val isSynced = remember(sortedLines) { sortedLines.any { it.timeMs > 0L } }
    val cleanedUnstructured = remember(lyricsText) { lyricsText?.let { cleanLyricText(it) } }

    val activeIndex = lastLyricIndexBefore(sortedLines, positionMs)

    // Pause auto-scroll briefly after user interaction so animateScroll does not fight finger.
    var suppressAutoScrollUntil by remember(trackId) { mutableLongStateOf(0L) }
    var programmaticScroll by remember { mutableStateOf(false) }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && !programmaticScroll) {
            suppressAutoScrollUntil = System.currentTimeMillis() + 3_000L
        }
    }
    LaunchedEffect(activeIndex) {
        if (System.currentTimeMillis() < suppressAutoScrollUntil) return@LaunchedEffect
        if (activeIndex >= 0 && sortedLines.isNotEmpty()) {
            programmaticScroll = true
            try {
                listState.animateScrollToItem(maxOf(0, activeIndex - 2))
            } finally {
                programmaticScroll = false
            }
        }
    }

    Column(modifier = modifier.padding(horizontal = spacingL())) {
        Row(Modifier.padding(vertical = spacingS()), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Mic, null, tint = BrandTeal, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (isSynced) {
                    stringResource(R.string.player_synced_lyrics)
                } else {
                    stringResource(R.string.player_lyrics)
                },
                color = NavUnselected,
                fontSize = textLabelS(),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                sortedLines.isNotEmpty() && isSynced -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(spacingXS()),
                        contentPadding = PaddingValues(vertical = spacingL()),
                    ) {
                        itemsIndexed(sortedLines, key = { idx, line -> "${line.timeMs}-$idx" }) { idx, line ->
                            val isActive = idx == activeIndex
                            val isPast = idx < activeIndex
                            Row(
                                modifier = Modifier.fillMaxWidth().height(
                                    IntrinsicSize.Max,
                                ).padding(vertical = spacingXS()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.width(adp(40f)).fillMaxHeight(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isActive) {
                                        Box(
                                            Modifier
                                                .width(adp(3f))
                                                .fillMaxHeight(0.6f)
                                                .clip(RoundedCornerShape(adp(1.5f)))
                                                .background(BrandTeal),
                                        )
                                    }
                                }
                                Column(
                                    Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    val textColor = when {
                                        isActive -> Color.White
                                        isPast -> Color(0xFF2E2E4A)
                                        else -> Color(0xFF4A4A6A)
                                    }
                                    val fontSize = if (isActive) asp(24f) else asp(18f)
                                    Text(
                                        // Already cleaned at parse time — no per-tick stripHtmlTags.
                                        text = line.text,
                                        color = textColor,
                                        fontSize = fontSize,
                                        fontWeight = FontWeight.SemiBold,
                                        lineHeight = (fontSize.value * 1.4).sp,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        modifier = Modifier
                                            .clickable { onSeekToMs(line.timeMs) },
                                    )
                                }
                                Spacer(Modifier.width(adp(40f)))
                            }
                        }
                    }
                }

                cleanedUnstructured != null && cleanedUnstructured.isNotBlank() -> {
                    val scrollState = rememberScrollState()
                    Text(
                        text = cleanedUnstructured,
                        color = Color(0xFFCCCCCC),
                        fontSize = textBodyL(),
                        lineHeight = asp(24f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier
                            .verticalScroll(scrollState)
                            .padding(vertical = spacingL()),
                    )
                }

                else -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (isLoading) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    color = BrandTeal,
                                    modifier = Modifier.size(adp(32f)),
                                    strokeWidth = adp(3f),
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.player_loading_lyrics),
                                    color = NavUnselected,
                                    fontSize = textBodyM(),
                                )
                            }
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.MusicNote,
                                    null,
                                    tint = Color(0xFF333333),
                                    modifier = Modifier.size(iconLarge()),
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    if (artist != null && title != null) {
                                        stringResource(
                                            R.string.player_track_by_artist,
                                            title,
                                            artist,
                                        )
                                    } else {
                                        stringResource(R.string.player_no_track_playing)
                                    },
                                    color = NavUnselected,
                                    fontSize = textBodyM(),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    stringResource(R.string.player_no_lyrics),
                                    color = NavUnselected,
                                    fontSize = textLabelM(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Map device volume (0.0–1.0) to display slider value with cube-root curve. */
internal fun volumeToDisplay(deviceVolume: Float): Float {
    if (deviceVolume <= 0f) return 0f
    return kotlin.math.cbrt(deviceVolume.coerceIn(0f, 1f))
}

/** Map display slider value (0.0–1.0) to device volume with power-of-3 curve. */
internal fun displayToVolume(display: Float): Float = display.coerceIn(0f, 1f).let { it * it * it }

/** First-press display=0 while the thumb is not at 0. Mid-drag 0 is real. */
internal fun isSpuriousZeroDisplay(display: Float, baselineDisplay: Float): Boolean =
    display <= 0.001f && baselineDisplay > 0.05f

/**
 * ADR-0123: drag baseline when casting. Prefer pending / confirmed / device
 * holder values when Compose still shows stale local default (~1.0) or false 0.
 */
internal fun resolveCastDragBaseline(uiVolume: Float): Float {
    val pending = PlayerHolder.pendingCastVolume
    if (pending != null) return pending.coerceIn(0f, 1f)
    val holder = when {
        PlayerHolder.castVolume > 0.001f -> PlayerHolder.castVolume
        else -> PlayerHolder.castDeviceVolume
    }.coerceIn(0f, 1f)
    // Stale UI at max (common: local PlaybackState.volume survived connect).
    if (uiVolume >= 0.99f && kotlin.math.abs(holder - uiVolume) > 0.05f) {
        return holder
    }
    // Stale UI at zero while holder has a real mid-scale level.
    if (uiVolume <= 0.001f && holder > 0.05f) {
        return holder
    }
    return uiVolume.coerceIn(0f, 1f)
}

/** Delta send for the cast slider. */
internal fun volumeForDrag(display: Float, dragStartVolume: Float, dragStartDisplay: Float): Float {
    val delta = display - dragStartDisplay
    val deltaVolume = displayToVolume(dragStartDisplay + delta) - displayToVolume(dragStartDisplay)
    return (dragStartVolume + deltaVolume).coerceIn(0f, 1f)
}
