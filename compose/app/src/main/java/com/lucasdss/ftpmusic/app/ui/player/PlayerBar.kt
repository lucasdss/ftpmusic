package com.lucasdss.ftpmusic.app.ui.player

import androidx.annotation.VisibleForTesting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController
import com.lucasdss.ftpmusic.app.playback.AutoBrowseIds
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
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
@OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
)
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
    onDislikeArtist: () -> Unit = {},
    onDownload: () -> Unit = {},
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
    onEqualizer: () -> Unit = {},
    onCast: () -> Unit = {},
    onMoveQueueItem: (Int, Int) -> Unit = { _, _ -> },
    onBeginQueueReorder: (entryId: Int, fromIndex: Int) -> Unit = { _, _ -> },
    onCommitQueueReorder: () -> Unit = {},
    onShareQueue: () -> Unit = {},
    onSaveQueueAsPlaylist: (String) -> Unit = {},
    onSaveTrackToPlaylist: () -> Unit = {},
    onSaveTrackIdToPlaylist: (String) -> Unit = {},
    onDownloadTrack: (String) -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    onOpenAlbum: (String) -> Unit = {},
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
            val lyricsVisibility = remember { MutableTransitionState(false) }
            lyricsVisibility.targetState = showLyrics
            val lyricsCoveringPeek = lyricsVisibility.currentState || lyricsVisibility.targetState
            var showShareTrack by remember(state.title, state.artist) { mutableStateOf(false) }
            var queueShare by remember { mutableStateOf<QueueRowShare?>(null) }
            // Queue sheet drag-follow: 0f = closed, 1f = fully open. The sheet
            // translates with the finger during the swipe and springs to an anchor
            // on release — the boolean above only gates composition + dismiss.
            val queueOffset = remember(state.title, state.artist) { Animatable(0f) }
            val queueFraction = remember(state.title, state.artist) { mutableFloatStateOf(0f) }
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
            suspend fun animateQueueTo(target: Float) {
                val settled = target.coerceIn(0f, 1f)
                queueOffset.stop()
                if (reduceMotion) {
                    queueOffset.snapTo(settled)
                    queueFraction.floatValue = settled
                    return
                }
                queueOffset.snapTo(queueFraction.floatValue)
                queueOffset.animateTo(
                    settled,
                    spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                ) {
                    queueFraction.floatValue = value
                }
            }
            var lyricsPredictiveProgress by remember { mutableFloatStateOf(0f) }
            var showOverflow by remember(state.title, state.artist) { mutableStateOf(false) }
            var showAbout by remember(state.title, state.artist) { mutableStateOf(false) }
            fun closeQueueSheet() {
                if (!showQueue) return
                queueScope.launch {
                    queueOffset.stop()
                    queueOffset.snapTo(0f)
                    queueFraction.floatValue = 0f
                }
                showQueue = false
            }
            fun openQueueSheet() {
                showOverflow = false
                showAbout = false
                if (showLyrics) showLyrics = false
                showQueue = true
                onQueueSheetOpened()
            }
            fun openLyrics() {
                showOverflow = false
                showAbout = false
                if (showQueue) {
                    queueScope.launch {
                        queueOffset.stop()
                        queueOffset.snapTo(0f)
                        queueFraction.floatValue = 0f
                    }
                    showQueue = false
                }
                showLyrics = true
            }
            PredictiveBackHandler(enabled = showQueue) { progress ->
                try {
                    progress.collect { event ->
                        queueFraction.floatValue = (1f - event.progress).coerceIn(0f, 1f)
                    }
                } catch (e: CancellationException) {
                    animateQueueTo(1f)
                    throw e
                }
                queueFraction.floatValue = 0f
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
                    enabled = npDragDismissEnabled(
                        showQueue,
                        showLyrics,
                        showShareTrack || queueShare != null,
                        showOverflow,
                        showAbout,
                    ),
                    onDismiss = onBack,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        // Cast / sleep strips only — Scaffold already applied status inset once.
                        // Party banners removed; party lives in the on-art overlay header.
                        PlayerStatusStrips(
                            state = state,
                            onSleepTimer = onSleepTimer,
                        )

                        // ── Main body — Mix-like art with overlay chrome (no scroll) ──
                        val onShowLyricsClick = remember(state.title, state.artist) { { openLyrics() } }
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
                            onDislikeArtist = onDislikeArtist,
                            onDownload = onDownload,
                            queueOpen = showQueue,
                            queueFraction = queueFraction,
                            onSaveTrackToPlaylist = {
                                showOverflow = false
                                showAbout = false
                                showLyrics = false
                                closeQueueSheet()
                                onSaveTrackToPlaylist()
                            },
                            overflowOpen = showOverflow,
                            onOverflowOpenChange = { showOverflow = it },
                            onAbout = {
                                showOverflow = false
                                showLyrics = false
                                closeQueueSheet()
                                showAbout = true
                            },
                            onShareTrack = {
                                showOverflow = false
                                showAbout = false
                                showLyrics = false
                                closeQueueSheet()
                                if (!state.trackId.isNullOrBlank()) showShareTrack = true
                            },
                            onRate = onRate,
                            onShowLyrics = onShowLyricsClick,
                            onDismissPlaybackError = onDismissPlaybackError,
                            onBack = onBack,
                            onArtistClick = onArtistClick,
                            onAlbumClick = onAlbumClick,
                            onSleepTimer = onSleepTimer,
                            onEqualizer = onEqualizer,
                            partyAvailable = partyAvailable,
                            partyActive = partyActive,
                            partyStarting = partyStarting,
                            partyListeningMode = partyListeningMode,
                            onStartParty = onStartParty,
                            onOpenPartyInvite = onOpenPartyInvite,
                            partySuggestionCount = partySuggestionCount,
                            onOpenPartySuggestions = onOpenPartySuggestions,
                        )
                    }

                    val rowShare = queueShare
                    if (rowShare != null) {
                        ShareTrackSheet(
                            title = rowShare.title,
                            artist = rowShare.artist,
                            onConfirm = { action, onComplete ->
                                onShareTrack(
                                    rowShare.trackId,
                                    rowShare.title,
                                    rowShare.artist,
                                    action,
                                    onComplete,
                                )
                            },
                            onDismiss = { queueShare = null },
                        )
                    } else if (showShareTrack) {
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

                    if (showAbout) {
                        com.lucasdss.ftpmusic.app.ui.artist.ArtistAboutSheet(
                            artistName = state.artist.orEmpty(),
                            biography = state.artistBiography,
                            publicRating = state.artistPublicRating,
                            publicRatingVotes = state.artistPublicRatingVotes,
                            onDismiss = { showAbout = false },
                        )
                    }

                    // Lyrics cover the screen. The Up Next peek stays out until
                    // the overlay has finished leaving.
                    PlayerLyricsOverlay(
                        state = state,
                        positionMs = position,
                        durationMs = duration,
                        visibility = lyricsVisibility,
                        predictiveProgress = lyricsPredictiveProgress,
                        onDismiss = { showLyrics = false },
                        onSeek = onSeek,
                    )

                    PlayerQueuePanel(
                        state = state,
                        duration = duration,
                        showQueue = showQueue,
                        hidePeek = lyricsCoveringPeek,
                        queueOffset = queueOffset,
                        queueFraction = queueFraction,
                        animateQueueTo = { target -> animateQueueTo(target) },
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
                        onDownloadTrack = onDownloadTrack,
                        onSaveTrackIdToPlaylist = onSaveTrackIdToPlaylist,
                        onOpenArtist = onOpenArtist,
                        onOpenAlbum = onOpenAlbum,
                        onShareRow = { id, title, artist ->
                            queueShare = QueueRowShare(id, title, artist)
                        },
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
                val accent = colors.vibrant ?: MaterialTheme.colorScheme.primary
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
                                .background(MaterialTheme.colorScheme.primary)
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
                                            .background(if (!isQueueSynced) Color(0xFFF0A040) else MaterialTheme.colorScheme.primary),
                                    )
                                }
                            }
                            Spacer(Modifier.width(spacingXS()))
                            FittingText(
                                text = castDeviceName
                                    ?: stringResource(R.string.player_casting),
                                color = if (!isQueueSynced) Color(0xFFF0A040) else MaterialTheme.colorScheme.primary,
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
                            Surface(color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.2f), shape = RoundedCornerShape(cornerS())) {
                                Text(
                                    "+$priorityQueueSize",
                                    modifier = Modifier.padding(horizontal = spacingXS(), vertical = 1.dp),
                                    color = MaterialTheme.colorScheme.secondary,
                                    fontSize = textMicro(),
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
                if (partyActive) {
                    Spacer(Modifier.width(spacingXS()))
                    val partyAccent = partyModeAccent(partyListeningMode)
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
                            color = MaterialTheme.colorScheme.primary,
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

/**
 * Full-mode status strips only (cast + sleep countdown). Party banners were
 * removed — party chrome lives in [PlayerNpOverlayHeader] on the art.
 * Scaffold already applies the status-bar inset once for this route.
 */
@Composable
private fun PlayerStatusStrips(
    state: PlayerBarState,
    onSleepTimer: () -> Unit = {},
) {
    with(state) {
        if (isCasting) {
            Row(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .padding(horizontal = spacingXL(), vertical = spacingS()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Cast, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(adp(12f)))
                Spacer(Modifier.width(spacingS()))
                FittingText(
                    text = if (castDeviceName != null) {
                        stringResource(R.string.player_casting_to, castDeviceName!!)
                    } else {
                        stringResource(R.string.player_casting)
                    },
                    color = MaterialTheme.colorScheme.primary,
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
        if (playerChrome.showSleepTimer && sleepTimerEndMs > 0L) {
            val remainingSec by produceSleepCountdown(sleepTimerEndMs)
            if (remainingSec > 0L) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .padding(horizontal = spacingXL(), vertical = spacingS())
                        .clickable { onSleepTimer() },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Timer, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(adp(12f)))
                    Spacer(Modifier.width(spacingS()))
                    FittingText(
                        text = stringResource(
                            R.string.player_sleep_timer_remaining,
                            formatPlayerBarTime(remainingSec * 1000),
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = textLabelS(),
                        minFontSize = textMicro(),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** On-art NP chrome: Minimize · Now Playing · Cast · overflow. Party lives on the wash row. */
@Composable
private fun PlayerNpOverlayHeader(
    overflowOpen: Boolean,
    onOverflowOpenChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onSleepTimer: () -> Unit,
    onEqualizer: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onShare: () -> Unit,
    onArtist: () -> Unit,
    onAlbum: () -> Unit,
    onAbout: () -> Unit,
    sleepTimerEndMs: Long,
    trackId: String?,
    artistId: String?,
    albumId: String?,
    artistBiography: String?,
    artistPublicRating: Double?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingL(), vertical = spacingS())
            .testTag("now_playing_overlay_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(adp(48f))
                .clip(RoundedCornerShape(cornerL()))
                .background(Color.Black.copy(alpha = 0.35f))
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
        Text(
            text = stringResource(R.string.player_now_playing),
            color = Color.White,
            fontSize = textBodyM(),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = spacingS())
                .testTag("now_playing_playing_from"),
            textAlign = TextAlign.Center,
        )
        CastButton(prominent = true)
        Box {
            IconButton(
                onClick = { onOverflowOpenChange(true) },
                modifier = Modifier.testTag("now_playing_overflow"),
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.player_more),
                    tint = Color.White.copy(alpha = 0.85f),
                )
            }
            NowPlayingOverflowMenu(
                expanded = overflowOpen,
                onDismiss = { onOverflowOpenChange(false) },
                onSleepTimer = onSleepTimer,
                onEqualizer = onEqualizer,
                onAddToPlaylist = onAddToPlaylist,
                onShare = onShare,
                onArtist = onArtist,
                onAlbum = onAlbum,
                onAbout = onAbout,
                sleepTimerEndMs = sleepTimerEndMs,
                trackId = trackId,
                artistId = artistId,
                albumId = albumId,
                artistBiography = artistBiography,
                artistPublicRating = artistPublicRating,
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun NowPlayingOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onSleepTimer: () -> Unit,
    onEqualizer: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onShare: () -> Unit,
    onArtist: () -> Unit,
    onAlbum: () -> Unit,
    onAbout: () -> Unit,
    sleepTimerEndMs: Long,
    trackId: String?,
    artistId: String?,
    albumId: String?,
    artistBiography: String?,
    artistPublicRating: Double?,
) {
    val chrome = LocalPlayerChromePrefs.current
    val eqActive = EqualizerController.isActiveCurve()
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (chrome.showSleepTimer && expanded) {
            OverflowSleepRow(
                sleepTimerEndMs = sleepTimerEndMs,
                onClick = {
                    onDismiss()
                    onSleepTimer()
                },
            )
        }
        OverflowMenuRow(
            label = stringResource(
                if (eqActive) {
                    R.string.player_equalizer_menu_active
                } else {
                    R.string.player_equalizer_menu
                },
            ),
            icon = Icons.Default.Equalizer,
            onClick = {
                onDismiss()
                onEqualizer()
            },
            modifier = Modifier.testTag("now_playing_overflow_equalizer"),
            tint = if (eqActive) {
                LocalFtpColors.current.primary
            } else {
                LocalFtpColors.current.foreground.copy(alpha = 0.85f)
            },
        )
        if (!trackId.isNullOrBlank()) {
            OverflowMenuRow(
                label = stringResource(R.string.player_add_to_playlist),
                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                onClick = {
                    onDismiss()
                    onAddToPlaylist()
                },
                modifier = Modifier.testTag("now_playing_overflow_playlist"),
            )
            OverflowMenuRow(
                label = stringResource(R.string.player_share_track),
                icon = Icons.Default.Share,
                onClick = {
                    onDismiss()
                    onShare()
                },
                modifier = Modifier.testTag("now_playing_overflow_share"),
            )
        }
        if (!artistId.isNullOrBlank()) {
            OverflowMenuRow(
                label = stringResource(R.string.player_go_to_artist),
                icon = Icons.Default.Person,
                onClick = {
                    onDismiss()
                    onArtist()
                },
                modifier = Modifier.testTag("now_playing_overflow_artist"),
            )
        }
        if (!albumId.isNullOrBlank()) {
            OverflowMenuRow(
                label = stringResource(R.string.player_go_to_album),
                icon = Icons.Default.Album,
                onClick = {
                    onDismiss()
                    onAlbum()
                },
                modifier = Modifier.testTag("now_playing_overflow_album"),
            )
        }
        if (!artistId.isNullOrBlank() &&
            com.lucasdss.ftpmusic.app.ui.artist.ArtistBioUi.shouldShowAbout(
                artistBiography,
                artistPublicRating,
            )
        ) {
            OverflowMenuRow(
                label = stringResource(R.string.artist_about),
                icon = Icons.Default.Info,
                onClick = {
                    onDismiss()
                    onAbout()
                },
                modifier = Modifier.testTag("now_playing_overflow_about"),
            )
        }
    }
}

/** Countdown lives here so a running timer does not recompose the player once a second. */
@Composable
private fun OverflowSleepRow(
    sleepTimerEndMs: Long,
    onClick: () -> Unit,
) {
    val remainingSec by produceSleepCountdown(sleepTimerEndMs)
    val active = sleepTimerEndMs > 0L && remainingSec > 0L
    val label = if (active) {
        stringResource(R.string.player_sleep_timer_remaining, formatPlayerBarTime(remainingSec * 1000))
    } else {
        stringResource(R.string.player_sleep_timer)
    }
    OverflowMenuRow(
        label = label,
        icon = Icons.Default.Timer,
        tint = if (active) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f),
        onClick = onClick,
        modifier = Modifier.testTag("now_playing_overflow_sleep"),
    )
}

/** Leading icon is decorative. The row label is the spoken name. */
@Composable
private fun OverflowMenuRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.White.copy(alpha = 0.85f),
) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = {
            Icon(icon, contentDescription = null, tint = tint)
        },
        onClick = onClick,
        modifier = modifier,
    )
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

/** Full-mode main body: Mix-like art pager, on-art chrome/meta, seek, transport.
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
    onDislikeArtist: () -> Unit,
    onDownload: () -> Unit,
    onSaveTrackToPlaylist: () -> Unit = {},
    onShareTrack: () -> Unit = {},
    onRate: (Int) -> Unit,
    onShowLyrics: () -> Unit,
    queueOpen: Boolean = false,
    queueFraction: androidx.compose.runtime.MutableFloatState? = null,
    overflowOpen: Boolean = false,
    onOverflowOpenChange: (Boolean) -> Unit = {},
    onAbout: () -> Unit = {},
    onDismissPlaybackError: () -> Unit = {},
    onBack: () -> Unit = {},
    onArtistClick: () -> Unit = {},
    onAlbumClick: () -> Unit = {},
    onSleepTimer: () -> Unit = {},
    onEqualizer: () -> Unit = {},
    partyAvailable: Boolean = false,
    partyActive: Boolean = false,
    partyStarting: Boolean = false,
    partyListeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    onStartParty: () -> Unit = {},
    onOpenPartyInvite: () -> Unit = {},
    partySuggestionCount: Int = 0,
    onOpenPartySuggestions: () -> Unit = {},
) {
    val transportView = LocalView.current
    with(state) {
        // Art flush under strips; weighted transparent wash fills under art so
        // ArtBackdrop shows through (peek clearance keeps transport clear).
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = nowPlayingQueuePeekClearance()),
        ) {
            val controlsReserve = adp(168f)
            val artBudgetHeight = (maxHeight - controlsReserve).coerceAtLeast(0.dp)
            val artSizeDp = nowPlayingArtSize(maxWidth, artBudgetHeight, 0.dp)
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .size(artSizeDp)
                        .align(Alignment.CenterHorizontally)
                        .graphicsLayer {
                            val f = queueFraction?.floatValue?.coerceIn(0f, 1f) ?: 0f
                            val scale = 1f - 0.28f * f
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                        }
                        .testTag("now_playing_art_hero"),
                ) {
                    SwipeableAlbumArt(
                        coverArtUrl = coverArtUrl,
                        tracks = nextTracks,
                        isCasting = isCasting,
                        canSwipe = queueSize > 1,
                        queueOpen = queueOpen,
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
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Top readability scrim for overlay chrome.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(adp(88f))
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent),
                                ),
                            ),
                    )
                    PlayerNpOverlayHeader(
                        overflowOpen = overflowOpen,
                        onOverflowOpenChange = onOverflowOpenChange,
                        onBack = onBack,
                        onSleepTimer = onSleepTimer,
                        onEqualizer = onEqualizer,
                        onAddToPlaylist = onSaveTrackToPlaylist,
                        onShare = onShareTrack,
                        onArtist = onArtistClick,
                        onAlbum = onAlbumClick,
                        onAbout = onAbout,
                        sleepTimerEndMs = sleepTimerEndMs,
                        trackId = trackId,
                        artistId = artistId,
                        albumId = albumId,
                        artistBiography = artistBiography,
                        artistPublicRating = artistPublicRating,
                    )
                    // Bottom scrim → coverScheme.bgMid so title meets ArtBackdrop.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.55f to Color.Transparent,
                                        1.0f to colors.coverScheme.bgMid,
                                    ),
                                ),
                            ),
                    )
                    Column(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = spacingXL(), vertical = spacingL()),
                    ) {
                        FittingText(
                            text = title ?: "",
                            color = Color.White,
                            fontSize = textHeadingL(),
                            minFontSize = textMicro(),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (!artist.isNullOrBlank()) {
                            FittingText(
                                text = artist ?: "",
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = textBodyM(),
                                minFontSize = textMicro(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = spacingXS())
                                    .clickable(onClick = onArtistClick)
                                    .testTag("now_playing_artist"),
                            )
                        }
                        val playerChrome = LocalPlayerChromePrefs.current
                        if (playerChrome.showReactionsAndRating) {
                            val starAccent =
                                com.lucasdss.ftpmusic.app.ui.art.PlayerCoverScheme.accentOrFallback(
                                    colors.vibrant,
                                    colors.coverScheme.bgTop,
                                    fallback = MaterialTheme.colorScheme.primary,
                                )
                            InteractiveStarRating(
                                rating = trackRating,
                                onRate = onRate,
                                modifier = Modifier.padding(top = spacingS()),
                                filledTint = starAccent,
                                emptyTint = com.lucasdss.ftpmusic.app.ui.art.CoverScheme.DEFAULT_SECONDARY,
                            )
                        }
                    }
                }

            // Transparent weighted region — ancestor ArtBackdrop paints the field.
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = 1f - (queueFraction?.floatValue?.coerceIn(0f, 1f) ?: 0f)
                    }
                    .testTag("now_playing_below_art_wash"),
            ) {
            NowPlayingActionBar(
                isStarred = isStarred,
                isDisliked = isDisliked,
                isDownloaded = isCurrentTrackDownloaded,
                onToggleLike = onToggleLike,
                onToggleDislike = onToggleDislike,
                onDislikeArtist = onDislikeArtist,
                isRadio = state.mediaType == "radio" ||
                    (state.trackId?.let { AutoBrowseIds.isRadioMediaId(it) } == true),
                onShowLyrics = onShowLyrics,
                onDownload = onDownload,
                partyAvailable = partyAvailable,
                partyActive = partyActive,
                partyStarting = partyStarting,
                partyListeningMode = partyListeningMode,
                onStartParty = onStartParty,
                onOpenPartyInvite = onOpenPartyInvite,
                partySuggestionCount = partySuggestionCount,
                onOpenPartySuggestions = onOpenPartySuggestions,
            )
            // Seek bar: only for tracks with known duration (skip live/radio)
            if (duration > 0) {
                val seekStyle = LocalPlayerChromePrefs.current.seekStyle
                val accent = com.lucasdss.ftpmusic.app.ui.art.PlayerCoverScheme.accentOrFallback(
                    colors.vibrant,
                    colors.coverScheme.bgTop,
                    fallback = MaterialTheme.colorScheme.primary,
                )
                PlayerSeekBar(
                    style = seekStyle,
                    waveformBars = waveformBars,
                    position = position,
                    duration = duration,
                    onSeek = onSeek,
                    modifier = Modifier.padding(horizontal = spacing2XL()),
                    accent = accent,
                    playedEnd = MaterialTheme.colorScheme.secondary,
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
                        tint = if (shuffleModeEnabled) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.4f),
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
                                listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary),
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
                        tint = if (repeatMode > 0) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.4f),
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
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                        ),
                    )
                }
            }
            } // below-art wash
            } // distribute Column
        } // BoxWithConstraints
    }
}

private fun Modifier.dragQueueFraction(
    fraction: MutableFloatState,
    heightPx: Float,
    onDragStart: () -> Unit,
    onEnd: (Float) -> Unit,
    onCancel: () -> Unit,
): Modifier = pointerInput(heightPx, fraction) {
    val tracker = VelocityTracker()
    detectVerticalDragGestures(
        onDragStart = {
            tracker.resetTracking()
            onDragStart()
        },
        onVerticalDrag = { change, dragAmount ->
            tracker.addPosition(change.uptimeMillis, change.position)
            val height = heightPx.coerceAtLeast(1f)
            fraction.floatValue =
                (fraction.floatValue - dragAmount / height).coerceIn(0f, 1f)
        },
        onDragEnd = {
            val velocityY = tracker.calculateVelocity().y
            tracker.resetTracking()
            onEnd(velocityY)
        },
        onDragCancel = {
            tracker.resetTracking()
            onCancel()
        },
    )
}

/** One queued track chosen from the long-press menu, not the track that is playing. */
private data class QueueRowShare(
    val trackId: String,
    val title: String,
    val artist: String?,
)

/** Pixel width and state for a row swipe, so confirm can ignore a short flick. */
private class QueueDismissMeasure {
    var state: SwipeToDismissBoxState? = null
    var widthPx: Int = 0
}

/** Gesture memory for one queue-sheet drag. Survives recomposition of the sheet. */
private class QueueSheetGesture {
    var dragged: Boolean = false
    var totalX: Float = 0f
    var totalY: Float = 0f
    var verticalLock: Boolean? = null
    var swipeOwner: Any? = null

    fun endGesture() {
        dragged = false
        totalX = 0f
        totalY = 0f
        verticalLock = null
    }
}

private fun queueSheetNestedScroll(
    selectionMode: Boolean,
    fraction: MutableFloatState,
    listState: LazyListState,
    heightPx: Float,
    touchSlop: Float,
    gesture: QueueSheetGesture,
    onSettle: (Float) -> Unit,
): NestedScrollConnection {
    fun listAtTop(): Boolean =
        listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0

    fun consumeY(deltaY: Float): Offset {
        if (!queueListMovesSheet(selectionMode, fraction.floatValue, listAtTop(), deltaY)) {
            return Offset.Zero
        }
        val height = heightPx.coerceAtLeast(1f)
        val current = fraction.floatValue
        val next = (current - deltaY / height).coerceIn(0f, 1f)
        val consumedY = (current - next) * height
        if (consumedY == 0f) return Offset.Zero
        fraction.floatValue = next
        gesture.dragged = true
        return Offset(0f, consumedY)
    }

    return object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            if (gesture.swipeOwner != null) return Offset.Zero
            if (gesture.verticalLock == null) {
                gesture.totalX += available.x
                gesture.totalY += available.y
                val decision = shouldClaimVerticalDismiss(
                    Offset(gesture.totalX, gesture.totalY),
                    touchSlop,
                )
                if (decision == null) return Offset.Zero
                gesture.verticalLock = decision
            }
            if (gesture.verticalLock != true) return Offset.Zero
            return consumeY(available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            val owns = gesture.verticalLock != false &&
                gesture.swipeOwner == null &&
                (
                    gesture.dragged || queueListMovesSheet(
                        selectionMode,
                        fraction.floatValue,
                        listAtTop(),
                        available.y,
                    )
                )
            gesture.endGesture()
            if (!owns) return Velocity.Zero
            onSettle(available.y)
            return available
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
    hidePeek: Boolean = false,
    queueOffset: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    queueFraction: androidx.compose.runtime.MutableFloatState,
    animateQueueTo: suspend (Float) -> Unit,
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
    onDownloadTrack: (String) -> Unit = {},
    onSaveTrackIdToPlaylist: (String) -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    onOpenAlbum: (String) -> Unit = {},
    onShareRow: (trackId: String, title: String, artist: String?) -> Unit = { _, _, _ -> },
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
        // Queue peek. Hidden for the whole lyrics transition so Up Next
        // cannot sit on the lyrics screen. The sheet still covers it when open.
        if (!hidePeek) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .testTag("queue_peek_strip")
                    .clickable {
                        queueScope.launch {
                            onShowQueueChange(true)
                            animateQueueTo(1f)
                        }
                    }
                    .dragQueueFraction(
                        fraction = queueFraction,
                        heightPx = queueSheetHeightPx,
                        onDragStart = {
                            queueScope.launch { queueOffset.stop() }
                            onShowQueueChange(true)
                        },
                        onEnd = { velocityY ->
                            queueScope.launch {
                                val target = queueSheetSettle(queueFraction.floatValue, velocityY)
                                animateQueueTo(target)
                                if (target == 0f) onShowQueueChange(false)
                            }
                        },
                        onCancel = {
                            queueScope.launch {
                                animateQueueTo(0f)
                                onShowQueueChange(false)
                            }
                        },
                    ),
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
                    val hasNext = nextTrackTitle != null
                    val peekLabel = if (hasNext) {
                        val nextTrack = nextTracks.firstOrNull { it.queueIndex == trackIndex + 1 }
                        val nextIsPriority = nextTrack?.isPriority == true
                        if (nextIsPriority) {
                            stringResource(R.string.player_queue_next)
                        } else {
                            stringResource(R.string.player_up_next)
                        }
                    } else {
                        stringResource(R.string.player_end_of_queue)
                    }
                    // YT Music–style centered queue bar (not left label / right track).
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            peekLabel,
                            color = LocalFtpColors.current.navUnselected,
                            fontSize = textMicro(),
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                        )
                        if (hasNext) {
                            Spacer(Modifier.width(spacingS()))
                            Text(
                                buildAnnotatedString {
                                    append(nextTrackTitle ?: "")
                                    if (!nextTrackArtist.isNullOrEmpty()) {
                                        append(" (")
                                        withStyle(SpanStyle(color = LocalFtpColors.current.navUnselected)) {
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
                                softWrap = false,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(spacingXS()))
                            Icon(
                                Icons.Default.KeyboardArrowUp,
                                "Expand queue",
                                tint = LocalFtpColors.current.navUnselected,
                                modifier = Modifier.size(adp(18f)),
                            )
                        }
                    }
                    val peekSource = contextSource?.takeIf { it.isNotBlank() }
                    if (peekSource != null) {
                        Spacer(Modifier.height(spacingXS()))
                        // Display-only under the bar (YT Music PLAYING FROM eyebrow).
                        // Keep the whole strip one hit target so nested clicks cannot
                        // steal open-queue taps from queue_peek_strip.
                        Text(
                            text = stringResource(R.string.player_playing_from, peekSource),
                            color = LocalFtpColors.current.navUnselected,
                            fontSize = textMicro(),
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("queue_peek_source"),
                        )
                    }
                }
            }
        }

        // ── Queue sheet — translates with the finger (fraction 0..1), springs
        // to an anchor on release. Composed only while open/opening so the
        // queue rows' art is not loaded while closed. ──
        if (showQueue) {
            val sheetGesture = remember { QueueSheetGesture() }
            val rowDismissEnabled by remember {
                derivedStateOf { queueFraction.floatValue >= 0.999f }
            }
            val touchSlop = LocalViewConfiguration.current.touchSlop
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxSize()
                    .offset {
                        val f = queueFraction.floatValue.coerceIn(0f, 1f)
                        IntOffset(0, ((1f - f) * queueSheetHeightPx).roundToInt())
                    },
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .testTag("queue_sheet")
                        .background(LocalFtpColors.current.surfaceElevated)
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
                            animateQueueTo(0f)
                            onShowQueueChange(false)
                        }
                    }
                    val headerDrag = if (selectionMode) {
                        Modifier
                    } else {
                        Modifier.dragQueueFraction(
                            fraction = queueFraction,
                            heightPx = queueSheetHeightPx,
                            onDragStart = { queueScope.launch { queueOffset.stop() } },
                            onEnd = { velocityY ->
                                queueScope.launch {
                                    val target = queueSheetSettle(queueFraction.floatValue, velocityY)
                                    animateQueueTo(target)
                                    if (target == 0f) onShowQueueChange(false)
                                }
                            },
                            onCancel = {
                                queueScope.launch { animateQueueTo(1f) }
                            },
                        )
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
                            .then(headerDrag)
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
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .nestedScroll(
                                queueSheetNestedScroll(
                                    selectionMode = selectionMode,
                                    fraction = queueFraction,
                                    listState = queueListState,
                                    heightPx = queueSheetHeightPx,
                                    touchSlop = touchSlop,
                                    gesture = sheetGesture,
                                    onSettle = { velocityY ->
                                        queueScope.launch {
                                            val target = queueSheetSettle(
                                                queueFraction.floatValue,
                                                velocityY,
                                            )
                                            animateQueueTo(target)
                                            if (target == 0f) onShowQueueChange(false)
                                        }
                                    },
                                ),
                            )
                            .testTag("queue_scroll"),
                    ) {
                        // Cast flatten notice
                        item(key = "cast-notice") {
                            if (isCasting) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = spacingXL(), vertical = spacingS())
                                        .clip(RoundedCornerShape(cornerM()))
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.07f))
                                        .border(
                                            1.dp,
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                                            RoundedCornerShape(cornerM()),
                                        )
                                        .padding(horizontal = spacingM(), vertical = spacingS())
                                        .testTag("queue_cast_flatten_notice"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.CastConnected,
                                        null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(adp(11f)),
                                    )
                                    Spacer(Modifier.width(spacingS()))
                                    FittingText(
                                        text = stringResource(R.string.player_cast_flatten_notice),
                                        color = MaterialTheme.colorScheme.primary,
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
                                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), RoundedCornerShape(cornerM()))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.05f)),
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
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = textMicro(),
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp,
                                    )
                                }
                                Spacer(
                                    Modifier.height(adp(1f)).fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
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
                                                tint = LocalFtpColors.current.navUnselected,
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
                                            color = LocalFtpColors.current.navUnselected,
                                            fontSize = textLabelM(),
                                            minFontSize = textMicro(),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    if (duration > 0) {
                                        Text(
                                            formatPlayerBarTime(duration),
                                            color = LocalFtpColors.current.navUnselected,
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
                                        tint = LocalFtpColors.current.navUnselected,
                                        modifier = Modifier.size(adp(12f)),
                                    )
                                    Spacer(Modifier.width(spacingXS()))
                                    FittingText(
                                        text = "Playing from: $contextSource",
                                        color = LocalFtpColors.current.navUnselected,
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
                                    color = LocalFtpColors.current.navUnselected,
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
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f))
                                            .padding(horizontal = spacingS(), vertical = adp(3f)),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Default.Wifi,
                                            null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(adp(10f)),
                                        )
                                        Spacer(Modifier.width(spacingXS()))
                                        Text(
                                            stringResource(R.string.player_synced),
                                            color = MaterialTheme.colorScheme.primary,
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
                                        color = LocalFtpColors.current.navUnselected,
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
                                            color = LocalFtpColors.current.navUnselected,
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
                                    if (partyActive) {
                                            val partyAccent = partyModeAccent(partyListeningMode)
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
                                    }
                                }
                                Spacer(Modifier.width(spacingS()))
                                Text(
                                    stringResource(R.string.player_tracks_count, queueSize),
                                    color = LocalFtpColors.current.navUnselected,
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
                                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f),
                                            RoundedCornerShape(cornerM()),
                                        )
                                        .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.06f)),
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
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(adp(14f)),
                                        )
                                        Spacer(Modifier.width(spacingS()))
                                        Text(
                                            stringResource(R.string.player_queue_section, priorityTracks.size),
                                            color = MaterialTheme.colorScheme.secondary,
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
                                            .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f)),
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
                                        pinnedTrackIds = pinnedTrackIds,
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
                                        onDownloadTrack = onDownloadTrack,
                                        onSaveTrackIdToPlaylist = onSaveTrackIdToPlaylist,
                                        onOpenArtist = onOpenArtist,
                                        onOpenAlbum = onOpenAlbum,
                                        onShareRow = onShareRow,
                                        dismissEnabled = rowDismissEnabled,
                                        swipeGate = sheetGesture,
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.longPressDraggableHandle(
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
                                        tint = LocalFtpColors.current.navUnselected,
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
                                        color = LocalFtpColors.current.navUnselected,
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
                                        pinnedTrackIds = pinnedTrackIds,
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
                                        onDownloadTrack = onDownloadTrack,
                                        onSaveTrackIdToPlaylist = onSaveTrackIdToPlaylist,
                                        onOpenArtist = onOpenArtist,
                                        onOpenAlbum = onOpenAlbum,
                                        onShareRow = onShareRow,
                                        dismissEnabled = rowDismissEnabled,
                                        swipeGate = sheetGesture,
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.longPressDraggableHandle(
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
                            val autoplayAccent = MaterialTheme.colorScheme.primary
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
                                            color = MaterialTheme.colorScheme.primary,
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
                                            checkedThumbColor = LocalFtpColors.current.foreground,
                                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                                            uncheckedThumbColor = LocalFtpColors.current.navUnselected,
                                            uncheckedTrackColor = LocalFtpColors.current.dimmed,
                                            disabledCheckedThumbColor = LocalFtpColors.current.foreground.copy(alpha = 0.5f),
                                            disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                            disabledUncheckedThumbColor = LocalFtpColors.current.navUnselected.copy(alpha = 0.5f),
                                            disabledUncheckedTrackColor = LocalFtpColors.current.dimmed.copy(alpha = 0.5f),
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
                                        pinnedTrackIds = pinnedTrackIds,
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
                                        onDownloadTrack = onDownloadTrack,
                                        onSaveTrackIdToPlaylist = onSaveTrackIdToPlaylist,
                                        onOpenArtist = onOpenArtist,
                                        onOpenAlbum = onOpenAlbum,
                                        onShareRow = onShareRow,
                                        dismissEnabled = rowDismissEnabled,
                                        swipeGate = sheetGesture,
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.longPressDraggableHandle(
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
                                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.22f),
                                            RoundedCornerShape(cornerM()),
                                        )
                                        .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.06f))
                                        .padding(horizontal = spacingM(), vertical = spacingXS()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(adp(14f)),
                                    )
                                    Spacer(Modifier.width(spacingS()))
                                    Text(
                                        stringResource(
                                            R.string.player_queued_later_section,
                                            lateTracks.size,
                                        ),
                                        color = MaterialTheme.colorScheme.secondary,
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
                                        pinnedTrackIds = pinnedTrackIds,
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
                                        onDownloadTrack = onDownloadTrack,
                                        onSaveTrackIdToPlaylist = onSaveTrackIdToPlaylist,
                                        onOpenArtist = onOpenArtist,
                                        onOpenAlbum = onOpenAlbum,
                                        onShareRow = onShareRow,
                                        dismissEnabled = rowDismissEnabled,
                                        swipeGate = sheetGesture,
                                        dragHandleModifier = if (selectionMode) {
                                            Modifier
                                        } else {
                                            Modifier.longPressDraggableHandle(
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
                                    color = LocalFtpColors.current.navUnselected,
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
                                        color = LocalFtpColors.current.navUnselected,
                                        fontSize = textBodyM(),
                                    )
                                    Spacer(Modifier.height(spacingXS()))
                                    Text(
                                        stringResource(R.string.player_queue_empty_hint),
                                        color = LocalFtpColors.current.dimmed,
                                        fontSize = textLabelM(),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    )
                                }
                            }
                        }
                        item(key = "footer-spacer") { Spacer(Modifier.height(spacingS())) }
                    }
                    if (!selectionMode) {
                        QueueActionsBar(
                            shuffleOn = shuffleModeEnabled,
                            sleepTimerEndMs = sleepTimerEndMs,
                            saveEnabled = trackId != null ||
                                nextTracks.any { !it.trackId.isNullOrBlank() },
                            onShuffle = onShuffleToggle,
                            onSleep = onSleepTimer,
                            onSave = { showSaveDialog = true },
                        )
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
    visibility: MutableTransitionState<Boolean>,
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
        visibleState = visibility,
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
                    .background(Color(0xFF0A0A12).copy(alpha = 0.97f))
                    .navigationBarsPadding(),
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
                        Icon(Icons.Filled.Mic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(adp(15f)))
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
    /** User pin for this track. Auto-cache alone stays false. */
    val isCurrentTrackDownloaded: Boolean = false,
    val artistId: String? = null,
    val albumId: String? = null,
    val artistBiography: String? = null,
    val artistPublicRating: Double? = null,
    val artistPublicRatingVotes: Int? = null,
    /** 0-5 user rating for the current track. */
    val trackRating: Int = 0,
    val nextTrackTitle: String? = null,
    val nextTrackArtist: String? = null,
    val trackIndex: Int = 0,
    val queueSize: Int = 0,
    val isOffline: Boolean = false,
    val isQueueSynced: Boolean = true,
    val downloadedTrackIds: Set<String> = emptySet(),
    val pinnedTrackIds: Set<String> = emptySet(),
    val nextTracks: List<com.lucasdss.ftpmusic.app.playback.UpcomingTrack> = emptyList(),
    val expanded: Boolean = false,
    val colors: PlayerBarColors = PlayerBarColors(),
    val trackId: String? = null,
    /** "radio" hides like/dislike. Session commands already reject radio. */
    val mediaType: String = "music",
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

/** Bottom pad so seek/transport clear the overlaid queue peek (handle + up-next + source). */
@Composable
private fun nowPlayingQueuePeekClearance(): Dp = adp(116f)

/**
 * Spotify-style album art pager: 1:1 finger follow, fling/distance snap via
 * [HorizontalPager], settle onto the neighbor page. No resting edge peeks.
 * Skip fires once when [PagerState.settledPage] moves while playback is held
 * still (user swipe). Host track changes snap via [PagerState.scrollToPage]
 * and never invent an opposing skip from settle lag.
 */
@Composable
private fun SwipeableAlbumArt(
    coverArtUrl: String?,
    isCasting: Boolean,
    canSwipe: Boolean,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    queueOpen: Boolean = false,
    modifier: Modifier = Modifier,
    artSize: Dp = nowPlayingArtSize(
        maxWidth = LocalConfiguration.current.screenWidthDp.dp,
        maxHeight = LocalConfiguration.current.screenWidthDp.dp,
        sideInset = 0.dp,
    ),
    tracks: List<com.lucasdss.ftpmusic.app.playback.UpcomingTrack> = emptyList(),
) {
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val artPx = with(density) { artSize.roundToPx().coerceAtLeast(1) }

    val pages = remember(tracks, coverArtUrl) {
        if (tracks.size > 1) {
            tracks
        } else {
            listOf(
                com.lucasdss.ftpmusic.app.playback.UpcomingTrack(
                    title = "",
                    coverArtUrl = coverArtUrl,
                    isCurrent = true,
                ),
            )
        }
    }
    val playbackPage = pages.indexOfFirst { it.isCurrent }.let { if (it >= 0) it else 0 }
    val playbackPageState = rememberUpdatedState(playbackPage)
    val pagerScrollEnabled = canSwipe && pages.size > 1 && !queueOpen
    val canSwipeState = rememberUpdatedState(pagerScrollEnabled)
    val onNextState = rememberUpdatedState(onNext)
    val onPrevState = rememberUpdatedState(onPrev)
    val pagerState = rememberPagerState(
        initialPage = playbackPage,
        pageCount = { pages.size },
    )
    // Suppress settled→skip while snapping after a host track change.
    var ignoreSettled by remember { mutableStateOf(false) }
    // Distinguishes user settle (settled moved) from host catch-up (playback moved).
    var lastSeenPlaybackPage by remember { mutableIntStateOf(playbackPage) }

    // External track change (skip buttons, sticky multi-hop, track end) → snap pager.
    LaunchedEffect(playbackPage, pages.size) {
        if (pagerState.settledPage == playbackPage && !pagerState.isScrollInProgress) {
            lastSeenPlaybackPage = playbackPage
            return@LaunchedEffect
        }
        ignoreSettled = true
        try {
            pagerState.scrollToPage(playbackPage)
            snapshotFlow { pagerState.settledPage to pagerState.isScrollInProgress }
                .first { (settled, scrolling) -> settled == playbackPage && !scrolling }
        } finally {
            lastSeenPlaybackPage = playbackPage
            ignoreSettled = false
        }
    }

    // Settled moved while playback held still → user swipe → one skip.
    // Playback moved (button / sticky / track end) → sync only; never invent a skip.
    LaunchedEffect(pagerState) {
        snapshotFlow {
            Triple(pagerState.settledPage, playbackPageState.value, ignoreSettled)
        }
            .distinctUntilChanged()
            .collect { (settled, playback, ignore) ->
                if (!canSwipeState.value || ignore) return@collect
                if (settled == playback) {
                    lastSeenPlaybackPage = playback
                    return@collect
                }
                val playbackChanged = playback != lastSeenPlaybackPage
                lastSeenPlaybackPage = playback
                if (playbackChanged) return@collect
                if (settled > playback) onNextState.value() else onPrevState.value()
            }
    }

    HorizontalPager(
        state = pagerState,
        modifier = modifier
            .size(artSize)
            .testTag("now_playing_art_pager"),
        userScrollEnabled = pagerScrollEnabled,
        beyondViewportPageCount = 1,
    ) { page ->
        val url = pages.getOrNull(page)?.coverArtUrl ?: if (page == playbackPage) coverArtUrl else null
        val painter = rememberAsyncImagePainter(
            ImageRequest.Builder(context).data(url).size(artPx).build(),
        )
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (isCasting) {
                        Modifier.shadow(
                            elevation = 20.dp,
                            shape = RoundedCornerShape(0.dp),
                            ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                            spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                        )
                    } else {
                        Modifier
                    },
                )
                .background(Color(0xFF1E1E1E)),
        ) {
            if (url != null) {
                androidx.compose.foundation.Image(
                    painter = painter,
                    contentDescription = if (page == playbackPage) "Cover" else null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
                        .background(MaterialTheme.colorScheme.primary),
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
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

/** Idle / active chrome for Now Playing reaction circles. */
@VisibleForTesting
internal object NpReactionChrome {
    val idleFill: Color = Color.White.copy(alpha = 0.08f)
    val idleBorder: Color = Color.White.copy(alpha = 0.50f)
    val idleIcon: Color = Color.White.copy(alpha = 0.90f)
    fun activeFill(activeColor: Color): Color = activeColor.copy(alpha = 0.18f)
    fun activeBorder(activeColor: Color): Color = activeColor.copy(alpha = 0.70f)
}

/**
 * Wash row under the cover: Like, Dislike, Party, Lyrics, Download.
 * Does not read playback position.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NowPlayingActionBar(
    isStarred: Boolean,
    isDisliked: Boolean,
    isDownloaded: Boolean,
    onToggleLike: () -> Unit,
    onToggleDislike: () -> Unit,
    onDislikeArtist: () -> Unit,
    isRadio: Boolean = false,
    onShowLyrics: () -> Unit,
    onDownload: () -> Unit,
    partyAvailable: Boolean,
    partyActive: Boolean,
    partyStarting: Boolean,
    partyListeningMode: PartyListeningMode,
    onStartParty: () -> Unit,
    onOpenPartyInvite: () -> Unit,
    partySuggestionCount: Int,
    onOpenPartySuggestions: () -> Unit,
) {
    val chrome = LocalPlayerChromePrefs.current
    val dislikeArtistLabel = stringResource(R.string.player_dislike_artist)
    val likeDescription = stringResource(if (isStarred) R.string.player_unlike else R.string.player_like)
    val dislikeDescription = stringResource(
        if (isDisliked) R.string.player_remove_dislike else R.string.player_dislike,
    )
    val downloadDescription = stringResource(
        if (isDownloaded) R.string.player_downloaded else R.string.player_download,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingS(), vertical = spacingXS()),
        horizontalArrangement = Arrangement.spacedBy(spacingXS(), Alignment.CenterHorizontally),
        verticalAlignment = Alignment.Top,
    ) {
        if (chrome.showReactionsAndRating && !isRadio) {
            NpNamedAction(
                icon = Icons.Filled.ThumbUp,
                label = stringResource(R.string.player_like),
                spoken = likeDescription,
                tint = if (isStarred) MaterialTheme.colorScheme.primary else NpReactionChrome.idleIcon,
                tag = "now_playing_like",
                onClick = onToggleLike,
            )
            NpNamedAction(
                icon = Icons.Filled.ThumbDown,
                label = stringResource(R.string.player_dislike),
                spoken = dislikeDescription,
                tint = if (isDisliked) DestructiveRed else NpReactionChrome.idleIcon,
                tag = "now_playing_dislike",
                onClick = onToggleDislike,
                onLongClick = onDislikeArtist,
                longClickLabel = dislikeArtistLabel,
            )
        }
        if (partyAvailable || partyActive || partyStarting) {
            NowPlayingPartySlot(
                partyActive = partyActive,
                partyStarting = partyStarting,
                partyListeningMode = partyListeningMode,
                partySuggestionCount = partySuggestionCount,
                onStartParty = onStartParty,
                onOpenPartyInvite = onOpenPartyInvite,
                onOpenPartySuggestions = onOpenPartySuggestions,
            )
        }
        if (chrome.showLyricsChip) {
            NpNamedAction(
                icon = Icons.Filled.Mic,
                label = stringResource(R.string.player_lyrics),
                spoken = stringResource(R.string.player_lyrics),
                tint = NpReactionChrome.idleIcon,
                tag = "now_playing_lyrics",
                onClick = onShowLyrics,
            )
        }
        NpNamedAction(
            icon = Icons.Filled.Download,
            label = stringResource(
                if (isDownloaded) R.string.player_downloaded else R.string.player_download,
            ),
            spoken = downloadDescription,
            tint = if (isDownloaded) MaterialTheme.colorScheme.primary else NpReactionChrome.idleIcon,
            tag = "now_playing_download",
            onClick = { if (!isDownloaded) onDownload() },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.NpNamedAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    spoken: String,
    tint: Color,
    tag: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
) {
    val gesture = if (onLongClick != null) {
            Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick,
            onLongClickLabel = longClickLabel,
            role = Role.Button,
            hapticFeedbackEnabled = false,
        )
    } else {
        Modifier.clickable(onClick = onClick, role = Role.Button)
    }
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = adp(48f))
            .then(gesture)
            .semantics { contentDescription = spoken }
            .testTag(tag)
            .padding(vertical = spacingXS()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSmall()),
        )
        Text(
            label,
            color = tint,
            fontSize = textLabelS(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.NowPlayingPartySlot(
    partyActive: Boolean,
    partyStarting: Boolean,
    partyListeningMode: PartyListeningMode,
    partySuggestionCount: Int,
    onStartParty: () -> Unit,
    onOpenPartyInvite: () -> Unit,
    onOpenPartySuggestions: () -> Unit,
) {
    val partyAccent = if (partyActive) {
        partyModeAccent(partyListeningMode)
    } else {
        NpReactionChrome.idleIcon
    }
    val spoken = if (partyActive) {
        stringResource(PartyModeChrome.modeLabelRes(partyListeningMode))
    } else {
        stringResource(R.string.player_party_start)
    }
    Box(Modifier.weight(1f)) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = adp(48f))
                .combinedClickable(
                    enabled = !partyStarting,
                    onClick = {
                        when {
                            partyActive -> onOpenPartyInvite()
                            else -> onStartParty()
                        }
                    },
                    onLongClick = {
                        if (partyActive) onOpenPartySuggestions()
                    },
                    role = Role.Button,
                )
                .semantics { contentDescription = spoken }
                .testTag(if (partyActive) "party_np_invite" else "party_np_start")
                .padding(vertical = spacingXS()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (partyStarting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(iconSmall()),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.secondary,
                )
            } else {
                Icon(
                    if (partyActive) {
                        PartyModeChrome.icon(partyListeningMode)
                    } else {
                        Icons.Default.Groups
                    },
                    contentDescription = null,
                    tint = partyAccent,
                    modifier = Modifier.size(iconSmall()),
                )
            }
            Text(
                stringResource(R.string.player_party_name),
                color = partyAccent,
                fontSize = textLabelS(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
        if (partyActive && partySuggestionCount > 0) {
            Badge(
                containerColor = partyAccent,
                contentColor = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(x = iconSmall() / 2, y = spacingXS())
                    .testTag("party_np_suggestion_badge"),
            ) {
                Text(
                    if (partySuggestionCount > 9) "9+" else partySuggestionCount.toString(),
                    fontSize = 10.sp,
                )
            }
        }
    }
}

@VisibleForTesting
internal fun queueRowKey(track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack): Any = when {
    track.entryId > 0 -> track.entryId
    track.trackId != null -> "id-${track.trackId}"
    else -> "qi-${track.queueIndex}-${track.title}"
}

/** Idle (non-drag) fill for queue rows — opaque so swipe-delete red cannot bleed. */
@Composable
@ReadOnlyComposable
internal fun queueTrackRowIdleBackground(): Color = LocalFtpColors.current.surfaceElevated

/** @deprecated Classic-only; prefer [queueTrackRowIdleBackground] in composables. */
@VisibleForTesting
internal val QueueTrackRowIdleBackground = SurfaceElevated

/** Fixed queue actions. The list scrolls above this row. */
@Composable
private fun QueueActionsBar(
    shuffleOn: Boolean,
    sleepTimerEndMs: Long,
    saveEnabled: Boolean,
    onShuffle: () -> Unit,
    onSleep: () -> Unit,
    onSave: () -> Unit,
) {
    val showSleep = LocalPlayerChromePrefs.current.showSleepTimer
    Column(Modifier.fillMaxWidth().testTag("queue_actions_bar")) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(adp(1f))
                .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f)),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingS(), vertical = spacingXS()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QueueActionCell(
                icon = Icons.Default.Shuffle,
                label = stringResource(R.string.player_shuffle),
                spoken = stringResource(R.string.player_shuffle),
                active = shuffleOn,
                tag = "queue_sheet_shuffle",
                onClick = onShuffle,
            )
            if (showSleep) {
                QueueSleepAction(endMs = sleepTimerEndMs, onClick = onSleep)
            }
            QueueActionCell(
                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                label = stringResource(R.string.player_save_queue),
                spoken = stringResource(R.string.player_save_queue),
                active = false,
                enabled = saveEnabled,
                tag = "queue_sheet_save",
                onClick = onSave,
            )
        }
    }
}

