package com.lucasdss.ftpmusic.app.ui
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.google.android.gms.cast.framework.CastContext
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker
import com.lucasdss.ftpmusic.app.data.network.SubsonicApi
import com.lucasdss.ftpmusic.app.di.AppIssueEntryPoint
import com.lucasdss.ftpmusic.app.di.DynamicBaseUrl
import com.lucasdss.ftpmusic.app.di.LyricsCacheEntryPoint
import com.lucasdss.ftpmusic.app.di.MetadataEntryPoint
import com.lucasdss.ftpmusic.app.di.SubsonicCredentials
import com.lucasdss.ftpmusic.app.di.WaveformDbEntryPoint
import com.lucasdss.ftpmusic.app.party.PartyHostViewModel
import com.lucasdss.ftpmusic.app.playback.PlaybackManager
import com.lucasdss.ftpmusic.app.playback.PlaybackViewModel
import com.lucasdss.ftpmusic.app.playback.PlayerHolder
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.album.AlbumDetailScreen
import com.lucasdss.ftpmusic.app.ui.artist.ArtistDetailScreen
import com.lucasdss.ftpmusic.app.ui.components.AppHeader
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.IssueStatusIcon
import com.lucasdss.ftpmusic.app.ui.components.IssueStatusSheet
import com.lucasdss.ftpmusic.app.ui.components.rememberAppHeaderScrollState
import com.lucasdss.ftpmusic.app.ui.components.miniPlayerScrollSlide
import com.lucasdss.ftpmusic.app.ui.components.rememberMiniPlayerScrollVisibility
import com.lucasdss.ftpmusic.app.ui.components.withMiniPlayerScrollVisibility
import com.lucasdss.ftpmusic.app.ui.favorites.FavoritesScreen
import com.lucasdss.ftpmusic.app.ui.genre.GenreDetailScreen
import com.lucasdss.ftpmusic.app.ui.issues.AppIssueAction
import com.lucasdss.ftpmusic.app.ui.library.HomeScreen
import com.lucasdss.ftpmusic.app.ui.library.LibraryContent
import com.lucasdss.ftpmusic.app.ui.library.rememberCoverArtColors
import com.lucasdss.ftpmusic.app.ui.library.rememberPreferredCoverArt
import com.lucasdss.ftpmusic.app.ui.player.CastButtonState
import com.lucasdss.ftpmusic.app.ui.player.CastDevicePickerDialog
import com.lucasdss.ftpmusic.app.ui.player.PlayerBar
import com.lucasdss.ftpmusic.app.ui.player.PlayerBarColors
import com.lucasdss.ftpmusic.app.ui.player.PlayerBarState
import com.lucasdss.ftpmusic.app.ui.search.SearchScreen
import com.lucasdss.ftpmusic.app.ui.server.ServerConnectScreen
import com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes
import com.lucasdss.ftpmusic.app.ui.settings.SettingsScreen
import com.lucasdss.ftpmusic.app.ui.settings.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Resolves the initial route after splash based on credentials and sync state.
 * Extracted for testability — unit tests verify each decision branch.
 *
 * Returning users with a cached library always go Home; incomplete drain heals
 * in the background via [MetadataSyncWorker.start] / SyncHealthGuard. Only an
 * empty catalog uses the blocking SyncingScreen (true first login).
 */
object SplashRouter {
    fun resolveRoute(
        hasCredentials: Boolean,
        albumCount: Int,
        @Suppress("UNUSED_PARAMETER") drainIncomplete: Boolean = false,
    ): String = when {
        !hasCredentials -> "connect"
        albumCount == 0 -> syncingRoute("home")
        else -> "home"
    }
}

data class BottomNavItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

/**
 * Mini player. Position ticks stay in this function so the shell does not
 * recompose at 5 Hz. Shell overlays it and slides with [miniPlayerScrollSlide]
 * whenever a track is loaded (ADR-0187).
 */
@Composable
private fun ShellMiniPlayer(
    playbackViewModel: PlaybackViewModel,
    playbackState: com.lucasdss.ftpmusic.app.playback.PlaybackState,
    coverArtUrl: String?,
    colors: PlayerBarColors,
    onOpenNowPlaying: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val position by playbackViewModel.positionMs.collectAsStateWithLifecycle(0L)
    val onPlayPause = remember(playbackViewModel) { { playbackViewModel.playPause() } }
    val onSkipPrev = remember(playbackViewModel) { { playbackViewModel.skipPrev() } }
    val onSkipNext = remember(playbackViewModel) { { playbackViewModel.skipNext() } }
    val onSeek = remember(playbackViewModel) { { fraction: Float -> playbackViewModel.seekTo(fraction) } }
    PlayerBar(
        state = PlayerBarState(
            title = playbackState.title,
            artist = playbackState.artist,
            isPlaying = playbackState.isPlaying,
            isBuffering = playbackState.isBuffering,
            coverArtUrl = coverArtUrl,
            isCasting = playbackState.isCasting,
            castDeviceName = playbackState.castDeviceName,
            priorityQueueSize = playbackState.priorityQueueSize,
            isQueueSynced = playbackState.isQueueSynced,
            colors = colors,
        ),
        position = position,
        duration = playbackState.duration,
        onPlayPause = onPlayPause,
        onSkipPrev = onSkipPrev,
        onSkipNext = onSkipNext,
        onSeek = onSeek,
        onClick = onOpenNowPlaying,
        modifier = modifier,
    )
}

