package com.lucasdss.ftpmusic.app.ui.library

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cover.ThemeChromeCatalog
import com.lucasdss.ftpmusic.app.data.db.AlbumEntity
import com.lucasdss.ftpmusic.app.data.db.TrackEntity
import com.lucasdss.ftpmusic.app.data.model.Album
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.LocalThemeId
import com.lucasdss.ftpmusic.app.ui.components.AlbumDownloadBadge
import com.lucasdss.ftpmusic.app.ui.components.ArtistAvatar
import com.lucasdss.ftpmusic.app.ui.components.CollectionCoverArt
import com.lucasdss.ftpmusic.app.ui.components.CollectionCoverSubject
import com.lucasdss.ftpmusic.app.ui.components.CoverArtImage
import com.lucasdss.ftpmusic.app.ui.components.ScrollAwareEqBars
import com.lucasdss.ftpmusic.app.ui.components.SongListRow
import com.lucasdss.ftpmusic.app.ui.components.downloadStatus
import com.lucasdss.ftpmusic.app.ui.components.formatSongDuration
import com.lucasdss.ftpmusic.app.ui.components.rememberCollectionCoverEditController

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    onAlbumClick: (String) -> Unit = {},
    onGenreClick: (String) -> Unit = {},
    onMixClick: (Long) -> Unit = {},
    onManageMixes: () -> Unit = {},
    onPlaylistsClick: () -> Unit = {},
    onPlaylistClick: (String) -> Unit = {},
    onArtistClick: (String) -> Unit = {},
    onRadioStationClick: (com.lucasdss.ftpmusic.app.ui.library.RadioStation) -> Unit = {},
    onFavoritesClick: () -> Unit = {},
    onRecentlyAddedClick: () -> Unit = {},
    // Active track for EQ animation in Recently Played and Recently Added
    currentTrackId: String? = null,
    currentAlbumId: String? = null,
    isPlaying: Boolean = false,
    // Opens Settings → Server (banner "Fix" action)
    onOpenServerSettings: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val coverToast by viewModel.coverToast.collectAsStateWithLifecycle()
    val playlistToast by viewModel.playlistToast.collectAsStateWithLifecycle()
    var showAlbumSheet by remember { mutableStateOf<com.lucasdss.ftpmusic.app.data.model.Album?>(null) }
    var addAlbumToPlaylistId by remember { mutableStateOf<String?>(null) }
    var coverEditTarget by rememberSaveable(stateSaver = HomeCoverEditTargetSaver) {
        mutableStateOf<HomeCoverEditTarget?>(null)
    }
    val context = LocalContext.current
    LaunchedEffect(coverToast) {
        coverToast?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearCoverToast()
        }
    }
    LaunchedEffect(playlistToast) {
        playlistToast?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearPlaylistToast()
        }
    }
    coverEditTarget?.let { target ->
        val coverEdit = rememberCollectionCoverEditController(
            title = target.title,
            hasFixedCover = target.hasFixedCover,
            subject = when (target) {
                is HomeCoverEditTarget.Mix -> CollectionCoverSubject.MIX
                is HomeCoverEditTarget.Playlist -> CollectionCoverSubject.PLAYLIST
                is HomeCoverEditTarget.Genre -> CollectionCoverSubject.GENRE
            },
            collectionName = target.title,
            dominantGenre = (target as? HomeCoverEditTarget.Mix)?.dominantGenre,
            onLibraryCover = { id ->
                when (target) {
                    is HomeCoverEditTarget.Mix -> viewModel.setMixFixedCoverFromLibrary(target.id, id)
                    is HomeCoverEditTarget.Playlist -> viewModel.setPlaylistFixedCoverFromLibrary(target.id, id)
                    is HomeCoverEditTarget.Genre -> viewModel.setGenreFixedCoverFromLibrary(target.name, id)
                }
                coverEditTarget = null
            },
            onCroppedBitmap = { bmp ->
                when (target) {
                    is HomeCoverEditTarget.Mix -> viewModel.setMixFixedCoverFromCropped(target.id, bmp)
                    is HomeCoverEditTarget.Playlist -> viewModel.setPlaylistFixedCoverFromCropped(target.id, bmp)
                    is HomeCoverEditTarget.Genre -> viewModel.setGenreFixedCoverFromCropped(target.name, bmp)
                }
                coverEditTarget = null
            },
            onSavedCover = { path ->
                when (target) {
                    is HomeCoverEditTarget.Mix -> viewModel.setMixFixedCoverFromSaved(target.id, path)
                    is HomeCoverEditTarget.Playlist -> viewModel.setPlaylistFixedCoverFromSaved(target.id, path)
                    is HomeCoverEditTarget.Genre -> viewModel.setGenreFixedCoverFromSaved(target.name, path)
                }
                coverEditTarget = null
            },
            onBundledCover = { path ->
                when (target) {
                    is HomeCoverEditTarget.Mix -> viewModel.setMixFixedCoverFromBundled(target.id, path)
                    is HomeCoverEditTarget.Playlist -> viewModel.setPlaylistFixedCoverFromBundled(target.id, path)
                    is HomeCoverEditTarget.Genre -> viewModel.setGenreFixedCoverFromBundled(target.name, path)
                }
                coverEditTarget = null
            },
            onSavedRemoved = {
                viewModel.refreshGenreCovers()
                coverEditTarget = null
            },
            onClear = {
                when (target) {
                    is HomeCoverEditTarget.Mix -> viewModel.clearMixFixedCover(target.id)
                    is HomeCoverEditTarget.Playlist -> viewModel.clearPlaylistFixedCover(target.id)
                    is HomeCoverEditTarget.Genre -> viewModel.clearGenreFixedCover(target.name)
                }
                coverEditTarget = null
            },
            onLoadFailed = {
                viewModel.notifyCoverCropLoadFailed()
                coverEditTarget = null
            },
            onExportFailed = {
                viewModel.notifyCoverCropExportFailed()
                coverEditTarget = null
            },
            onIdleDismiss = { coverEditTarget = null },
        )
        LaunchedEffect(target) { coverEdit.openSheet() }
    }

    // ADR-0109 amend: TTL-check Recently Added on resume (with other Home refresh).
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.onHomeResume()
        }
    }

    // ADR-0114: opaque LocalFtpColors.current.background rides under overlay AppHeader so Settings/Cast
    // stay readable on reveal (parity with Library/Favorites). Header clearance is
    // Column pad via clip-host; Lazy top pad is local spacing only. ADR-0143 mini
    // bottom pad kept on Lazy so idle mini reveal does not clip list end.
    val headerPad = LocalAppHeaderContentPadding.current
    val headerOffset = LocalAppHeaderOffsetPx.current
    val headerPadPx = with(LocalDensity.current) { headerPad.toPx() }
    Column(
        Modifier.appHeaderRidingClipHost(headerPad, LocalFtpColors.current.background),
    ) {
        // Server issues: AppHeader IssueStatusIcon + sheet (ADR-0120).
        // Data-first: the full-screen spinner only shows until the first
        // content render; a stalled loader must never leave Home spinning.
        if (state.isLoading && !state.hasLoadedOnce) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        } else {
            // Hoisted: recomputed only when the playlist list changes, not on
            // every LazyColumn recomposition (scroll/EQ frames).
            val syncedPlaylists = remember(state.playlists) { state.playlists.filter { it.isSynced } }
            val recentAlbums = remember(state.randomAlbums) { state.randomAlbums.take(10) }
            // Compose 1.9+ viewport-relative prefetch (Pass 5 / ADR-0107).
            val listState = rememberLazyListState(
                cacheWindow = LazyLayoutCacheWindow(
                    aheadFraction = 0.5f,
                    behindFraction = 0.2f,
                ),
            )
            // ADR-0173: Home tab re-tap → scroll top + soft refresh.
            val tabReselectBus = LocalTabReselectBus.current
            LaunchedEffect(tabReselectBus, listState) {
                tabReselectBus?.events?.collect { event ->
                    if (event != TabReselect.Home) return@collect
                    listState.animateScrollToItem(0)
                    viewModel.softRefreshHome()
                }
            }
            // Read inside album cards only. A screen-level read rebuilds this
            // list when a fling starts and when it stops.
            val scrollInProgress = remember(listState) { { listState.isScrollInProgress } }
            val cardDecode = albumCardWidth()
            val miniBottomPad = LocalMiniPlayerBottomContentPadding.current
            Column(
                Modifier
                    .fillMaxSize()
                    .appHeaderRidingContent(
                        offsetPx = { headerOffset.offsetPx() },
                        maxOffsetPx = headerPadPx,
                    )
                    .background(LocalFtpColors.current.background),
            ) {
                // ADR-0173: Material PTR → softRefreshHome (not refreshAllMixes).
                PullToRefreshBox(
                    isRefreshing = state.isSoftRefreshing,
                    onRefresh = { viewModel.softRefreshHome() },
                    modifier = Modifier.fillMaxSize(),
                ) {
                if (state.showFirstSyncCellularDialog) {
                    AlertDialog(
                        onDismissRequest = { viewModel.dismissFirstSyncCellular() },
                        title = { Text(stringResource(R.string.sync_banner_cellular_dialog_title)) },
                        text = { Text(stringResource(R.string.sync_banner_cellular_dialog_body)) },
                        confirmButton = {
                            TextButton(onClick = { viewModel.confirmFirstSyncCellular() }) {
                                Text(stringResource(R.string.sync_banner_cellular_dialog_confirm))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { viewModel.dismissFirstSyncCellular() }) {
                                Text(stringResource(R.string.sync_banner_cellular_dialog_cancel))
                            }
                        },
                    )
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("home_scroll"),
                    contentPadding = PaddingValues(top = spacingS(), bottom = miniBottomPad),
                ) {
                    if (state.firstSyncBanner !is FirstSyncBannerState.Hidden) {
                        item(key = "first_sync_banner", contentType = "first_sync_banner") {
                            FirstSyncBanner(
                                state = state.firstSyncBanner,
                                onRetry = { viewModel.retryFirstSync() },
                                onOpenSettings = onOpenServerSettings,
                            )
                        }
                    }

                    val showFirstSyncSkeleton =
                        state.firstSyncBanner is FirstSyncBannerState.Running &&
                            state.randomAlbums.isEmpty() &&
                            state.albums.isEmpty() &&
                            state.mixCards.isEmpty()
                    if (showFirstSyncSkeleton) {
                        item(key = "first_sync_skeleton", contentType = "first_sync_skeleton") {
                            FirstSyncEmptySkeleton()
                        }
                    }

                    // ── Surprise Me hero card ──
                    item(contentType = "hero") {
                        val ftpColors = LocalFtpColors.current
                        val surpriseUri = ThemeChromeCatalog.surpriseMeUri(LocalThemeId.current)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = spacingL(), vertical = spacingM())
                                .height(100.dp)
                                .clip(RoundedCornerShape(cornerM()))
                                .background(ftpColors.surface2)
                                .border(
                                    2.dp,
                                    Brush.horizontalGradient(
                                        listOf(
                                            MaterialTheme.colorScheme.primary,
                                            MaterialTheme.colorScheme.secondary,
                                        ),
                                    ),
                                    RoundedCornerShape(cornerM()),
                                )
                                .clickable { viewModel.playSurpriseMe() },
                        ) {
                            Row(
                                Modifier.fillMaxSize().padding(spacingS()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Inset image — rounded square (button affordance)
                                AsyncImage(
                                    model = surpriseUri,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .aspectRatio(1f)
                                        .clip(RoundedCornerShape(cornerM())),
                                    contentScale = ContentScale.Crop,
                                )
                                Spacer(Modifier.width(spacingL()))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Surprise Me",
                                        color = ftpColors.foreground,
                                        fontSize = textHeadingL(),
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(spacingXS()))
                                    Text(
                                        "Random music from your library",
                                        color = ftpColors.muted,
                                        fontSize = textLabelL(),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // ── Daily Mixes (header + Manage always; ADR-0173) ──
                    item(contentType = "section_header") {
                        HomeSectionHeader(
                            title = "Daily Mixes",
                            leadingIcon = Icons.Default.AutoAwesome,
                            textActionLabel = "Manage",
                            onTextAction = onManageMixes,
                            trailing = if (state.mixCards.isNotEmpty() || state.isGeneratingMixes) {
                                HomeSectionTrailing.Refresh(
                                    onClick = { viewModel.refreshAllMixes() },
                                    contentDescription = "Refresh mixes",
                                )
                            } else {
                                null
                            },
                        )
                    }
                    if (state.mixCards.isNotEmpty()) {
                        item(contentType = "lazy_row_mix") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(spacingM()),
                                contentPadding = PaddingValues(horizontal = spacingL()),
                                modifier = Modifier
                                    .padding(bottom = spacingM())
                                    .semantics { testTag = "daily_mix_row" },
                            ) {
                                items(state.mixCards, key = { it.id }, contentType = { "mix" }) { mix ->
                                    GenreMixCard(
                                        mix = mix,
                                        decodeSize = cardDecode,
                                        onClick = { onMixClick(mix.id) },
                                        onLongClickCover = {
                                            coverEditTarget = HomeCoverEditTarget.Mix(
                                                id = mix.id,
                                                title = mix.name,
                                                hasFixedCover = mix.fixedCoverKind != null,
                                                dominantGenre = mix.recipeGenres.firstOrNull { it.isNotBlank() },
                                            )
                                        },
                                        modifier = Modifier.semantics { testTag = "daily_mix_card_${mix.id}" },
                                    )
                                }
                            }
                        }
                    } else if (state.isResyncing || state.isGeneratingMixes) {
                        item(contentType = "placeholder") {
                            Text(
                                "Building your Daily Mixes…",
                                color = LocalFtpColors.current.dimmed,
                                fontSize = textBodyM(),
                                modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
                            )
                        }
                    } else {
                        item(contentType = "placeholder") {
                            Text(
                                "No active mixes — tap Manage to configure recipes",
                                color = LocalFtpColors.current.navUnselected,
                                fontSize = textBodyM(),
                                modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
                            )
                        }
                    }

                    // ── Playlists (synced only) ──
                    if (state.showPlaylistsOnHome && syncedPlaylists.isNotEmpty()) {
                        item(contentType = "section_header") {
                            HomeSectionHeader(
                                title = "Playlists",
                                leadingIcon = Icons.AutoMirrored.Filled.QueueMusic,
                                trailing = HomeSectionTrailing.SeeAll(
                                    onClick = onPlaylistsClick,
                                    contentDescription = "See all playlists",
                                ),
                            )
                        }
                        item(contentType = "lazy_row_playlist") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(spacingM()),
                                contentPadding = PaddingValues(horizontal = spacingL()),
                                modifier = Modifier
                                    .padding(bottom = spacingM())
                                    .semantics { testTag = "home_playlists_row" },
                            ) {
                                items(syncedPlaylists, key = { it.id }, contentType = { "playlist" }) { pl ->
                                    HomePlaylistCard(
                                        playlist = pl,
                                        montageCovers = state.playlistMontages[pl.id].orEmpty(),
                                        decodeSize = cardDecode,
                                        onClick = { onPlaylistClick(pl.id) },
                                        onLongClickCover = {
                                            coverEditTarget = HomeCoverEditTarget.Playlist(
                                                id = pl.id,
                                                title = pl.name,
                                                hasFixedCover = pl.fixedCoverKind != null,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // ── Favorite Artists ──
                    if (state.showFavArtistsSection && state.starredArtists.isNotEmpty()) {
                        item(contentType = "section_header") {
                            HomeSectionHeader(
                                title = "Favorite Artists",
                                leadingIcon = Icons.Default.ThumbUp,
                                trailing = HomeSectionTrailing.SeeAll(
                                    onClick = onFavoritesClick,
                                    contentDescription = "See all favorite artists",
                                ),
                            )
                        }
                        item(contentType = "lazy_row_artist") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(spacingM()),
                                contentPadding = PaddingValues(horizontal = spacingL()),
                                modifier = Modifier
                                    .padding(bottom = spacingM())
                                    .semantics { testTag = "home_fav_artists_row" },
                            ) {
                                items(state.starredArtists, key = { it.id }, contentType = { "artist" }) { artist ->
                                    Column(
                                        Modifier.width(albumCardWidth()).clickable { onArtistClick(artist.id) },
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        // Avatar sized like the Album/Daily Mix art box (user request)
                                        ArtistAvatar(
                                            artistName = artist.name,
                                            coverArtId = artist.coverArtUrl,
                                            size = albumCardWidth(),
                                        )
                                        Spacer(Modifier.height(spacingBelowArt()))
                                        Text(
                                            artist.name,
                                            color = Color.White,
                                            fontSize = textBodyM(),
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ── Favorite Albums ──
                    if (state.showFavAlbumsSection && state.starredAlbums.isNotEmpty()) {
                        item(contentType = "section_header") {
                            HomeSectionHeader(
                                title = "Favorite Albums",
                                leadingIcon = Icons.Default.ThumbUp,
                                trailing = HomeSectionTrailing.SeeAll(
                                    onClick = onFavoritesClick,
                                    contentDescription = "See all favorite albums",
                                ),
                            )
                        }
                        item(contentType = "lazy_row_album") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(spacingM()),
                                contentPadding = PaddingValues(horizontal = spacingL()),
                                modifier = Modifier
                                    .padding(bottom = spacingM())
                                    .semantics { testTag = "home_fav_albums_row" },
                            ) {
                                items(state.starredAlbums, key = { it.id }, contentType = { "album" }) { album ->
                                    HomeStarredAlbumCard(
                                        album = album,
                                        decodeSize = cardDecode,
                                        scrollInProgress = scrollInProgress,
                                        onClick = { onAlbumClick(album.id) },
                                    )
                                }
                            }
                        }
                    }

                    // ── Favorite Radio ──
                    if (state.showFavRadioSection && state.bookmarkedRadio.isNotEmpty()) {
                        item(contentType = "section_header") {
                            HomeSectionHeader(
                                title = "Favorite Radio",
                                leadingIcon = Icons.Default.Bookmark,
                                trailing = HomeSectionTrailing.SeeAll(
                                    onClick = onFavoritesClick,
                                    contentDescription = "See all favorite radio",
                                ),
                            )
                        }
                        item(contentType = "lazy_row_radio") {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(spacingM()),
                                contentPadding = PaddingValues(horizontal = spacingL()),
                                modifier = Modifier
                                    .padding(bottom = spacingM())
                                    .semantics { testTag = "home_fav_radio_row" },
                            ) {
                                items(state.bookmarkedRadio, key = {
                                    it.stationId
                                }, contentType = { "radio" }) { station ->
                                    HomeRadioPill(
                                        name = station.name,
                                        onClick = {
                                            onRadioStationClick(
                                                RadioStation(
                                                    id = station.stationId,
                                                    name = station.name,
                                                    streamUrl = station.streamUrl,
                                                    homePageUrl = station.homePageUrl,
                                                ),
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // ── Tuned In genres ──
                    if (state.genres.isNotEmpty()) {
                        item(contentType = "section_header") {
                            HomeSectionHeader(
                                title = "Tuned In",
                                leadingIcon = Icons.Default.Tune,
                            )
                        }
                        item(contentType = "tuned_in") {
                            FlowRow(
                                modifier = Modifier.padding(
                                    start = spacingL(),
                                    end = spacingL(),
                                    top = spacingXS(),
                                    bottom = spacingM(),
                                ),
                                horizontalArrangement = Arrangement.spacedBy(spacingS()),
                                verticalArrangement = Arrangement.spacedBy(spacingS()),
                            ) {
                                val genreColors = listOf(
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.secondary,
                                    Color(0xFF5B8DEE),
                                    Color(0xFFE84090),
                                    Color(0xFFF0A040),
                                )
                                for ((i, genre) in state.genres.withIndex()) {
                                    val color = genreColors[i % genreColors.size]
                                    val genreCover = state.genreCovers[genre]
                                    Row(
                                        Modifier
                                            .border(1.dp, color.copy(alpha = 0.33f), RoundedCornerShape(50))
                                            .clip(RoundedCornerShape(50))
                                            .background(color.copy(alpha = 0.13f))
                                            .combinedClickable(
                                                onClick = { onGenreClick(genre) },
                                                onLongClick = {
                                                    coverEditTarget = HomeCoverEditTarget.Genre(
                                                        name = genre,
                                                        title = genre,
                                                        hasFixedCover = genreCover?.fixedCoverKind != null,
                                                    )
                                                },
                                            )
                                            .padding(
                                                start = spacingXS(),
                                                end = spacingS(),
                                                top = spacingXS(),
                                                bottom = spacingXS(),
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CollectionCoverArt(
                                            name = genre,
                                            fixedCoverKind = genreCover?.fixedCoverKind,
                                            fixedCoverValue = genreCover?.fixedCoverValue,
                                            derivedCoverArtIds = emptyList(),
                                            subject = CollectionCoverSubject.GENRE,
                                            skipDerived = true,
                                            decodeSize = 28.dp,
                                            modifier = Modifier
                                                .size(adp(22f))
                                                .clip(RoundedCornerShape(50)),
                                        )
                                        Spacer(Modifier.width(spacingXS()))
                                        Text(
                                            genre,
                                            color = color,
                                            fontSize = textBodyM(),
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ── Recently Added albums ──
                    if (recentAlbums.isNotEmpty()) {
                        item(contentType = "section_header") {
                            HomeSectionHeader(
                                title = "Recently Added",
                                leadingIcon = Icons.Default.NewReleases,
                                trailing = HomeSectionTrailing.SeeAll(
                                    onClick = onRecentlyAddedClick,
                                    contentDescription = "See all recently added",
                                ),
                            )
                        }
                        item(contentType = "row_recent") {
                            // Fixed ≤10 cards — plain Row avoids nested LazyRow Subcompose tax (Pass 7).
                            Row(
                                Modifier
                                    .padding(bottom = spacingM())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = spacingL()),
                                horizontalArrangement = Arrangement.spacedBy(spacingM()),
                            ) {
                                recentAlbums.forEach { album ->
                                    key(album.id) {
                                        val isActive =
                                            currentAlbumId != null && album.id == currentAlbumId && isPlaying
                                        AlbumCardDesign(
                                            album,
                                            isActive = isActive,
                                            scrollInProgress = scrollInProgress,
                                            decodeSize = cardDecode,
                                            downloadStatus =
                                                state.downloadStatusByAlbumId[album.id] ?: "none",
                                            onClick = { onAlbumClick(album.id) },
                                            onLongClick = { showAlbumSheet = album },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(contentType = "spacer") { Spacer(Modifier.height(spacingL())) }
                }
                } // PullToRefreshBox
            } // riding content Column
        }
    }

    // Long-press album action sheet
    showAlbumSheet?.let { album ->
        com.lucasdss.ftpmusic.app.ui.components.AlbumCardActionSheet(
            albumName = album.name,
            artistName = album.artist,
            trackCount = album.songCount ?: 0,
            onPlay = {
                showAlbumSheet = null
                viewModel.albumAction(album.id, "play", album.name)
            },
            onShuffle = {
                showAlbumSheet = null
                viewModel.albumAction(album.id, "shuffle", album.name)
            },
            onPlayNext = {
                showAlbumSheet = null
                viewModel.albumAction(album.id, "playnext", album.name)
            },
            onAddToQueue = {
                showAlbumSheet = null
                viewModel.albumAction(album.id, "queue", album.name)
            },
            onAddToPlaylist = {
                showAlbumSheet = null
                addAlbumToPlaylistId = album.id
            },
            onDownload = {
                showAlbumSheet = null
                viewModel.albumAction(album.id, "download", album.name)
            },
            onDismiss = { showAlbumSheet = null },
        )
    }

    addAlbumToPlaylistId?.let { albumId ->
        val pickerPlaylists by viewModel.pickerPlaylists.collectAsStateWithLifecycle()
        LaunchedEffect(albumId) { viewModel.loadPickerPlaylists() }
        com.lucasdss.ftpmusic.app.ui.playlist.AddToPlaylistPickerSheet(
            playlists = pickerPlaylists.map {
                com.lucasdss.ftpmusic.app.ui.playlist.PlaylistPickerItem(it.id, it.name, it.trackCount)
            },
            onPick = { playlistId ->
                viewModel.addAlbumTracksToPlaylist(albumId, playlistId)
                addAlbumToPlaylistId = null
            },
            onDismiss = { addAlbumToPlaylistId = null },
        )
    }

    // ── Overwrite Protection (Ask mode — Surprise Me / album sheet) ──
    val showOverwrite by viewModel.showOverwriteModal.collectAsStateWithLifecycle()
    if (showOverwrite) {
        com.lucasdss.ftpmusic.app.ui.components.OverwriteModal(
            contextName = "this",
            onKeepQueue = { viewModel.resolveOverwrite(false) },
            onClearAndPlay = { viewModel.resolveOverwrite(true) },
        )
    }
}

/** Trailing Home section action — only when wired to a real destination/effect. */
private sealed class HomeSectionTrailing {
    abstract val onClick: () -> Unit
    abstract val contentDescription: String
    abstract val icon: ImageVector

    data class Refresh(override val onClick: () -> Unit, override val contentDescription: String = "Refresh mixes") :
        HomeSectionTrailing() {
        override val icon: ImageVector = Icons.Default.Refresh
    }

    data class SeeAll(override val onClick: () -> Unit, override val contentDescription: String) :
        HomeSectionTrailing() {
        override val icon: ImageVector = Icons.Default.ChevronRight
    }
}

/**
 * Standard Home shelf header: leading category glyph tight to title;
 * optional trailing IconButton (Refresh / See-all chevron). ADR 0089.
 */
@Composable
private fun HomeSectionHeader(
    title: String,
    leadingIcon: ImageVector,
    trailing: HomeSectionTrailing? = null,
    textActionLabel: String? = null,
    onTextAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(
                start = spacingL(),
                end = spacingL(),
                top = spacing2XL(),
                bottom = spacingXS(),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            leadingIcon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(adp(16f)),
        )
        Spacer(Modifier.width(spacingXS()))
        Text(
            title,
            color = Color.White,
            fontSize = textHeadingM(),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (textActionLabel != null && onTextAction != null) {
            Text(
                textActionLabel,
                color = MaterialTheme.colorScheme.primary,
                fontSize = textLabelM(),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clickable(onClick = onTextAction)
                    .padding(horizontal = spacingS(), vertical = spacingXS())
                    .semantics { testTag = "home_daily_mixes_manage" },
            )
        }
        if (trailing != null) {
            IconButton(
                onClick = trailing.onClick,
                modifier = Modifier.size(adp(40f)),
            ) {
                Icon(
                    trailing.icon,
                    contentDescription = trailing.contentDescription,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(adp(18f)),
                )
            }
        }
    }
}

@Composable
private fun HomeStarredAlbumCard(
    album: AlbumEntity,
    decodeSize: androidx.compose.ui.unit.Dp,
    scrollInProgress: () -> Boolean,
    onClick: () -> Unit,
) {
    val scrolling = scrollInProgress()
    Column(Modifier.width(albumCardWidth()).clickable { onClick() }) {
        Box(
            Modifier
                .width(albumCardWidth())
                .aspectRatio(1f)
                .clip(RoundedCornerShape(cornerM()))
                .background(Color(0xFF1E1E1E)),
            contentAlignment = Alignment.Center,
        ) {
            val url = rememberPreferredCoverArt(
                coverArtId = album.coverArtUrl,
                artist = album.artist,
                album = album.name,
                size = with(LocalDensity.current) { decodeSize.roundToPx().coerceAtLeast(1) },
            )
            if (url != null) {
                CoverArtImage(
                    url = url,
                    contentDescription = album.name,
                    modifier = Modifier.fillMaxSize(),
                    fallbackArtist = album.artist,
                    fallbackAlbum = album.name,
                    decodeSize = decodeSize,
                    allowFallbackFetch = !scrolling,
                )
            } else {
                Icon(
                    Icons.Default.Album,
                    null,
                    tint = Color(0xFF444444),
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(Modifier.height(spacingBelowArt()))
        Text(
            album.name,
            color = Color.White,
            fontSize = textBodyM(),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            album.artist ?: "Unknown artist",
            color = LocalFtpColors.current.navUnselected,
            fontSize = textLabelM(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun AlbumCardDesign(
    album: Album,
    isActive: Boolean = false,
    scrollInProgress: () -> Boolean = { false },
    decodeSize: androidx.compose.ui.unit.Dp = albumCardWidth(),
    downloadStatus: String = "none",
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    val scrolling = scrollInProgress()
    Column(Modifier.width(albumCardWidth()).combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(
            Modifier
                .width(albumCardWidth())
                .aspectRatio(1f)
                .clip(RoundedCornerShape(cornerM()))
                .background(Color(0xFF1E1E1E)),
            contentAlignment = Alignment.Center,
        ) {
            val url = rememberPreferredCoverArt(
                coverArtId = album.coverArt,
                artist = album.artist,
                album = album.name,
                size = with(LocalDensity.current) { decodeSize.roundToPx().coerceAtLeast(1) },
            )
            if (url != null) {
                CoverArtImage(
                    url = url,
                    contentDescription = album.name,
                    modifier = Modifier.fillMaxSize(),
                    fallbackArtist = album.artist,
                    fallbackAlbum = album.name,
                    decodeSize = decodeSize,
                    allowFallbackFetch = !scrolling,
                )
            } else {
                Icon(Icons.Default.Album, null, tint = Color(0xFF444444), modifier = Modifier.size(36.dp))
            }
            // EQ overlay on active album — pause infinite anim while flinging (ADR-0102)
            if (isActive) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.4f)),
                    contentAlignment = Alignment.Center,
                ) {
                    ScrollAwareEqBars(scrollInProgress = scrolling)
                }
            }
            AlbumDownloadBadge(downloadStatus, Modifier.align(Alignment.BottomEnd).padding(4.dp))
        }
        Spacer(Modifier.height(spacingBelowArt()))
        if (album.rating != null && album.rating!! > 0) {
            StarRating(album.rating!!)
            Spacer(Modifier.height(4.dp))
        }
        Text(
            album.name,
            color = Color.White,
            fontSize = textBodyM(),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        album.artist?.let {
            Text(it, color = LocalFtpColors.current.muted, fontSize = textLabelM(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StarRating(rating: Int) {
    Row {
        for (i in 1..5) {
            Icon(
                imageVector = if (i <= rating) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = null,
                tint = if (i <= rating) MaterialTheme.colorScheme.primary else Color(0xFF444444),
                modifier = Modifier.size(iconMicro()),
            )
        }
    }
}

/**
 * Cover edit targets on Home — playlists + Daily Mixes only (albums intentionally
 * absent; album long-press opens [AlbumCardActionSheet]). ADR-0150.
 */
private sealed class HomeCoverEditTarget {
    abstract val title: String
    abstract val hasFixedCover: Boolean

    data class Mix(
        val id: Long,
        override val title: String,
        override val hasFixedCover: Boolean,
        val dominantGenre: String? = null,
    ) : HomeCoverEditTarget()

    data class Playlist(val id: String, override val title: String, override val hasFixedCover: Boolean) :
        HomeCoverEditTarget()

    data class Genre(val name: String, override val title: String, override val hasFixedCover: Boolean) :
        HomeCoverEditTarget()
}

private val HomeCoverEditTargetSaver = listSaver<HomeCoverEditTarget?, Any>(
    save = { target ->
        when (target) {
            is HomeCoverEditTarget.Mix -> listOf(
                "mix",
                target.id,
                target.title,
                target.hasFixedCover,
                target.dominantGenre.orEmpty(),
            )
            is HomeCoverEditTarget.Playlist -> listOf("pl", target.id, target.title, target.hasFixedCover)
            is HomeCoverEditTarget.Genre -> listOf("genre", target.name, target.title, target.hasFixedCover)
            null -> emptyList()
        }
    },
    restore = { list ->
        if (list.isEmpty()) return@listSaver null
        when (list[0] as String) {
            "mix" -> HomeCoverEditTarget.Mix(
                id = (list[1] as Number).toLong(),
                title = list[2] as String,
                hasFixedCover = list[3] as Boolean,
                dominantGenre = (list.getOrNull(4) as? String)?.takeIf { it.isNotBlank() },
            )

            "pl" -> HomeCoverEditTarget.Playlist(
                id = list[1] as String,
                title = list[2] as String,
                hasFixedCover = list[3] as Boolean,
            )

            "genre" -> HomeCoverEditTarget.Genre(
                name = list[1] as String,
                title = list[2] as String,
                hasFixedCover = list[3] as Boolean,
            )

            else -> null
        }
    },
)

@Composable
private fun GenreMixCard(
    mix: com.lucasdss.ftpmusic.app.ui.library.MixCard,
    onClick: () -> Unit,
    onLongClickCover: () -> Unit = {},
    modifier: Modifier = Modifier,
    decodeSize: androidx.compose.ui.unit.Dp = albumCardWidth(),
) {
    // Clip art Box only — Column clip cut title first glyph against cornerM arc.
    Column(modifier.width(albumCardWidth())) {
        // Single primary cover on Home LazyRow — 4-tile montage binds 4×
        // resolver + Coil and stalls horizontal fling (HOME_SCROLL_PERF).
        CollectionCoverArt(
            name = mix.name,
            fixedCoverKind = mix.fixedCoverKind,
            fixedCoverValue = mix.fixedCoverValue,
            derivedCoverArtIds = mix.coverArts,
            primaryArtist = mix.primaryArtist,
            primaryAlbum = mix.primaryAlbum,
            subject = CollectionCoverSubject.MIX,
            dominantGenre = mix.recipeGenres.firstOrNull { it.isNotBlank() },
            decodeSize = decodeSize,
            contentDescription = "${mix.name} cover. Long-press to edit.",
            modifier = Modifier
                .width(albumCardWidth())
                .aspectRatio(1f)
                .clip(RoundedCornerShape(cornerM()))
                .combinedClickable(onClick = onClick, onLongClick = onLongClickCover),
        )
        Spacer(Modifier.height(spacingBelowArt()))
        Text(
            mix.name,
            color = Color.White,
            fontSize = textBodyM(),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(onClick = onClick),
        )
    }
}

/** Detail-screen tile. [size] is the server decode edge; the hero is full-bleed. */
@Composable
internal fun GenreMixCoverImage(coverArtId: String, modifier: Modifier, size: Int = 480) {
    val url = rememberPreferredCoverArt(
        coverArtId = coverArtId,
        artist = null,
        album = null,
        size = size,
    )
    if (url != null) {
        CoverArtImage(
            url = url,
            contentDescription = null,
            modifier = modifier,
        )
    } else {
        Box(modifier.background(Color(0xFF1A1A1A)))
    }
}

/** Square playlist card for the Home Playlists row — same art size as the
 *  Daily Mix cards (albumCardWidth()): single primary cover (fling-cheap),
 *  teal synced check, track count. */
@Composable
private fun HomePlaylistCard(
    playlist: PlaylistView,
    montageCovers: List<String>,
    onClick: () -> Unit,
    onLongClickCover: () -> Unit = {},
    decodeSize: androidx.compose.ui.unit.Dp = albumCardWidth(),
) {
    Column(Modifier.width(albumCardWidth())) {
        CollectionCoverArt(
            name = playlist.name,
            fixedCoverKind = playlist.fixedCoverKind,
            fixedCoverValue = playlist.fixedCoverValue,
            derivedCoverArtIds = montageCovers,
            serverCoverArtId = playlist.coverArt,
            primaryArtist = playlist.primaryArtist,
            primaryAlbum = playlist.primaryAlbum,
            subject = CollectionCoverSubject.PLAYLIST,
            decodeSize = decodeSize,
            contentDescription = "${playlist.name} cover. Long-press to edit.",
            modifier = Modifier
                .width(albumCardWidth())
                .aspectRatio(1f)
                .clip(RoundedCornerShape(10.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClickCover),
        )
        Spacer(Modifier.height(spacingBelowArt()))
        Column(Modifier.clickable(onClick = onClick)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(10.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    playlist.name,
                    color = Color.White,
                    fontSize = textBodyM(),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "${playlist.trackCount} track${if (playlist.trackCount == 1) "" else "s"}",
                color = LocalFtpColors.current.navUnselected,
                fontSize = textLabelM(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Compact pill card for the Home Favorite Radio row: 40dp icon tile, name,
 *  teal "Live" badge. Tapping plays the station. */
@Composable
private fun HomeRadioPill(name: String, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(cornerM()))
            .background(LocalFtpColors.current.surface)
            .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(cornerM()))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1E1E1E)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.SettingsInputAntenna, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.width(88.dp)) {
            Text(
                name,
                color = Color.White,
                fontSize = textBodyM(),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.SettingsInputAntenna, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(9.dp))
                Spacer(Modifier.width(4.dp))
                Text("Live", color = LocalFtpColors.current.navUnselected, fontSize = textMicro())
            }
        }
    }
}

@Composable
private fun TrackRow(
    track: TrackEntity,
    albumCoverArtId: String?,
    isActive: Boolean = false,
    isLiked: Boolean = false,
    isDisliked: Boolean = false,
    onToggleLike: (() -> Unit)? = null,
    onToggleDislike: (() -> Unit)? = null,
    onTrackClick: ((TrackEntity) -> Unit)? = null,
) {
    val ds = downloadStatus(track.isDownloaded, false, track.cachedFilePath != null)
    SongListRow(
        title = track.title,
        subtitle = track.artist,
        isActive = isActive,
        downloadStatus = ds,
        durationLabel = track.durationSeconds?.let { formatSongDuration(it) },
        isLiked = if (onToggleLike != null) isLiked else null,
        isDisliked = if (onToggleDislike != null) isDisliked else null,
        onLike = onToggleLike,
        onDislike = onToggleDislike,
        onClick = onTrackClick?.let { handler -> { handler(track) } },
        modifier = Modifier.padding(horizontal = spacingL(), vertical = 10.dp),
        leadingContent = {
            Box(
                Modifier.size(iconLarge()).clip(RoundedCornerShape(cornerS())),
                contentAlignment = Alignment.Center,
            ) {
                val resolvedUrl = rememberPreferredCoverArt(
                    coverArtId = albumCoverArtId,
                    artist = track.artist,
                    album = null,
                    size = 120,
                )
                if (resolvedUrl != null) {
                    CoverArtImage(
                        url = resolvedUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        decodeSize = iconLarge(),
                    )
                } else {
                    Box(Modifier.fillMaxSize().background(Color(0xFF1E1E1E)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.MusicNote, null, tint = LocalFtpColors.current.navUnselected, modifier = Modifier.size(iconSmall()))
                    }
                }
            }
        },
    )
}

private data class Quadruple(val first: ImageVector, val second: String, val third: String)