@Composable
private fun RowScope.QueueSleepAction(endMs: Long, onClick: () -> Unit) {
    val remainingSec by produceSleepCountdown(endMs)
    val sleepActive = endMs > 0L && remainingSec > 0L
    val countdown = formatPlayerBarTime(remainingSec * 1000)
    QueueActionCell(
        icon = Icons.Default.Timer,
        label = if (sleepActive) countdown else stringResource(R.string.player_sleep_timer),
        spoken = if (sleepActive) {
            stringResource(R.string.player_sleep_timer_remaining, countdown)
        } else {
            stringResource(R.string.player_sleep_timer)
        },
        active = sleepActive,
        tag = "queue_sheet_sleep",
        onClick = onClick,
    )
}

@Composable
private fun RowScope.QueueActionCell(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    spoken: String,
    active: Boolean,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> LocalFtpColors.current.navUnselected.copy(alpha = 0.38f)
        active -> MaterialTheme.colorScheme.primary
        else -> LocalFtpColors.current.navUnselected
    }
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = adp(48f))
            .clip(RoundedCornerShape(cornerM()))
            .then(
                if (spoken != label) {
                    Modifier.semantics { contentDescription = spoken }
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onClick, role = Role.Button)
            .testTag(tag)
            .padding(horizontal = spacingXS(), vertical = spacingXS()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(adp(22f)),
        )
        Text(
            label,
            color = tint,
            fontSize = textLabelS(),
            fontWeight = FontWeight.Medium,
            fontFamily = interFontFamily(),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = if (spoken == label) Modifier else Modifier.clearAndSetSemantics { },
        )
    }
}