@Suppress("ThrowsCount") // CancellationException rethrows in nested LaunchedEffects
@Composable
fun FtpmusicNavHost() {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    // Shell-scoped so Home/Search/Favorites collectors survive saveState (ADR-0173).
    val tabReselectBus = remember { TabReselectBus() }

    // Activity-scoped so detail Share + Now Playing share the same shareTrack path.
    val playbackViewModel: PlaybackViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    )
    // Activity-scoped so SettingsScreen toggle updates the bar live.
    val settingsViewModel: SettingsViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    )

    LaunchedEffect(currentRoute) {
        val route = currentRoute ?: return@LaunchedEffect
        com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d("ftpmusic-ui", "routePattern=$route")
        // One-shot BT autoplay tip after first post-setup home (or whenever home
        // is reached before the tip has been shown).
        if (route == "home" || route.startsWith("home?")) {
            settingsViewModel.maybeOfferBtAutoplayTip("setup")
        }
    }
    val btAutoplayTipPending by settingsViewModel.btAutoplayTipPending
        .collectAsStateWithLifecycle(initialValue = false)
    val partyHostViewModel: PartyHostViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    )
    val partyAvailable by partyHostViewModel.partyAvailable.collectAsStateWithLifecycle()
    val partyHostState by partyHostViewModel.partyState.collectAsStateWithLifecycle()
    val partyShowConfirm by partyHostViewModel.showConfirm.collectAsStateWithLifecycle()
    val partyShowEndConfirm by partyHostViewModel.showEndConfirm.collectAsStateWithLifecycle()
    val partyShowHub by partyHostViewModel.showHub.collectAsStateWithLifecycle()
    val partyHubTab by partyHostViewModel.hubTab.collectAsStateWithLifecycle()
    val partyPendingSuggestions by partyHostViewModel.pendingSuggestions.collectAsStateWithLifecycle()
    val partyResolvedSuggestions by partyHostViewModel.resolvedSuggestions.collectAsStateWithLifecycle()
    val partyResolvingSuggestionIds by partyHostViewModel.resolvingSuggestionIds.collectAsStateWithLifecycle()
    val partyMembers by partyHostViewModel.members.collectAsStateWithLifecycle()
    val partyQueuedByByTrackId by partyHostViewModel.queuedByByTrackId.collectAsStateWithLifecycle()
    val partyShowHistoryStandalone by partyHostViewModel.showHistoryStandalone.collectAsStateWithLifecycle()
    val partyHistoryItems by partyHostViewModel.historyItems.collectAsStateWithLifecycle()
    val partyHistoryDetail by partyHostViewModel.historyDetail.collectAsStateWithLifecycle()
    val partyHistoryLoading by partyHostViewModel.historyLoading.collectAsStateWithLifecycle()
    val partyHistoryError by partyHostViewModel.historyError.collectAsStateWithLifecycle()
    val settingsState by settingsViewModel.state.collectAsStateWithLifecycle()
    val hideNavLabels = settingsState.hideNavLabels
    // P1: strip the 200 ms position tick out of the metadata state so a tick
    // never recomposes this whole scope (every screen, bottom nav, player).
    // The flow transformation lives in the ViewModel (stateWithoutPosition);
    // position is collected separately inside the mini/full player subtrees.
    val playbackState by playbackViewModel.stateWithoutPosition
        .collectAsStateWithLifecycle(initialValue = com.lucasdss.ftpmusic.app.playback.PlaybackState())

    // Fallback cover art service — races iTunes + MusicBrainz when Navidrome has no art
    val appContext = LocalContext.current
    val coverArtFallback = remember { CoverArtFallbackService.getInstance(appContext) }

    // AppHeader issue tray (ADR-0120 / ADR-0140)
    val issueEntryPoint = remember {
        dagger.hilt.android.EntryPointAccessors.fromApplication(
            appContext.applicationContext,
            AppIssueEntryPoint::class.java,
        )
    }
    val issueAggregator = remember { issueEntryPoint.appIssueAggregator() }
    val updateAvailabilityHolder = remember { issueEntryPoint.appUpdateAvailabilityHolder() }
    val issueHeaderState by issueAggregator.headerState.collectAsStateWithLifecycle()
    var showIssueSheet by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(issueHeaderState.issues.isEmpty()) {
        if (issueHeaderState.issues.isEmpty()) showIssueSheet = false
    }

    // Auto-heal: if icon is blue but no device name, verify CastPlayer state.
    // With CastPlayer, onDeviceInfoChanged in MediaService drives authoritative state.
    LaunchedEffect(playbackState.isCasting, playbackState.castDeviceName) {
        if (playbackState.isCasting && playbackState.castDeviceName == null) {
            // Stale state — CastPlayer would have set deviceName via onDeviceInfoChanged.
            // If not, the session likely died without us noticing.
            android.util.Log.w("ftpmusic-cast", "[NavHost] isCasting=true but no deviceName — force-resetting")
            com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.w(
                "ftpmusic-cast",
                "stale casting heal — force reset",
            )
            playbackViewModel.onCastDisconnected()
        }
    }

    // Refresh queue download status when queue size changes.
    // Continuous Play (journal → context) lives in MediaService — not here.
    // Surprise Me is one-shot only and must never auto-mutate the queue.
    LaunchedEffect(playbackState.queueSize) {
        playbackViewModel.refreshQueueDownloadStatus()
    }

    // Recover Cast session after process restart — CastPlayer in MediaService
    // detects existing sessions and fires onDeviceInfoChanged automatically.
    // This block is a safety net for edge cases where the UI starts before the service.
    LaunchedEffect(Unit) {
        try {
            delay(2_000L)
        } catch (_: Exception) {}
        if (!playbackState.isCasting) {
            // CastPlayer didn't auto-recover — no stale session to worry about
            android.util.Log.d("ftpmusic-cast", "[NavHost] No stale Cast session detected")
        }
    }

    // Resolve album cover art as fallback when track has no coverArt
    var albumCoverArtId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(playbackState.albumId) {
        val albumId = playbackState.albumId
        if (albumId != null) {
            val metadataEntry = dagger.hilt.android.EntryPointAccessors.fromApplication(
                appContext,
                MetadataEntryPoint::class.java,
            )
            val album = withContext(Dispatchers.IO) {
                metadataEntry.cachedMetadataDao().getAlbumCoverArt(albumId)
            }
            albumCoverArtId = album
        } else {
            albumCoverArtId = null
        }
    }

    val effectiveCoverArtId = albumCoverArtId ?: playbackState.coverArtId
    val miniCoverUrl = rememberPreferredCoverArt(
        coverArtId = effectiveCoverArtId,
        artist = playbackState.artist,
        album = playbackState.album,
        size = 300,
        fallbackService = coverArtFallback,
    )
    val nowPlayingCoverUrl = rememberPreferredCoverArt(
        coverArtId = effectiveCoverArtId,
        artist = playbackState.artist,
        album = playbackState.album,
        size = 600,
        fallbackService = coverArtFallback,
    )
    // Background: cache Navidrome art to disk for offline/restart availability
    LaunchedEffect(effectiveCoverArtId, nowPlayingCoverUrl) {
        val artId = effectiveCoverArtId
        val url = nowPlayingCoverUrl
        if (artId != null && url != null && url.startsWith("http")) {
            coverArtFallback.cacheNavidromeArt(artId, url)
        }
    }
    val miniColors = rememberCoverArtColors(miniCoverUrl)
    val nowPlayingColors = rememberCoverArtColors(nowPlayingCoverUrl)
    val miniPlayerColors = PlayerBarColors(
        darkMuted = if (miniColors.hasColors) miniColors.darkMuted else null,
        vibrant = if (miniColors.hasColors) miniColors.vibrant else null,
        coverScheme = miniColors.scheme,
    )
    val nowPlayingPlayerColors = PlayerBarColors(
        darkMuted = if (nowPlayingColors.hasColors) nowPlayingColors.darkMuted else null,
        vibrant = if (nowPlayingColors.hasColors) nowPlayingColors.vibrant else null,
        coverScheme = nowPlayingColors.scheme,
    )

    val tabs = BottomNavItems
    // ADR-0062: selection ownership independent of flat detail routes (mix/, album/, …).
    var activeBottomTab by rememberSaveable { mutableStateOf("home") }
    val showBottomBar = SyncNavChrome.showBottomBar(currentRoute)
    val isFullPlayer = currentRoute == "nowplaying"
    val isLoginScreen = currentRoute == "connect"
    val showHeader = showAppHeaderForRoute(currentRoute)
    // Hoisted above Scaffold so bottomBar + content share scroll chrome (ADR-0114).
    val headerScroll = rememberAppHeaderScrollState()
    val miniScroll = rememberMiniPlayerScrollVisibility()
    // ADR-0187: mini hide on all showBottomBar routes; header enterAlways only on tabs.
    val shellScrollConnection = remember(showHeader, headerScroll, miniScroll) {
        val base: NestedScrollConnection = if (showHeader) {
            headerScroll.nestedScrollConnection
        } else {
            object : NestedScrollConnection {}
        }
        base.withMiniPlayerScrollVisibility(miniScroll)
    }
    LaunchedEffect(currentRoute) {
        // Instant reset on tab/detail change — no mid-collapse flash; mini returns.
        headerScroll.resetExpanded()
        miniScroll.forceVisible()
    }

    // Persistent Cast discovery — passive by default; ACTIVE_SCAN only while
    // picker open or during a short force-scan window (battery best practices).
    val context = navController.context

    // Force-scan window: drop isScanning after 5s so ACTIVE_SCAN reverts.
    LaunchedEffect(CastButtonState.isScanning.value) {
        if (CastButtonState.isScanning.value) {
            delay(5_000L)
            CastButtonState.isScanning.value = false
        }
    }

    DisposableEffect(Unit) {
        val router = androidx.mediarouter.media.MediaRouter.getInstance(context)
        val selector = androidx.mediarouter.media.MediaRouteSelector.Builder()
            .addControlCategory(androidx.mediarouter.media.MediaControlIntent.CATEGORY_REMOTE_PLAYBACK)
            .addControlCategory("com.google.android.gms.cast.CATEGORY_CAST")
            .build()
        val callback = object : androidx.mediarouter.media.MediaRouter.Callback() {
            override fun onRouteAdded(
                router: androidx.mediarouter.media.MediaRouter,
                route: androidx.mediarouter.media.MediaRouter.RouteInfo,
            ) {
                android.util.Log.d("ftpmusic-cast", "[NavHost] onRouteAdded: '${route.name}' id=${route.id.take(40)}")
                refreshCastRoutes(router) { d -> CastButtonState.discoveredDevices.value = d }
            }
            override fun onRouteRemoved(
                router: androidx.mediarouter.media.MediaRouter,
                route: androidx.mediarouter.media.MediaRouter.RouteInfo,
            ) {
                android.util.Log.d("ftpmusic-cast", "[NavHost] onRouteRemoved: '${route.name}'")
                refreshCastRoutes(router) { d -> CastButtonState.discoveredDevices.value = d }
            }
        }
        var activeScanAttached = false
        fun applyDiscovery(wantActiveScan: Boolean) {
            if (wantActiveScan == activeScanAttached) {
                // Still refresh routes when re-entering the same mode.
                refreshCastRoutes(router) { d -> CastButtonState.discoveredDevices.value = d }
                return
            }
            try {
                router.removeCallback(callback)
            } catch (_: Exception) {
            }
            val flags =
                androidx.mediarouter.media.MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or
                    androidx.mediarouter.media.MediaRouter.CALLBACK_FLAG_UNFILTERED_EVENTS or
                    if (wantActiveScan) {
                        androidx.mediarouter.media.MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
                    } else {
                        0
                    }
            router.addCallback(selector, callback, flags)
            activeScanAttached = wantActiveScan
            refreshCastRoutes(router) { d -> CastButtonState.discoveredDevices.value = d }
            android.util.Log.d("ftpmusic-cast", "[NavHost] discovery activeScan=$wantActiveScan")
        }
        applyDiscovery(false)

        // Short warmup poll (10s) under passive discovery
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var pollCount = 0
        val pollRunnable = object : Runnable {
            override fun run() {
                if (pollCount >= 5) return // 5 polls × 2s = 10s max
                pollCount++
                android.util.Log.d("ftpmusic-cast", "[NavHost] poll #$pollCount: ${router.routes.size} routes")
                refreshCastRoutes(router) { d -> CastButtonState.discoveredDevices.value = d }
                handler.postDelayed(this, 2000L)
            }
        }
        handler.postDelayed(pollRunnable, 2000L)

        CastButtonState.onForceScanRequested = {
            if (!CastButtonState.isScanning.value) {
                android.util.Log.d("ftpmusic-cast", "[NavHost] force scan: ACTIVE_SCAN window 5s")
                CastButtonState.isScanning.value = true
            }
        }

        val discoveryJob = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.Dispatchers.Main.immediate,
        ).launch {
            androidx.compose.runtime.snapshotFlow {
                CastButtonState.showDialog.value || CastButtonState.isScanning.value
            }.collect { wantActive ->
                applyDiscovery(wantActive)
            }
        }

        onDispose {
            discoveryJob.cancel()
            handler.removeCallbacks(pollRunnable)
            CastButtonState.onForceScanRequested = null
            CastButtonState.isScanning.value = false
            router.removeCallback(callback)
        }
    }

    val dislikeSnackbar = remember { SnackbarHostState() }
    val dislikeUndo = stringResource(R.string.player_dislike_undo)
    val dislikeMixes = stringResource(R.string.player_dislike_mixes)
    val dislikeArtistMixes = stringResource(R.string.player_dislike_artist_mixes)
    LaunchedEffect(playbackViewModel, dislikeUndo, dislikeMixes, dislikeArtistMixes) {
        playbackViewModel.dislikeNotices.collect { notice ->
            val message = when (notice.kind) {
                com.lucasdss.ftpmusic.app.playback.DislikeNoticeKind.Mixes -> dislikeMixes
                com.lucasdss.ftpmusic.app.playback.DislikeNoticeKind.Artist -> dislikeArtistMixes
            }
            val result = dislikeSnackbar.showSnackbar(
                message = message,
                actionLabel = if (notice.undo != null) dislikeUndo else null,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                notice.undo?.let { playbackViewModel.undoDislike(it) }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(dislikeSnackbar) },
        bottomBar = {
            Column(Modifier.navigationBarsPadding()) {
                // ADR-0070 / ADR-0187: idle mini stays out of this bar. Overlay +
                // miniPlayerScrollSlide keeps Scaffold height fixed while flinging
                // on every showBottomBar route (tabs and detail).
                if (showBottomBar) {
                    // ADR-0127: density + hide-labels drive bar/item height; clear M3
                    // default insets — Column already applies navigationBarsPadding().
                    val barHeight = navBarHeight(hideNavLabels)
                    NavigationBar(
                        containerColor = Background,
                        tonalElevation = 0.dp,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier
                            .height(barHeight)
                            .drawBehind {
                                drawLine(
                                    color = Color.White.copy(alpha = 0.06f),
                                    start = Offset(0f, 0f),
                                    end = Offset(size.width, 0f),
                                    strokeWidth = 1.dp.toPx(),
                                )
                            },
                    ) {
                        tabs.forEach { tab ->
                            // ADR-0062: highlight from activeBottomTab so Home stays
                            // selected on mix/album/… drill-downs (flat graph).
                            val selected = TabNavigationPolicy.isTabSelected(activeBottomTab, tab.route)
                            NavigationBarItem(
                                modifier = Modifier.height(barHeight),
                                icon = {
                                    Icon(
                                        imageVector = if (tab.route == "favorites" && selected) {
                                            Icons.Filled.Favorite
                                        } else {
                                            tab.selectedIcon
                                        },
                                        contentDescription = navTabIconContentDescription(
                                            hideNavLabels,
                                            tab.label,
                                        ),
                                        modifier = Modifier.size(adp(22f)),
                                    )
                                },
                                label = if (hideNavLabels) {
                                    null
                                } else {
                                    {
                                        FittingText(
                                            text = tab.label,
                                            fontSize = textLabelM(),
                                            minFontSize = textMicro(),
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            fillMaxWidth = true,
                                            // M3 centers the icon; Start-align in a full-width
                                            // label slot left-skews glyphs under the icon.
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                },
                                selected = selected,
                                onClick = {
                                    val popToRoot = TabNavigationPolicy.shouldPopToTabRoot(
                                        activeBottomTab = activeBottomTab,
                                        clickedTab = tab.route,
                                        currentRoute = currentRoute,
                                    )
                                    if (popToRoot) {
                                        // Try pattern route first; fall back if absent (ADR-0062).
                                        for (route in TabNavigationPolicy.tabRootPopFallbackRoutes(tab.route)) {
                                            if (navController.popBackStack(route, inclusive = false)) break
                                        }
                                        return@NavigationBarItem
                                    }
                                    if (selected &&
                                        currentRoute != null &&
                                        TabNavigationPolicy.isAtTabRoot(tab.route, currentRoute)
                                    ) {
                                        // Already at tab root — emit re-tap (ADR-0062 / ADR-0173).
                                        when (tab.route) {
                                            "home" -> tabReselectBus.tryEmit(TabReselect.Home)
                                            "favorites" -> tabReselectBus.tryEmit(TabReselect.Favorites)
                                            "search" -> {
                                                tabReselectBus.tryEmit(TabReselect.Search)
                                                if (currentRoute.startsWith("search/")) {
                                                    navController.navigate("search") {
                                                        launchSingleTop = true
                                                    }
                                                }
                                            }
                                        }
                                        return@NavigationBarItem
                                    }
                                    activeBottomTab = TabNavigationPolicy.resolveActiveTabAfterClick(
                                        activeBottomTab,
                                        tab.route,
                                    )
                                    navController.navigate(tab.route) {
                                        // Replace the current tab instead of pushing: pop up to the
                                        // real top-level root ("home") — the graph's start destination
                                        // ("splash") is removed after startup, so popping to it was a
                                        // no-op that accumulated duplicated tab history. save/restore
                                        // state preserves each tab's scroll + drill-down position.
                                        popUpTo("home") { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = BrandTeal,
                                    selectedTextColor = BrandTeal,
                                    unselectedIconColor = NavUnselected,
                                    unselectedTextColor = NavUnselected,
                                    indicatorColor = Color.Transparent,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val route = navBackStackEntry?.destination?.route
            // AppHeader on primary tabs only — detail routes use their own back chrome
            // (avoids stacked logo + TopAppBar). See ADR-0054.
            val density = LocalDensity.current
            // Full-height NavHost; primary Lazy lists use contentPadding via Local
            // (list scrolls into header band when collapsed — no empty strip).
            val headerInsetDp = with(density) {
                resolveAppHeaderContentPadding(
                    showHeader,
                    headerScroll.headerHeightPx.toDp(),
                    headerScroll.lastKnownHeaderHeightPx.toDp(),
                )
            }
            val headerOffsetReader = remember(headerScroll) {
                AppHeaderOffsetPx { headerScroll.offsetPx }
            }
            // ADR-0143: reserve mini height in list contentPadding while a track is
            // loaded. The mini overlays primary tabs, so this pad clears it without
            // a second gap, and it stays put while the bar slides.
            val miniBottomPad = resolveMiniPlayerBottomContentPadding(
                trackLoaded = playbackState.isVisible && !isFullPlayer && !isLoginScreen,
                miniHeight = miniPlayerHeight(),
            )

            CompositionLocalProvider(
                LocalAppHeaderContentPadding provides headerInsetDp,
                LocalAppHeaderOffsetPx provides headerOffsetReader,
                LocalMiniPlayerBottomContentPadding provides miniBottomPad,
                LocalTabReselectBus provides tabReselectBus,
            ) {
                NavHost(
                    navController = navController,
                    startDestination = "splash",
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (showBottomBar) {
                                Modifier.nestedScroll(shellScrollConnection)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    composable("splash") {
                        val context = LocalContext.current
                        val nav = navController
                        LaunchedEffect(Unit) {
                            // Self-heal hook: re-read storage (force) so a transient
                            // failure during Application.onCreate does not leave the
                            // session without a server config.
                            val configStore = com.lucasdss.ftpmusic.app.di.serverConfigStore(context)
                            val config = withContext(Dispatchers.IO) {
                                configStore.initialize(force = true)
                            }
                            val hasCredentials = config.isConfigured
                            if (com.lucasdss.ftpmusic.app.BuildConfig.IMAGE_DIAGNOSTICS) {
                                android.util.Log.w(
                                    "ftpmusic-images",
                                    "[diag] splash restore url=${config.url.isNotBlank()} " +
                                        "user=${config.username.isNotBlank()} hasCreds=$hasCredentials " +
                                        "t=${System.currentTimeMillis()}",
                                )
                            }
                            val metadataDao = dagger.hilt.android.EntryPointAccessors.fromApplication(
                                context.applicationContext,
                                MetadataEntryPoint::class.java,
                            ).cachedMetadataDao()
                            val albumCount = withContext(Dispatchers.IO) { metadataDao.albumCount() }
                            val drainIncomplete = withContext(Dispatchers.IO) {
                                val prefs = context.applicationContext.getSharedPreferences(
                                    com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker.PREFS_NAME,
                                    android.content.Context.MODE_PRIVATE,
                                )
                                com.lucasdss.ftpmusic.app.data.db.LibraryDrainState.isDrainIncomplete(
                                    prefs.getLong(
                                        com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker.PREF_LAST_DRAIN_COMPLETE_MS,
                                        0L,
                                    ),
                                    prefs.getString(
                                        com.lucasdss.ftpmusic.app.data.db.MetadataSyncWorker.PREF_LAST_SYNC_OUTCOME,
                                        "",
                                    ),
                                )
                            }
                            val targetRoute = SplashRouter.resolveRoute(
                                hasCredentials,
                                albumCount,
                                drainIncomplete = drainIncomplete,
                            )
                            nav.navigate(targetRoute) { popUpTo("splash") { inclusive = true } }
                        }
                        Box(
                            Modifier.fillMaxSize().background(Background),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                androidx.compose.foundation.Image(
                                    painter = painterResource(com.lucasdss.ftpmusic.app.R.drawable.play_store_icon_512),
                                    contentDescription = "FTP Music",
                                    modifier = Modifier.size(120.dp),
                                )
                                Spacer(Modifier.height(16.dp))
                                CircularProgressIndicator(color = BrandTeal, modifier = Modifier.size(32.dp))
                            }
                        }
                    }
                    composable("connect") {
                        val connectVm: com.lucasdss.ftpmusic.app.ui.library.LibraryViewModel = hiltViewModel()
                        ServerConnectScreen(onConnected = {
                            // First login — show sync progress then navigate home
                            navController.navigate(syncingRoute("home")) {
                                popUpTo("connect") { inclusive = true }
                            }
                        })
                    }
                    composable(
                        SYNCING_ROUTE_PATTERN,
                        arguments = listOf(navArgument("returnTo") { defaultValue = "home" }),
                    ) { backStackEntry ->
                        val returnTo = backStackEntry.arguments?.getString("returnTo") ?: "home"
                        com.lucasdss.ftpmusic.app.ui.library.SyncingScreen(
                            userTriggered = returnTo != "home",
                            rebuildOnly = false,
                            onComplete = {
                                navController.navigate(returnTo) {
                                    popUpTo(SYNCING_ROUTE_PATTERN) { inclusive = true }
                                    launchSingleTop = true
                                }
                            },
                        )
                    }
                    composable("rebuildmix") {
                        com.lucasdss.ftpmusic.app.ui.library.SyncingScreen(
                            userTriggered = true,
                            rebuildOnly = true,
                            onComplete = {
                                navController.popBackStack()
                            },
                        )
                    }
                    composable("home") {
                        HomeScreen(
                            onAlbumClick = { navController.navigate("album/$it") },
                            onGenreClick = { genre ->
                                navController.navigate("genre/$genre")
                            },
                            onMixClick = { mixId ->
                                navController.navigate("mix/$mixId")
                            },
                            onManageMixes = { navController.navigate("customMixes") },
                            onPlaylistsClick = {
                                TabNavigationPolicy.resolveActiveTabForDestination("library?tab=playlists")
                                    ?.let { activeBottomTab = it }
                                navController.navigate("library?tab=playlists") { launchSingleTop = true }
                            },
                            onPlaylistClick = { playlistId ->
                                navController.navigate("playlist/$playlistId")
                            },
                            onArtistClick = { artistId ->
                                navController.navigate("artist/$artistId")
                            },
                            onRadioStationClick = { station ->
                                playbackViewModel.playStream(station.streamUrl, station.name)
                            },
                            onFavoritesClick = {
                                TabNavigationPolicy.resolveActiveTabForDestination("favorites")
                                    ?.let { activeBottomTab = it }
                                navController.navigate("favorites") { launchSingleTop = true }
                            },
                            onRecentlyAddedClick = {
                                TabNavigationPolicy.resolveActiveTabForDestination("library?tab=albums")
                                    ?.let { activeBottomTab = it }
                                navController.navigate("library?tab=albums") { launchSingleTop = true }
                            },
                            currentTrackId = playbackState.currentTrackId,
                            currentAlbumId = playbackState.albumId,
                            isPlaying = playbackState.isPlaying,
                            onOpenServerSettings = {
                                navController.navigateToSettings()
                            },
                        )
                    }
                    composable("genre/{genre}") { backStackEntry ->
                        val genre = backStackEntry.arguments?.getString("genre") ?: ""
                        GenreDetailScreen(
                            genre = genre,
                            onAlbumClick = { navController.navigate("album/$it") },
                            onArtistClick = { navController.navigate("artist/$it") },
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable("mix/{mixId}") { backStackEntry ->
                        val mixId = backStackEntry.arguments?.getString("mixId")?.toLongOrNull() ?: 0L
                        val vm: com.lucasdss.ftpmusic.app.ui.library.MixDetailViewModel = hiltViewModel()
                        val mixName by vm.mixName.collectAsStateWithLifecycle()
                        com.lucasdss.ftpmusic.app.ui.library.MixDetailScreen(
                            mixId = mixId,
                            mixName = mixName,
                            onBack = { navController.popBackStack() },
                            onRefresh = { vm.refreshMix(mixId) },
                            currentTrackId = playbackState.currentTrackId,
                            isPlaying = playbackState.isPlaying,
                        )
                    }
                    composable(
                        "library?tab={tab}",
                        arguments = listOf(navArgument("tab") { defaultValue = "albums" }),
                    ) { backStackEntry ->
                        val tab = backStackEntry.arguments?.getString("tab") ?: "albums"
                        LibraryContent(
                            initialTab = tab,
                            onArtistClick = { navController.navigate("artist/$it") },
                            onAlbumClick = { navController.navigate("album/$it") },
                            onPlaylistClick = { navController.navigate("playlist/$it") },
                            onRadioStationClick = { station ->
                                playbackViewModel.playStream(station.streamUrl, station.name)
                            },
                            currentAlbumId = playbackState.albumId,
                            isPlaying = playbackState.isPlaying,
                            onOpenServerSettings = {
                                navController.navigateToSettings()
                            },
                        )
                    }
                    composable("favorites") {
                        FavoritesScreen(
                            currentTrackId = playbackState.currentTrackId,
                            currentAlbumId = playbackState.albumId,
                            isPlaying = playbackState.isPlaying,
                            onAlbumClick = { album -> navController.navigate("album/${album.id}") },
                            onArtistClick = { artist -> navController.navigate("artist/${artist.id}") },
                            onDesiredArtistClick = { id -> navController.navigate("artist/$id") },
                            onRadioStationClick = { station ->
                                playbackViewModel.playStream(station.streamUrl, station.name)
                            },
                        )
                    }
                    composable("search") {
                        SearchScreen(
                            initialQuery = "",
                            onArtistClick = { navController.navigate("artist/$it") },
                            onAlbumClick = { navController.navigate("album/$it") },
                            onGenreClick = { navController.navigate("genre/$it") },
                            onTrackClick = { track ->
                                val streamUrl = playbackViewModel.buildStreamUrl(track.id)
                                playbackViewModel.playSingleTrack(
                                    track,
                                    streamUrl,
                                    journalSource = PlaybackManager.JournalSource(
                                        type = "search",
                                        id = "search",
                                        name = "Search",
                                    ),
                                )
                            },
                            onPlaylistClick = { navController.navigate("playlist/$it") },
                            currentTrackId = playbackState.currentTrackId,
                            isPlaying = playbackState.isPlaying,
                        )
                    }
                    composable("search/{query}") { backStackEntry ->
                        val query = backStackEntry.arguments?.getString("query") ?: ""
                        SearchScreen(
                            initialQuery = query,
                            onArtistClick = { navController.navigate("artist/$it") },
                            onAlbumClick = { navController.navigate("album/$it") },
                            onGenreClick = { navController.navigate("genre/$it") },
                            onTrackClick = { track ->
                                val streamUrl = playbackViewModel.buildStreamUrl(track.id)
                                playbackViewModel.playSingleTrack(
                                    track,
                                    streamUrl,
                                    journalSource = PlaybackManager.JournalSource(
                                        type = "search",
                                        id = "search",
                                        name = "Search",
                                    ),
                                )
                            },
                            onPlaylistClick = { navController.navigate("playlist/$it") },
                            currentTrackId = playbackState.currentTrackId,
                            isPlaying = playbackState.isPlaying,
                        )
                    }
                    composable("album/{albumId}") { backStackEntry ->
                        AlbumDetailScreen(
                            albumId = backStackEntry.arguments?.getString("albumId") ?: "",
                            onNavigateToAlbum = { albumId -> navController.navigate("album/$albumId") },
                            onNavigateToArtist = { artistId -> navController.navigate("artist/$artistId") },
                            onBack = { navController.popBackStack() },
                            currentTrackId = playbackState.currentTrackId,
                            isPlaying = playbackState.isPlaying,
                        )
                    }
                    composable("playlist/{playlistId}") { backStackEntry ->
                        val playlistId = backStackEntry.arguments?.getString("playlistId") ?: ""
                        com.lucasdss.ftpmusic.app.ui.playlist.PlaylistDetailScreen(
                            playlistId = playlistId,
                            onBack = { navController.popBackStack() },
                            onNavigateToAlbum = { albumId -> navController.navigate("album/$albumId") },
                            onNavigateToArtist = { artistId -> navController.navigate("artist/$artistId") },
                            currentTrackId = playbackState.currentTrackId,
                            isPlaying = playbackState.isPlaying,
                        )
                    }
                    composable("artist/{artistId}") { backStackEntry ->
                        val artistId = backStackEntry.arguments?.getString("artistId") ?: ""
                        ArtistDetailScreen(
                            artistId = artistId,
                            onAlbumClick = { albumId -> navController.navigate("album/$albumId") },
                            onArtistClick = { id -> navController.navigate("artist/$id") },
                            onBack = { navController.popBackStack() },
                            currentTrackId = playbackState.currentTrackId,
                            isPlaying = playbackState.isPlaying,
                        )
                    }
                    composable("settings") {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onNavigate = { route ->
                                navController.navigate(route) { launchSingleTop = true }
                            },
                            onCustomMixes = { navController.navigate("customMixes") },
                            onDownloads = { navController.navigate("downloads") },
                            onProfile = { navController.navigate("profile") },
                            onTypography = { navController.navigate("settings/typography") },
                        )
                    }
                    composable("settings/typography") {
                        com.lucasdss.ftpmusic.app.ui.settings.TypographySettingsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.SERVER,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) {
                        com.lucasdss.ftpmusic.app.ui.settings.ServerSettingsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.PLAYBACK,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.PlaybackSettingsScreen(
                            onBack = { navController.popBackStack() },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.BLUETOOTH,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.BluetoothSettingsScreen(
                            onBack = { navController.popBackStack() },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.CAST,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.CastSettingsScreen(
                            onBack = { navController.popBackStack() },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.STORAGE,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.StorageSettingsScreen(
                            onBack = { navController.popBackStack() },
                            onDownloads = { navController.navigate("downloads") },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.NETWORK,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.NetworkSettingsScreen(
                            onBack = { navController.popBackStack() },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                            onResyncLibrary = {
                                if (navController.currentBackStackEntry?.destination?.route?.startsWith("syncing") ==
                                    true
                                ) {
                                    return@NetworkSettingsScreen
                                }
                                navController.navigate(
                                    syncingRoute(com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.NETWORK),
                                )
                            },
                            onRebuildMixes = { navController.navigate("rebuildmix") },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.APPEARANCE,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.AppearanceSettingsScreen(
                            onBack = { navController.popBackStack() },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.NOTIFICATIONS,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.NotificationsSettingsScreen(
                            onBack = { navController.popBackStack() },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.HOME,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) {
                        com.lucasdss.ftpmusic.app.ui.settings.HomeSettingsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.LASTFM,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) {
                        com.lucasdss.ftpmusic.app.ui.settings.LastFmSettingsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.ADVANCED,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) { entry ->
                        com.lucasdss.ftpmusic.app.ui.settings.AdvancedSettingsScreen(
                            onBack = { navController.popBackStack() },
                            scrollToAnchor = entry.arguments?.getString("anchor")?.takeIf { it.isNotBlank() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.ABOUT,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) {
                        com.lucasdss.ftpmusic.app.ui.settings.AboutSettingsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.BACKUP,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) {
                        com.lucasdss.ftpmusic.app.ui.settings.BackupSettingsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.SHARES,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) {
                        com.lucasdss.ftpmusic.app.ui.settings.SharesScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable(
                        com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafPattern(
                            com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.LIBRARY_UPLOAD,
                        ),
                        arguments = com.lucasdss.ftpmusic.app.ui.settings.SettingsRoutes.leafNavArgs(),
                    ) {
                        com.lucasdss.ftpmusic.app.ui.settings.LibraryUploadSettingsRoute(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable("downloads") {
                        com.lucasdss.ftpmusic.app.ui.settings.DownloadsScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable("profile") {
                        com.lucasdss.ftpmusic.app.ui.settings.ProfileScreen(
                            onBack = { navController.popBackStack() },
                            onTrackClick = { track ->
                                val trackModel = com.lucasdss.ftpmusic.app.data.model.Track(
                                    id = track.id,
                                    title = track.title,
                                    artist = track.artist,
                                    album = null,
                                    duration = track.durationSeconds,
                                    coverArt = track.coverArtUrl,
                                    suffix = track.suffix,
                                    contentType = track.contentType,
                                )
                                val streamUrl = playbackViewModel.buildStreamUrl(track.id)
                                playbackViewModel.playSingleTrack(
                                    trackModel,
                                    streamUrl,
                                    journalSource = PlaybackManager.JournalSource(
                                        type = "profile",
                                        id = "profile",
                                        name = "Profile",
                                    ),
                                )
                                navController.navigate("nowplaying")
                            },
                        )
                    }
                    composable("customMixes") {
                        com.lucasdss.ftpmusic.app.ui.settings.CustomDailyMixesScreen(
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable("nowplaying") {
                        // P1: position tick collected in THIS scope — the nowplaying
                        // subtree recomposes at 5 Hz, but NavHost and every other
                        // screen stay untouched.
                        val position by playbackViewModel.positionMs.collectAsStateWithLifecycle(0L)
                        var lyricsText by remember { mutableStateOf<String?>(null) }
                        var lyricLines by remember {
                            mutableStateOf<List<com.lucasdss.ftpmusic.app.ui.player.LyricLine>>(emptyList())
                        }
                        var lyricsLoading by remember { mutableStateOf(true) }
                        val appContext = LocalContext.current.applicationContext
                        var waveformBars by remember { mutableStateOf<List<Float>>(emptyList()) }
                        var showSleepTimerDialog by remember { mutableStateOf(false) }

                        LaunchedEffect(playbackState.currentTrackId) {
                            val tid = playbackState.currentTrackId
                            if (tid == null) {
                                // Playback stopped — don't keep the previous track's waveform.
                                waveformBars = emptyList()
                                return@LaunchedEffect
                            }
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                try {
                                    val entry = dagger.hilt.android.EntryPointAccessors.fromApplication(
                                        appContext,
                                        WaveformDbEntryPoint::class.java,
                                    )
                                    val bars = entry.waveformRepository().getOrGenerate(tid)
                                    // Fast track skips cancel this effect; only apply if still current.
                                    if (playbackState.currentTrackId == tid) {
                                        waveformBars = bars
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    android.util.Log.w(
                                        "ftpmusic-waveform",
                                        "Failed to load waveform for $tid: ${e.message}",
                                    )
                                    waveformBars = emptyList()
                                }
                            }
                        }

                        LaunchedEffect(playbackState.artist, playbackState.title, playbackState.currentTrackId) {
                            val artist = playbackState.artist
                            val title = playbackState.title
                            val trackId = playbackState.currentTrackId
                            if (artist.isNullOrEmpty() || title.isNullOrEmpty()) {
                                lyricsText = null
                                lyricLines = emptyList()
                                lyricsLoading = false
                                return@LaunchedEffect
                            }
                            lyricsLoading = true
                            lyricLines = emptyList()
                            lyricsText = null
                            val lyricsEntry = dagger.hilt.android.EntryPointAccessors.fromApplication(
                                appContext,
                                LyricsCacheEntryPoint::class.java,
                            )
                            val allowNetwork = com.lucasdss.ftpmusic.app.ui.player.LyricsFetcher
                                .shouldFetchLyricsOverNetwork(isOffline = playbackState.isOffline)
                            try {
                                val resolve = withContext(Dispatchers.IO) {
                                    val dao = lyricsEntry.lyricsCacheDao()
                                    trackId?.let {
                                        com.lucasdss.ftpmusic.app.ui.player.LyricsFetcher.resolveFromCache(it, dao)
                                    }
                                }
                                if (resolve != null) {
                                    lyricLines = resolve.display.lines
                                    lyricsText = resolve.display.text
                                    lyricsLoading = false
                                    if (allowNetwork && resolve.needsBackgroundRefresh && trackId != null) {
                                        // Child of this effect — cancelled on track change (no detached scope).
                                        launch(Dispatchers.IO) {
                                            try {
                                                refreshLyricsInBackground(
                                                    artist,
                                                    title,
                                                    trackId,
                                                    lyricsEntry,
                                                    appContext,
                                                )
                                            } catch (e: kotlinx.coroutines.CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                // Silent — stale cache still shown
                                            }
                                        }
                                    }
                                    return@LaunchedEffect
                                }
                                if (!allowNetwork) {
                                    lyricsLoading = false
                                    return@LaunchedEffect
                                }
                                val display = withContext(Dispatchers.IO) {
                                    fetchLyricsForTrack(artist, title, trackId, lyricsEntry, appContext)
                                }
                                lyricLines = display.lines
                                lyricsText = display.text
                                lyricsLoading = false
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                android.util.Log.w("ftpmusic-lyrics", "Failed to fetch lyrics: ${e.message}")
                                lyricsText = null
                                lyricLines = emptyList()
                                lyricsLoading = false
                            }
                        }

                        // P3: stable callback identities. Fresh lambdas per 200 ms tick
                        // make every PlayerBar sub-composable non-skippable — the whole
                        // 1600-line player body re-executed at 5 Hz. Remembering them
                        // (keys = stable dependencies) keeps the tick inside the seek
                        // region only. State-read callbacks read vm.state.value live.
                        val onPlayPause = remember(playbackViewModel) { { playbackViewModel.playPause() } }
                        val onSkipPrev = remember(playbackViewModel) { { playbackViewModel.skipPrev() } }
                        val onSkipNext = remember(playbackViewModel) { { playbackViewModel.skipNext() } }
                        val onSeek =
                            remember(playbackViewModel) { { fraction: Float -> playbackViewModel.seekTo(fraction) } }
                        val onVolumeChange =
                            remember(playbackViewModel) { { v: Float -> playbackViewModel.setVolume(v) } }
                        val onRepeatToggle = remember(playbackViewModel) { { playbackViewModel.toggleRepeat() } }
                        val onShuffleToggle = remember(playbackViewModel) { { playbackViewModel.toggleShuffle() } }
                        val onToggleLike = remember(playbackViewModel) { { playbackViewModel.toggleLike() } }
                        val onToggleDislike = remember(playbackViewModel) { { playbackViewModel.toggleDislike() } }
                        val onDownload = remember(playbackViewModel, appContext) {
                            { playbackViewModel.downloadCurrentTrack(appContext) }
                        }
                        val onRate = remember(playbackViewModel) { { r: Int -> playbackViewModel.rateCurrent(r) } }
                        val onArtistClick = remember(playbackViewModel, navController) {
                            {
                                val aid = playbackViewModel.state.value.artistId
                                if (aid !=
                                    null
                                ) {
                                    navController.navigate("artist/$aid")
                                }
                            }
                        }
                        val onAlbumClick = remember(playbackViewModel, navController) {
                            {
                                val aid = playbackViewModel.state.value.albumId
                                if (aid !=
                                    null
                                ) {
                                    navController.navigate("album/$aid")
                                }
                            }
                        }
                        val onBack = remember(navController) {
                            {
                                navController.popBackStack()
                                Unit
                            }
                        }
                        val onClearQueue = remember(playbackViewModel) { { playbackViewModel.clearPriorityQueue() } }
                        val onClearAutoplayQueue =
                            remember(playbackViewModel) { { playbackViewModel.clearAutoplayQueue() } }
                        val onContinuousPlayChange = remember(playbackViewModel) {
                            // Queue switch = session kill switch (does not rewrite Settings).
                            { enabled: Boolean -> playbackViewModel.setSessionAutoplayEnabled(enabled) }
                        }
                        val onRemoveFromQueue =
                            remember(playbackViewModel) { { index: Int -> playbackViewModel.removeFromQueue(index) } }
                        val onPlayQueueItem =
                            remember(playbackViewModel) { { index: Int -> playbackViewModel.playQueueItem(index) } }
                        val onMoveQueueItem = remember(playbackViewModel) {
                            { from: Int, to: Int -> playbackViewModel.moveQueueItem(from, to) }
                        }
                        val onBeginQueueReorder = remember(playbackViewModel) {
                            { entryId: Int, fromIndex: Int ->
                                playbackViewModel.beginQueueReorder(entryId, fromIndex)
                            }
                        }
                        val onCommitQueueReorder =
                            remember(playbackViewModel) { { playbackViewModel.commitQueueReorder() } }
                        val onSleepTimerClick = remember { { showSleepTimerDialog = true } }
                        val onCast = remember { { CastButtonState.showDialog.value = true } }
                        val onShareQueue =
                            remember(playbackViewModel, appContext) { { playbackViewModel.shareQueue(appContext) } }
                        val onShareTrack = remember(playbackViewModel, appContext) {
                            {
                                    trackId: String,
                                    title: String,
                                    artist: String?,
                                    action: com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction,
                                    onComplete: () -> Unit,
                                ->
                                when (action) {
                                    is com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction.Link -> {
                                        playbackViewModel.shareTrack(
                                            appContext,
                                            trackId,
                                            title,
                                            artist,
                                            action.expiresAtMs,
                                        )
                                        onComplete()
                                    }
                                    com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction.ShareFile -> {
                                        playbackViewModel.shareTrackFile(
                                            appContext,
                                            trackId,
                                            title,
                                            artist,
                                            onComplete,
                                        )
                                    }
                                    com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction.SaveToDownloads -> {
                                        playbackViewModel.saveTrackToDownloads(
                                            appContext,
                                            trackId,
                                            title,
                                            artist,
                                            onComplete,
                                        )
                                    }
                                }
                            }
                        }
                        val onSaveQueueAsPlaylist = remember(playbackViewModel, appContext) {
                            { name: String -> playbackViewModel.saveQueueAsPlaylist(appContext, name) }
                        }
                        var showSaveTrackPlaylist by remember { mutableStateOf(false) }
                        var playlistTrackId by remember { mutableStateOf<String?>(null) }
                        val addToPlaylistVm: com.lucasdss.ftpmusic.app.ui.playlist.AddToPlaylistViewModel =
                            androidx.hilt.navigation.compose.hiltViewModel()
                        val addPlaylistToast by addToPlaylistVm.toast.collectAsStateWithLifecycle()
                        LaunchedEffect(addPlaylistToast) {
                            addPlaylistToast?.let {
                                android.widget.Toast.makeText(appContext, it, android.widget.Toast.LENGTH_SHORT).show()
                                addToPlaylistVm.clearToast()
                            }
                        }
                        val onPlayHistoryTrack = remember(playbackViewModel) {
                            { trackId: String -> playbackViewModel.playNextFromHistory(trackId) }
                        }
                        val onRemoveFromQueueBatch = remember(playbackViewModel) {
                            { indices: Set<Int> -> playbackViewModel.removeFromQueueBatch(indices) }
                        }
                        val onQueueSheetOpened = remember(playbackViewModel) {
                            { playbackViewModel.refreshQueueHistory() }
                        }
                        val queueHistory by playbackViewModel.queueHistory.collectAsStateWithLifecycle()
                        val sessionAutoplayEnabled by
                            playbackViewModel.sessionAutoplayEnabled.collectAsStateWithLifecycle()
                        val queueRevision by
                            com.lucasdss.ftpmusic.app.playback.QueueRevisionTracker.revision
                                .collectAsStateWithLifecycle()

                        PlayerBar(
                            state = PlayerBarState(
                                title = playbackState.title,
                                artist = playbackState.artist,
                                album = playbackState.album,
                                isPlaying = playbackState.isPlaying,
                                isBuffering = playbackState.isBuffering,
                                coverArtUrl = nowPlayingCoverUrl,
                                coverArtId = effectiveCoverArtId,
                                isCasting = playbackState.isCasting,
                                castDeviceName = playbackState.castDeviceName,
                                volume = playbackState.volume,
                                repeatMode = playbackState.repeatMode,
                                shuffleModeEnabled = playbackState.shuffleModeEnabled,
                                sleepTimerEndMs = playbackState.sleepTimerEndMs,
                                isStarred = playbackState.isStarred,
                                isDisliked = playbackState.isDisliked,
                                isCurrentTrackDownloaded = playbackState.isCurrentTrackDownloaded,
                                artistId = playbackState.artistId,
                                albumId = playbackState.albumId,
                                artistBiography = playbackState.artistBiography,
                                artistPublicRating = playbackState.artistPublicRating,
                                artistPublicRatingVotes = playbackState.artistPublicRatingVotes,
                                trackRating = playbackState.trackRating,
                                nextTrackTitle = playbackState.nextTrackTitle,
                                nextTrackArtist = playbackState.nextTrackArtist,
                                trackIndex = playbackState.trackIndex,
                                queueSize = playbackState.queueSize,
                                isOffline = playbackState.isOffline,
                                isQueueSynced = playbackState.isQueueSynced,
                                playbackError = playbackState.playbackError,
                                nextTracks = remember(
                                    queueRevision,
                                    playbackState.queueSize,
                                    playbackState.priorityQueueSize,
                                    playbackState.trackIndex,
                                    playbackState.currentTrackId,
                                ) {
                                    playbackViewModel.getUpcomingTracks(maxOf(50, playbackState.queueSize))
                                },
                                downloadedTrackIds = playbackState.downloadedTrackIds,
                                pinnedTrackIds = playbackState.pinnedTrackIds,
                                colors = nowPlayingPlayerColors,
                                expanded = true,
                                trackId = playbackState.currentTrackId,
                                mediaType = playbackState.mediaType,
                                lyricsText = lyricsText,
                                lyricLines = lyricLines,
                                lyricsLoading = lyricsLoading,
                                contextSource = playbackState.contextSource,
                                priorityQueueSize = playbackState.priorityQueueSize,
                                continuousPlayEnabled = sessionAutoplayEnabled,
                                queueHistory = queueHistory,
                                waveformBars = waveformBars,
                                playerHapticsEnabled = settingsState.playerHapticsEnabled,
                            ),
                            position = position,
                            duration = playbackState.duration,
                            onPlayPause = onPlayPause,
                            onSkipPrev = onSkipPrev,
                            onSkipNext = onSkipNext,
                            onSeek = onSeek,
                            onVolumeChange = onVolumeChange,
                            onRepeatToggle = onRepeatToggle,
                            onShuffleToggle = onShuffleToggle,
                            onToggleLike = onToggleLike,
                            onToggleDislike = onToggleDislike,
                            onDislikeArtist = { playbackViewModel.dislikeCurrentArtist() },
                            onDownload = onDownload,
                            onDownloadTrack = { id -> playbackViewModel.downloadTrack(id, appContext) },
                            onSaveTrackToPlaylist = {
                                playlistTrackId = playbackViewModel.state.value.currentTrackId
                                addToPlaylistVm.loadPlaylists()
                                showSaveTrackPlaylist = true
                            },
                            onSaveTrackIdToPlaylist = { id ->
                                playlistTrackId = id
                                addToPlaylistVm.loadPlaylists()
                                showSaveTrackPlaylist = true
                            },
                            onOpenArtist = { id -> navController.navigate("artist/$id") },
                            onOpenAlbum = { id -> navController.navigate("album/$id") },
                            onRate = onRate,
                            onArtistClick = onArtistClick,
                            onAlbumClick = onAlbumClick,
                            onBack = onBack,
                            onClick = {},
                            onClearQueue = onClearQueue,
                            onClearAutoplayQueue = onClearAutoplayQueue,
                            onContinuousPlayChange = onContinuousPlayChange,
                            onRemoveFromQueue = onRemoveFromQueue,
                            onPlayQueueItem = onPlayQueueItem,
                            onSleepTimer = onSleepTimerClick,
                            onCast = onCast,
                            onMoveQueueItem = onMoveQueueItem,
                            onBeginQueueReorder = onBeginQueueReorder,
                            onCommitQueueReorder = onCommitQueueReorder,
                            onShareQueue = onShareQueue,
                            onShareTrack = onShareTrack,
                            onSaveQueueAsPlaylist = onSaveQueueAsPlaylist,
                            onPlayHistoryTrack = onPlayHistoryTrack,
                            onRemoveFromQueueBatch = onRemoveFromQueueBatch,
                            onQueueSheetOpened = onQueueSheetOpened,
                            onDismissPlaybackError = { playbackViewModel.dismissPlaybackError() },
                            defaultQueuePlaylistName = playbackViewModel.defaultQueuePlaylistName(),
                            partyAvailable = partyAvailable,
                            partyActive = partyHostState.active,
                            partyStarting = partyHostState.starting,
                            partyJoinCode = partyHostState.joinCode,
                            partyListeningMode = partyHostState.listeningMode,
                            onStartParty = { partyHostViewModel.onStartPartyClicked() },
                            onEndParty = { partyHostViewModel.onEndPartyClicked() },
                            onCopyPartyLink = { partyHostViewModel.copyPartyLink(appContext) },
                            onSharePartyLink = { partyHostViewModel.sharePartyLink(appContext) },
                            onOpenPartyInvite = { partyHostViewModel.openInvite() },
                            partySuggestionCount = partyPendingSuggestions.size,
                            onOpenPartySuggestions = { partyHostViewModel.openSuggestionInbox() },
                            partyQueuedByByTrackId = partyQueuedByByTrackId,
                            modifier = Modifier,
                        )

                        if (partyShowConfirm) {
                            com.lucasdss.ftpmusic.app.ui.player.PartyModeConfirmDialog(
                                partyStarting = partyHostState.starting,
                                onStart = { mode ->
                                    partyHostViewModel.confirmStartParty(appContext, mode)
                                },
                                onCancel = { partyHostViewModel.dismissConfirm() },
                                onOpenHistory = {
                                    partyHostViewModel.dismissConfirm()
                                    partyHostViewModel.openHistory()
                                },
                            )
                        }
                        if (partyShowEndConfirm) {
                            val endBodyRes =
                                if (partyHostState.listeningMode ==
                                    com.lucasdss.ftpmusic.app.party.PartyListeningMode.ListenAlong
                                ) {
                                    com.lucasdss.ftpmusic.app.R.string.player_party_end_confirm_body_listen_along
                                } else {
                                    com.lucasdss.ftpmusic.app.R.string.player_party_end_confirm_body
                                }
                            AlertDialog(
                                onDismissRequest = { partyHostViewModel.dismissEndConfirm() },
                                title = {
                                    Text(
                                        androidx.compose.ui.res.stringResource(
                                            com.lucasdss.ftpmusic.app.R.string.player_party_end_confirm_title,
                                        ),
                                    )
                                },
                                text = {
                                    Text(androidx.compose.ui.res.stringResource(endBodyRes))
                                },
                                confirmButton = {
                                    TextButton(onClick = { partyHostViewModel.confirmEndParty(appContext) }) {
                                        Text(
                                            androidx.compose.ui.res.stringResource(
                                                com.lucasdss.ftpmusic.app.R.string.player_party_end_confirm_end,
                                            ),
                                        )
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { partyHostViewModel.dismissEndConfirm() }) {
                                        Text(
                                            androidx.compose.ui.res.stringResource(
                                                com.lucasdss.ftpmusic.app.R.string.player_party_end_confirm_cancel,
                                            ),
                                        )
                                    }
                                },
                            )
                        }
                        if (partyShowHub && partyHostState.active) {
                            val inviteUrl = partyHostState.spaUrl.orEmpty()
                            com.lucasdss.ftpmusic.app.ui.player.PartyHubSheet(
                                tab = partyHubTab,
                                onTabChange = { partyHostViewModel.setHubTab(it) },
                                spaUrl = inviteUrl,
                                joinCode = partyHostState.joinCode,
                                listeningMode = partyHostState.listeningMode,
                                members = partyMembers,
                                pendingSuggestions = partyPendingSuggestions,
                                resolvedSuggestions = partyResolvedSuggestions,
                                resolvingSuggestionIds = partyResolvingSuggestionIds,
                                historyItems = partyHistoryItems,
                                historyDetail = partyHistoryDetail,
                                historyLoading = partyHistoryLoading,
                                historyError = when (partyHistoryError) {
                                    "unavailable" ->
                                        androidx.compose.ui.res.stringResource(
                                            com.lucasdss.ftpmusic.app.R.string.player_party_history_unavailable,
                                        )
                                    "load_failed" ->
                                        androidx.compose.ui.res.stringResource(
                                            com.lucasdss.ftpmusic.app.R.string.player_party_history_load_failed,
                                        )
                                    else -> partyHistoryError
                                },
                                onCopy = { partyHostViewModel.copyPartyLink(appContext) },
                                onShare = { partyHostViewModel.sharePartyLink(appContext) },
                                onCopyJoinCode = { partyHostViewModel.copyJoinCode(appContext) },
                                onResolveSuggestion = { id, action ->
                                    partyHostViewModel.resolveSuggestion(appContext, id, action)
                                },
                                onOpenHistoryDetail = { partyHostViewModel.openHistoryDetail(it) },
                                onBackHistoryList = { partyHostViewModel.backHistoryList() },
                                onRetryHistory = { partyHostViewModel.retryHistory() },
                                onEndParty = { partyHostViewModel.onEndPartyClicked() },
                                onDismiss = { partyHostViewModel.dismissHub() },
                            )
                        }
                        if (partyShowHistoryStandalone) {
                            com.lucasdss.ftpmusic.app.ui.player.PartyHistorySheet(
                                items = partyHistoryItems,
                                detail = partyHistoryDetail,
                                loading = partyHistoryLoading,
                                error = when (partyHistoryError) {
                                    "unavailable" ->
                                        androidx.compose.ui.res.stringResource(
                                            com.lucasdss.ftpmusic.app.R.string.player_party_history_unavailable,
                                        )
                                    "load_failed" ->
                                        androidx.compose.ui.res.stringResource(
                                            com.lucasdss.ftpmusic.app.R.string.player_party_history_load_failed,
                                        )
                                    else -> partyHistoryError
                                },
                                onOpen = { partyHostViewModel.openHistoryDetail(it) },
                                onBackToList = { partyHostViewModel.backHistoryList() },
                                onRetry = { partyHostViewModel.retryHistory() },
                                onDismiss = { partyHostViewModel.dismissHistoryStandalone() },
                            )
                        }

                        if (showSaveTrackPlaylist) {
                            val pickerPlaylists by addToPlaylistVm.playlists.collectAsStateWithLifecycle()
                            com.lucasdss.ftpmusic.app.ui.playlist.AddToPlaylistPickerSheet(
                                playlists = pickerPlaylists,
                                onPick = { playlistId ->
                                    val tid = playlistTrackId ?: playbackState.currentTrackId
                                    if (tid != null) addToPlaylistVm.addTracks(playlistId, listOf(tid))
                                    playlistTrackId = null
                                    showSaveTrackPlaylist = false
                                },
                                onDismiss = {
                                    playlistTrackId = null
                                    showSaveTrackPlaylist = false
                                },
                                title = "Save to Playlist",
                            )
                        }

                        if (showSleepTimerDialog) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { showSleepTimerDialog = false },
                                title = { Text(stringResource(R.string.player_sleep_timer)) },
                                text = {
                                    Column {
                                        listOf(15, 30, 45, 60, 90).forEach { minutes ->
                                            TextButton(
                                                onClick = {
                                                    playbackViewModel.startSleepTimer(minutes)
                                                    showSleepTimerDialog = false
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    stringResource(
                                                        R.string.player_sleep_timer_minutes,
                                                        minutes,
                                                    ),
                                                )
                                            }
                                        }
                                        if (playbackState.sleepTimerEndMs > 0L) {
                                            TextButton(
                                                onClick = {
                                                    playbackViewModel.cancelSleepTimer()
                                                    showSleepTimerDialog = false
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    stringResource(R.string.player_sleep_timer_cancel),
                                                    color = Color(0xFFE84040),
                                                )
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    TextButton(onClick = { showSleepTimerDialog = false }) {
                                        Text(stringResource(R.string.player_sleep_timer_close))
                                    }
                                },
                            )
                        }
                    }
                }
            } // CompositionLocalProvider

            // Overlay header: translation only; lists use fixed contentPadding (ADR-0107).
            // graphicsLayer moves hit bounds with the chrome — fully collapsed header
            // is off-screen so the list receives scrolls in the top band.
            if (showHeader) {
                AppHeader(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .zIndex(1f)
                        .wrapContentHeight(align = Alignment.Top, unbounded = true)
                        .onSizeChanged { size ->
                            headerScroll.updateHeaderHeight(size.height.toFloat())
                        }
                        .graphicsLayer {
                            translationY = -headerScroll.offsetPx
                        },
                    settingsSelected = currentRoute?.startsWith(SETTINGS_ROUTE) == true,
                    interactive = headerScroll.isExpanded,
                    onSettingsClick = { navController.navigateToSettings() },
                    issueHeaderState = issueHeaderState,
                    onIssueStatusClick = { showIssueSheet = true },
                )
            } else if (issueHeaderState.visible) {
                // Header hidden (NP / detail / settings) — keep tray reachable (ADR-0120).
                IssueStatusIcon(
                    state = issueHeaderState,
                    onClick = { showIssueSheet = true },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .zIndex(1f)
                        .padding(top = spacingL(), end = spacingL()),
                )
            }

            // Overlay mini over the list (tabs + detail). Clip keeps the slide
            // off the nav bar. List bottom padding still clears the bar when it
            // is showing; the revealed band is list content when it hides (ADR-0187).
            val trackLoaded = playbackState.isVisible && !isFullPlayer && !isLoginScreen
            if (trackLoaded && showBottomBar) {
                val openNowPlaying = remember(navController) {
                    { navController.navigate("nowplaying") }
                }
                val miniTravelPx = with(density) { miniPlayerHeight().roundToPx() }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(miniPlayerHeight())
                        .zIndex(1f)
                        .clipToBounds(),
                ) {
                    ShellMiniPlayer(
                        playbackViewModel = playbackViewModel,
                        playbackState = playbackState,
                        coverArtUrl = miniCoverUrl,
                        colors = miniPlayerColors,
                        onOpenNowPlaying = openNowPlaying,
                        modifier = Modifier.miniPlayerScrollSlide(
                            visible = miniScroll.visible,
                            travelPx = miniTravelPx,
                        ),
                    )
                }
            }

            if (showIssueSheet && issueHeaderState.issues.isNotEmpty()) {
                IssueStatusSheet(
                    issues = issueHeaderState.issues,
                    onDismiss = { showIssueSheet = false },
                    onAction = { _, action ->
                        when (action) {
                            AppIssueAction.OpenSettings -> {
                                showIssueSheet = false
                                navController.navigateToSettings()
                            }

                            AppIssueAction.DismissPlaybackError -> {
                                playbackViewModel.dismissPlaybackError()
                            }

                            is AppIssueAction.OpenPlaylist -> {
                                showIssueSheet = false
                                navController.navigate("playlist/${action.playlistId}")
                            }

                            is AppIssueAction.DismissUpdateReminder -> {
                                updateAvailabilityHolder.dismiss(action.versionCode)
                            }

                            AppIssueAction.None -> Unit
                        }
                    },
                )
            }
        }
    }

    // ADR-0172: dismiss Cast picker when leaving Wi‑Fi/Ethernet while idle.
    val castOnWifiOrEthernet by NetworkPolicyState.wifiOrEthernetFlow.collectAsState()
    LaunchedEffect(
        castOnWifiOrEthernet,
        CastButtonState.isCasting.value,
        CastButtonState.connectingDeviceName.value,
    ) {
        CastButtonState.dismissPickerIfNotVisible()
    }

    if (CastButtonState.showDialog.value) {
        // Force-refresh routes on dialog open (in addition to push-based callback)
        LaunchedEffect(CastButtonState.showDialog.value) {
            val router = androidx.mediarouter.media.MediaRouter.getInstance(context)
            refreshCastRoutes(router) { d -> CastButtonState.discoveredDevices.value = d }
        }
        // L9: hoist the state reads once — six reads of the same singleton state
        // in one scope, plus a SDK session lookup, previously ran on EVERY
        // dialog-block recomposition.
        val dialogIsCasting = CastButtonState.isCasting.value
        val dialogConnectedDeviceName = CastButtonState.connectedDeviceName.value
        val dialogConnectingDeviceName = CastButtonState.connectingDeviceName.value
        val dialogDiscoveredDevices = CastButtonState.discoveredDevices.value
        val dialogIsScanning = CastButtonState.isScanning.value
        val dialogConnectionWeak = CastButtonState.connectionWeak.value
        val sessionDevice = if (dialogIsCasting) {
            try {
                CastContext.getSharedInstance(context).sessionManager.currentCastSession?.castDevice
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val dialogDevices =
            remember(dialogIsCasting, dialogConnectedDeviceName, dialogDiscoveredDevices, dialogConnectingDeviceName) {
                buildList {
                    // Connected device from Cast SDK (authoritative source)
                    if (dialogIsCasting && sessionDevice != null) add(sessionDevice)
                    // Discovered devices, deduplicated
                    addAll(
                        dialogDiscoveredDevices.filter { d ->
                            d.friendlyName != dialogConnectedDeviceName
                        },
                    )
                }
            }
        CastDevicePickerDialog(
            devices = dialogDevices,
            isCasting = dialogIsCasting,
            connectedDeviceName = dialogConnectedDeviceName,
            connectingDeviceName = dialogConnectingDeviceName,
            isScanning = dialogIsScanning,
            connectionWeak = dialogConnectionWeak,
            onDismiss = {
                // ADR-0124: Cancel / swipe = hard abort + close sheet.
                CastButtonState.onConnectCancelled?.invoke()
                CastButtonState.showDialog.value = false
            },
            onForceScan = { CastButtonState.requestForceScan() },
            onStopConnecting = {
                // Hard abort; keep sheet open so user can pick This phone / another device.
                CastButtonState.onConnectCancelled?.invoke()
            },
            onThisPhone = {
                CastButtonState.onConnectCancelled?.invoke()
                if (CastButtonState.isCasting.value) {
                    CastButtonState.disconnect()
                }
                CastButtonState.showDialog.value = false
            },
            onDeviceSelected = { device ->
                try {
                    com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                        "ftpmusic-ui",
                        "cast connect requested deviceId=${device.deviceId}",
                    )
                    // Connect flow is owned by MediaService (registered via
                    // CastButtonState.onConnectRequested): it ends any stale/
                    // desynced session BEFORE route.select() so the select is
                    // never a no-op, and arms a timeout so "Connecting…" can
                    // never stick. Fall back to the legacy inline select only
                    // when the service hasn't registered yet.
                    val connect = CastButtonState.onConnectRequested
                    if (connect != null) {
                        connect(device)
                    } else {
                        // Legacy fallback (service not yet bound): direct select.
                        if (CastButtonState.isCasting.value) {
                            android.util.Log.d(
                                "ftpmusic-cast",
                                "[NavHost] Switching device: ending current session before connecting to ${device.friendlyName}",
                            )
                            CastButtonState.endSessionForSwitch()
                        }
                        val router = androidx.mediarouter.media.MediaRouter.getInstance(context)
                        var found = false
                        for (route in router.routes) {
                            val castDevice = try {
                                com.google.android.gms.cast.CastDevice.getFromBundle(
                                    route.extras ?: android.os.Bundle(),
                                )
                            } catch (e: Exception) {
                                android.util.Log.w(
                                    "ftpmusic-cast",
                                    "[NavHost] getFromBundle failed for '${route.name}': ${e.message}",
                                )
                                null
                            }
                            if (castDevice?.deviceId == device.deviceId) {
                                android.util.Log.d(
                                    "ftpmusic-cast",
                                    "[NavHost] Selected device: ${device.friendlyName} — calling route.select() on '${route.name}'",
                                )
                                route.select()
                                CastButtonState.connectingDeviceName.value = device.friendlyName
                                found = true
                                // Don't dismiss — wait for onSessionStarted/onSessionStartFailed
                                break
                            }
                        }
                        if (!found) {
                            android.util.Log.e(
                                "ftpmusic-cast",
                                "[NavHost] Device not found in routes: ${device.friendlyName} (${device.deviceId})",
                            )
                            CastButtonState.castErrorMessage.value =
                                "Device \"${device.friendlyName}\" is no longer available"
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("ftpmusic-cast", "[NavHost] Connection error: ${e.message}", e)
                    CastButtonState.castErrorMessage.value = "Cast connection failed: ${e.message}"
                    CastButtonState.connectingDeviceName.value = null
                }
            },
            onDisconnect = {
                // CastButtonState.disconnect() fires onDisconnectRequested callback,
                // which MediaService registered to update state + notification.
                // CastPlayer then fires onDeviceInfoChanged(remote=false) naturally.
                com.lucasdss.ftpmusic.app.data.diagnostics.DiagnosticLog.d(
                    "ftpmusic-ui",
                    "cast disconnect requested",
                )
                CastButtonState.disconnect()
            },
        )
    }

    // Cast error dialog
    val castError = CastButtonState.castErrorMessage.value
    if (castError != null) {
        AlertDialog(
            onDismissRequest = { CastButtonState.castErrorMessage.value = null },
            title = { Text("Cast Connection Failed") },
            text = { Text(castError) },
            confirmButton = {
                TextButton(onClick = { CastButtonState.castErrorMessage.value = null }) {
                    Text("OK")
                }
            },
        )
    }

    // One-shot Bluetooth auto play tip (setup or first A2DP while using the app).
    if (btAutoplayTipPending) {
        AlertDialog(
            onDismissRequest = { settingsViewModel.dismissBtAutoplayTip() },
            title = { Text(stringResource(R.string.bt_autoplay_tip_title)) },
            text = { Text(stringResource(R.string.bt_autoplay_tip_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        settingsViewModel.dismissBtAutoplayTip()
                        navController.navigate(SettingsRoutes.BLUETOOTH)
                    },
                    modifier = Modifier.testTag("bt_autoplay_tip_open_settings"),
                ) {
                    Text(stringResource(R.string.bt_autoplay_tip_open_settings))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { settingsViewModel.dismissBtAutoplayTip() },
                    modifier = Modifier.testTag("bt_autoplay_tip_not_now"),
                ) {
                    Text(stringResource(R.string.bt_autoplay_tip_not_now))
                }
            },
        )
    }
}

private fun refreshCastRoutes(
    router: androidx.mediarouter.media.MediaRouter,
    cb: (List<com.google.android.gms.cast.CastDevice>) -> Unit,
) {
    val allRoutes = router.routes
    android.util.Log.d(
        "ftpmusic-cast",
        "[NavHost] refreshCastRoutes: ${allRoutes.size} total routes at ${System.currentTimeMillis() % 100000}",
    )
    allRoutes.forEach { r ->
        android.util.Log.d(
            "ftpmusic-cast",
            "[NavHost]   route: '${r.name}' isDefault=${r.isDefault} enabled=${r.isEnabled} id=${r.id.take(
                30,
            )} extras=${r.extras?.size() ?: 0}b",
        )
    }
    val castDevices = allRoutes.filter { !it.isDefault && it.name != "Phone" }.mapNotNull { route ->
        try {
            val device = com.google.android.gms.cast.CastDevice.getFromBundle(route.extras ?: android.os.Bundle())
            android.util.Log.d(
                "ftpmusic-cast",
                "[NavHost]   CastDevice from '${route.name}': ${device?.friendlyName ?: "NULL"} (${device?.deviceId ?: "no-id"})",
            )
            device
        } catch (_: Exception) {
            android.util.Log.w("ftpmusic-cast", "[NavHost]   getFromBundle failed for '${route.name}'")
            null
        }
    }
    val uniqueDevices = castDevices.distinctBy { it.friendlyName }
    android.util.Log.d(
        "ftpmusic-cast",
        "[NavHost] result: ${castDevices.size} CastDevices, ${uniqueDevices.size} unique (by name)",
    )
    cb(uniqueDevices)
}

/**
 * Fetch lyrics from Subsonic getLyrics, parse, cache. Used for miss + silent TTL refresh.
 */
private suspend fun fetchLyricsForTrack(
    artist: String,
    title: String,
    trackId: String?,
    lyricsEntry: com.lucasdss.ftpmusic.app.di.LyricsCacheEntryPoint,
    context: android.content.Context,
): com.lucasdss.ftpmusic.app.ui.player.LyricsDisplay {
    val dao = lyricsEntry.lyricsCacheDao()
    val api = lyricsEntry.subsonicApi()
    val authParams = lyricsEntry.subsonicAuthHelper().buildAuthParams(
        com.lucasdss.ftpmusic.app.di.SubsonicCredentials.username,
        com.lucasdss.ftpmusic.app.di.SubsonicCredentials.password,
    )
    return com.lucasdss.ftpmusic.app.ui.player.LyricsFetcher.fetchAndCache(
        artist = artist,
        title = title,
        trackId = trackId,
        dao = dao,
        getLyrics = { a, t -> api.getLyrics(authParams, a, t) },
        getLyricsBySongId = { id -> api.getLyricsBySongId(authParams, id) },
        markFetched = {
            context.getSharedPreferences(
                MetadataSyncWorker.PREFS_NAME,
                android.content.Context.MODE_PRIVATE,
            ).edit().putLong("last_lyrics_fetch_ms", System.currentTimeMillis()).apply()
        },
    )
}

private suspend fun refreshLyricsInBackground(
    artist: String,
    title: String,
    trackId: String,
    lyricsEntry: com.lucasdss.ftpmusic.app.di.LyricsCacheEntryPoint,
    context: android.content.Context,
) {
    fetchLyricsForTrack(artist, title, trackId, lyricsEntry, context)
}