/** Upcoming row. The handle stays outside the swipe. The body swipes and long-presses. */
@Composable
private fun QueueDismissTrackRow(
    track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack,
    isPlaying: Boolean,
    isDragging: Boolean,
    downloadedTrackIds: Set<String>,
    pinnedTrackIds: Set<String> = emptySet(),
    onPlayQueueItem: (Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    dismissEnabled: Boolean = true,
    swipeGate: QueueSheetGesture? = null,
    dragHandleModifier: Modifier = Modifier,
    queuedByLabel: String? = null,
    onDownloadTrack: (String) -> Unit = {},
    onSaveTrackIdToPlaylist: (String) -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    onOpenAlbum: (String) -> Unit = {},
    onShareRow: (trackId: String, title: String, artist: String?) -> Unit = { _, _, _ -> },
) {
    QueueTrackRow(
        index = track.queueIndex,
        track = track,
        isPlaying = isPlaying,
        onPlayQueueItem = onPlayQueueItem,
        onRemoveFromQueue = onRemoveFromQueue,
        downloadedTrackIds = downloadedTrackIds,
        pinnedTrackIds = pinnedTrackIds,
        isDragging = isDragging,
        selectionMode = selectionMode,
        selected = selected,
        onToggleSelect = onToggleSelect,
        dragHandleModifier = dragHandleModifier,
        queuedByLabel = queuedByLabel,
        swipeEnabled = dismissEnabled && !selectionMode,
        swipeGate = swipeGate,
        onDownloadTrack = onDownloadTrack,
        onSaveTrackIdToPlaylist = onSaveTrackIdToPlaylist,
        onOpenArtist = onOpenArtist,
        onOpenAlbum = onOpenAlbum,
        onShareRow = onShareRow,
    )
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
    pinnedTrackIds: Set<String> = emptySet(),
    dimmed: Boolean = false,
    isDragging: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    dragHandleModifier: Modifier = Modifier,
    queuedByLabel: String? = null,
    swipeEnabled: Boolean = false,
    swipeGate: QueueSheetGesture? = null,
    onDownloadTrack: (String) -> Unit = {},
    onSaveTrackIdToPlaylist: (String) -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    onOpenAlbum: (String) -> Unit = {},
    onShareRow: (trackId: String, title: String, artist: String?) -> Unit = { _, _, _ -> },
) {
    val rowBg = when {
        selected -> MaterialTheme.colorScheme.surfaceVariant
        isDragging -> MaterialTheme.colorScheme.surfaceVariant
        else -> queueTrackRowIdleBackground()
    }
    Row(
        Modifier.fillMaxWidth()
            .background(rowBg)
            .testTag("queue_track_row")
            .padding(vertical = adp(6f), horizontal = spacingS()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var menuOpen by remember { mutableStateOf(false) }
        val bodyGesture = Modifier.pointerInput(selectionMode, selected) {
            detectTapGestures(
                onLongPress = { if (!selectionMode) menuOpen = true },
                onTap = { if (selectionMode) onToggleSelect() },
            )
        }
        if (swipeEnabled) {
            QueueTrackSwipe(
                track = track,
                enabled = true,
                swipeGate = swipeGate,
                restingColor = rowBg,
                onPlay = { onPlayQueueItem(index) },
                onRemove = { onRemoveFromQueue(index) },
                modifier = Modifier.weight(1f),
            ) {
                QueueTrackBody(
                    track = track,
                    isPlaying = isPlaying,
                    dimmed = dimmed,
                    index = index,
                    queuedByLabel = queuedByLabel,
                    downloadedTrackIds = downloadedTrackIds,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(rowBg)
                        .then(bodyGesture),
                )
            }
        } else {
            QueueTrackBody(
                track = track,
                isPlaying = isPlaying,
                dimmed = dimmed,
                index = index,
                queuedByLabel = queuedByLabel,
                downloadedTrackIds = downloadedTrackIds,
                modifier = Modifier.weight(1f).then(bodyGesture),
            )
        }
        QueueTrackActionsMenu(
            expanded = menuOpen && !selectionMode,
            track = track,
            downloaded = track.trackId != null && track.trackId in pinnedTrackIds,
            onDismiss = { menuOpen = false },
            onPlay = {
                menuOpen = false
                onPlayQueueItem(index)
            },
            onDownload = {
                menuOpen = false
                track.trackId?.let(onDownloadTrack)
            },
            onAddToPlaylist = {
                menuOpen = false
                track.trackId?.let(onSaveTrackIdToPlaylist)
            },
            onArtist = {
                menuOpen = false
                track.artistId?.let(onOpenArtist)
            },
            onAlbum = {
                menuOpen = false
                track.albumId?.let(onOpenAlbum)
            },
            onShare = {
                menuOpen = false
                val id = track.trackId ?: return@QueueTrackActionsMenu
                onShareRow(id, track.title, track.artist)
            },
            onRemove = {
                menuOpen = false
                onRemoveFromQueue(index)
            },
        )
        Spacer(Modifier.width(spacingXS()))
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() },
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.primary,
                    uncheckedColor = LocalFtpColors.current.navUnselected,
                    checkmarkColor = LocalFtpColors.current.foreground,
                ),
                modifier = Modifier
                    .size(adp(48f))
                    .testTag("queue_select_checkbox"),
            )
        } else {
            Icon(
                Icons.Default.DragHandle,
                stringResource(R.string.player_drag_handle),
                tint = LocalFtpColors.current.navUnselected,
                modifier = Modifier
                    .size(adp(48f))
                    .then(dragHandleModifier)
                    .padding(spacingS())
                    .testTag("queue_drag_handle"),
            )
        }
    }
}

/** Left removes, right plays. Both commit only after 60% of the body width. */
@Composable
private fun RowScope.QueueTrackSwipe(
    track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack,
    enabled: Boolean,
    swipeGate: QueueSheetGesture?,
    restingColor: Color,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val dismissMeasure = remember { QueueDismissMeasure() }
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            val width = dismissMeasure.widthPx.toFloat()
            val traveled = dismissMeasure.state?.let { state ->
                runCatching { abs(state.requireOffset()) }.getOrNull()
            } ?: 0f
            val commits = queueSwipeCommits(traveled, width)
            when (value) {
                SwipeToDismissBoxValue.EndToStart -> {
                    if (commits) onRemove()
                    commits
                }
                SwipeToDismissBoxValue.StartToEnd -> {
                    if (commits) onPlay()
                    false
                }
                else -> false
            }
        },
        positionalThreshold = { distance -> distance * QUEUE_SWIPE_COMMIT_FRACTION },
    )
    dismissMeasure.state = dismissState
    val swipeOffset = runCatching { dismissState.requireOffset() }.getOrDefault(0f)
    val swipeKey = queueRowKey(track)
    SideEffect {
        val gate = swipeGate ?: return@SideEffect
        val active = enabled && abs(swipeOffset) > 1f
        if (active) gate.swipeOwner = swipeKey
        else if (gate.swipeOwner == swipeKey) gate.swipeOwner = null
    }
    val revealed = abs(swipeOffset) > 1f
    val playSide = swipeOffset > 0f
    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier.onSizeChanged { dismissMeasure.widthPx = it.width },
        backgroundContent = {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        when {
                            !revealed -> restingColor
                            playSide -> MaterialTheme.colorScheme.primary
                            else -> DestructiveRed
                        },
                    ),
                contentAlignment = if (playSide) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                if (revealed) {
                    Icon(
                        if (playSide) Icons.Default.PlayArrow else Icons.Default.Delete,
                        stringResource(if (playSide) R.string.player_play else R.string.player_remove),
                        tint = LocalFtpColors.current.foreground,
                        modifier = Modifier.padding(horizontal = spacingXL()),
                    )
                }
            }
        },
        enableDismissFromStartToEnd = enabled,
        enableDismissFromEndToStart = enabled,
        content = content,
    )
}

@Composable
private fun RowScope.QueueTrackBody(
    track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack,
    isPlaying: Boolean,
    dimmed: Boolean,
    index: Int,
    queuedByLabel: String?,
    downloadedTrackIds: Set<String>,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(adp(40f)).clip(RoundedCornerShape(cornerS())), contentAlignment = Alignment.Center) {
            if (track.coverArtUrl != null) {
                CoverArtImage(
                    url = track.coverArtUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    decodeSize = adp(40f),
                )
            } else {
                Box(Modifier.fillMaxSize().background(LocalFtpColors.current.surface), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.MusicNote,
                        null,
                        tint = LocalFtpColors.current.navUnselected,
                        modifier = Modifier.size(adp(16f)),
                    )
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
                color = if (dimmed) LocalFtpColors.current.navUnselected else LocalFtpColors.current.foreground,
                fontSize = textHeadingS(),
                fontWeight = primaryTextWeight(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            track.artist?.let {
                Text(
                    text = it,
                    color = LocalFtpColors.current.navUnselected,
                    fontSize = textLabelM(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (!queuedByLabel.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.player_party_added_by, queuedByLabel),
                    color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.9f),
                    fontSize = textLabelS(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().testTag("queue_track_queued_by"),
                )
            }
            if (track.durationMs > 0) {
                Text(
                    formatPlayerBarTime(track.durationMs),
                    color = LocalFtpColors.current.navUnselected,
                    fontSize = textLabelS(),
                    fontFamily = interFontFamily(),
                )
            }
        }
        if (track.trackId != null && track.trackId in downloadedTrackIds) {
            DownloadDot("downloaded")
            Spacer(Modifier.width(spacingS()))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueTrackActionsMenu(
    expanded: Boolean,
    track: com.lucasdss.ftpmusic.app.playback.UpcomingTrack,
    downloaded: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onArtist: () -> Unit,
    onAlbum: () -> Unit,
    onShare: () -> Unit,
    onRemove: () -> Unit,
) {
    if (!expanded) return
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
        modifier = Modifier.testTag("queue_track_actions_sheet"),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(Modifier.padding(horizontal = spacingXL(), vertical = spacingM())) {
                FittingText(
                    text = track.title,
                    color = LocalFtpColors.current.foreground,
                    fontSize = textHeadingS(),
                    minFontSize = textMicro(),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth(),
                )
                track.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                    FittingText(
                        text = artist,
                        color = LocalFtpColors.current.navUnselected,
                        fontSize = textBodyM(),
                        minFontSize = textMicro(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )
            QueueSheetAction(
                label = stringResource(R.string.player_play),
                icon = Icons.Default.PlayArrow,
                onClick = onPlay,
                modifier = Modifier.testTag("queue_track_menu_play"),
            )
            if (!track.trackId.isNullOrBlank()) {
                QueueSheetAction(
                    label = stringResource(
                        if (downloaded) R.string.player_downloaded else R.string.player_download,
                    ),
                    icon = if (downloaded) Icons.Default.Check else Icons.Default.Download,
                    onClick = { if (downloaded) onDismiss() else onDownload() },
                    modifier = Modifier.testTag("queue_track_menu_download"),
                )
                QueueSheetAction(
                    label = stringResource(R.string.player_add_to_playlist),
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    onClick = onAddToPlaylist,
                    modifier = Modifier.testTag("queue_track_menu_playlist"),
                )
                QueueSheetAction(
                    label = stringResource(R.string.player_share_track),
                    icon = Icons.Default.Share,
                    onClick = onShare,
                    modifier = Modifier.testTag("queue_track_menu_share"),
                )
            }
            if (!track.artistId.isNullOrBlank()) {
                QueueSheetAction(
                    label = stringResource(R.string.player_go_to_artist),
                    icon = Icons.Default.Person,
                    onClick = onArtist,
                    modifier = Modifier.testTag("queue_track_menu_artist"),
                )
            }
            if (!track.albumId.isNullOrBlank()) {
                QueueSheetAction(
                    label = stringResource(R.string.player_go_to_album),
                    icon = Icons.Default.Album,
                    onClick = onAlbum,
                    modifier = Modifier.testTag("queue_track_menu_album"),
                )
            }
            QueueSheetAction(
                label = stringResource(R.string.player_remove),
                icon = Icons.Default.Delete,
                onClick = onRemove,
                tint = DestructiveRed,
                modifier = Modifier.testTag("queue_track_menu_remove"),
            )
        }
    }
}

@Composable
private fun QueueSheetAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.White.copy(alpha = 0.85f),
) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = spacingL(), vertical = adp(14f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSmall()))
        Spacer(Modifier.width(spacingM()))
        Text(label, color = LocalFtpColors.current.foreground, fontSize = textBodyM(), fontWeight = FontWeight.Medium)
    }
    HorizontalDivider(color = Color.White.copy(alpha = 0.04f), modifier = Modifier.padding(horizontal = spacingL()))
}

/** Recently Played band row — no drag. Play Next is the trailing icon only. */
@Composable
private fun QueueHistoryRow(track: com.lucasdss.ftpmusic.app.playback.QueueHistoryTrack, onPlayNext: () -> Unit) {
    val coverUrl = com.lucasdss.ftpmusic.app.ui.library.rememberCoverArtUrl(track.coverArtId, size = 80)
    Row(
        Modifier
            .fillMaxWidth()
            .background(queueTrackRowIdleBackground())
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
                Box(Modifier.fillMaxSize().background(LocalFtpColors.current.surface), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.MusicNote, null, tint = LocalFtpColors.current.navUnselected, modifier = Modifier.size(adp(16f)))
                }
            }
        }
        Spacer(Modifier.width(spacingM()))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = LocalFtpColors.current.foreground,
                fontSize = textHeadingS(),
                fontWeight = primaryTextWeight(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            track.artist?.let {
                Text(
                    text = it,
                    color = LocalFtpColors.current.navUnselected,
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
                tint = LocalFtpColors.current.navUnselected,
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
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .padding(horizontal = spacingXL())
                .padding(top = spacingM()),
        ) {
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
                color = LocalFtpColors.current.foreground,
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
                    focusedTextColor = LocalFtpColors.current.foreground,
                    unfocusedTextColor = LocalFtpColors.current.foreground,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = LocalFtpColors.current.foreground.copy(alpha = 0.1f),
                    focusedContainerColor = Color(0xFF252538),
                    unfocusedContainerColor = Color(0xFF252538),
                    cursorColor = MaterialTheme.colorScheme.primary,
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
                        color = LocalFtpColors.current.navUnselected,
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
                            Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)),
                            RoundedCornerShape(cornerM()),
                        )
                        .testTag("queue_save_confirm"),
                ) {
                    Text(
                        stringResource(R.string.player_save_queue),
                        color = LocalFtpColors.current.foreground,
                        fontSize = textBodyM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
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
            Icon(Icons.Default.Mic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (isSynced) {
                    stringResource(R.string.player_synced_lyrics)
                } else {
                    stringResource(R.string.player_lyrics)
                },
                color = LocalFtpColors.current.navUnselected,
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
                                                .background(MaterialTheme.colorScheme.primary),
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
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(adp(32f)),
                                    strokeWidth = adp(3f),
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.player_loading_lyrics),
                                    color = LocalFtpColors.current.navUnselected,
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
                                    color = LocalFtpColors.current.navUnselected,
                                    fontSize = textBodyM(),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    stringResource(R.string.player_no_lyrics),
                                    color = LocalFtpColors.current.navUnselected,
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
