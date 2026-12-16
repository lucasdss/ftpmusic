package com.lucasdss.ftpmusic.app.ui.artist

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import com.lucasdss.ftpmusic.app.data.model.Album
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.data.sort.ArtistSongsMode
import com.lucasdss.ftpmusic.app.data.sort.ArtistSongsSort
import com.lucasdss.ftpmusic.app.playback.PlaybackViewModel
import com.lucasdss.ftpmusic.app.util.TextHtml
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.components.AlbumDownloadBadge
import com.lucasdss.ftpmusic.app.ui.components.CoverArtImage
import com.lucasdss.ftpmusic.app.ui.components.DetailActionRow
import com.lucasdss.ftpmusic.app.ui.components.DetailBackButton
import com.lucasdss.ftpmusic.app.ui.components.DownloadDot
import com.lucasdss.ftpmusic.app.ui.components.FavoriteThumbButton
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.OverwriteBehaviorOption
import com.lucasdss.ftpmusic.app.ui.components.ScrollToNowPlayingEffect
import com.lucasdss.ftpmusic.app.ui.components.SegmentedChip
import com.lucasdss.ftpmusic.app.ui.components.SegmentedChipRow
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackSheet
import com.lucasdss.ftpmusic.app.ui.components.SongListLeadingCover
import com.lucasdss.ftpmusic.app.ui.components.SongListRow
import com.lucasdss.ftpmusic.app.ui.components.downloadStatus
import com.lucasdss.ftpmusic.app.ui.components.formatSongDuration
import com.lucasdss.ftpmusic.app.ui.components.indexOfTrackId
import com.lucasdss.ftpmusic.app.ui.components.rememberAppHeaderScrollState
import com.lucasdss.ftpmusic.app.ui.components.resolveLazyIndex
import com.lucasdss.ftpmusic.app.ui.art.ArtBackdrop
import com.lucasdss.ftpmusic.app.ui.art.rememberCoverSchemeFromUrl
import com.lucasdss.ftpmusic.app.ui.library.rememberCoverArtUrl
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    artistId: String = "",
    onAlbumClick: (String) -> Unit = {},
    onArtistClick: (String) -> Unit = {},
    onBack: () -> Unit = {},
    currentTrackId: String? = null,
    isPlaying: Boolean = false,
    viewModel: ArtistDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val toast by viewModel.toast.collectAsStateWithLifecycle()
    LaunchedEffect(artistId) { viewModel.loadArtist(artistId) }

    // Fetch + display artist art (iTunes fallback cached on disk)
    val context = LocalContext.current
    LaunchedEffect(toast) {
        toast?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }
    var artistArtUrl by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.name) {
        if (state.name.isNotEmpty()) {
            CoverArtFallbackService.getInstance(context).fetchArtistArt(state.name).collect { url ->
                artistArtUrl = url
            }
        }
    }

    if (state.isLoading && state.albums.isEmpty() && state.tracks.isEmpty() && state.error == null) {
        Box(Modifier.fillMaxSize().background(LocalFtpColors.current.background), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        return
    }
    if (state.error != null && state.albums.isEmpty() && state.tracks.isEmpty()) {
        Box(Modifier.fillMaxSize().background(LocalFtpColors.current.background)) {
            DetailBackButton(onBack = onBack)
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = spacing2XL()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(state.error ?: "Couldn't load artist", color = Color.White)
                Spacer(Modifier.height(spacingM()))
                TextButton(onClick = { viewModel.loadArtist(artistId) }) {
                    Text("Retry", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        return
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var showArtistSheet by remember { mutableStateOf(false) }
    var showTrackSheet by remember { mutableStateOf<Int?>(null) }
    var shareTrack by remember { mutableStateOf<Track?>(null) }
    var showBioSheet by remember { mutableStateOf(false) }
    var showPlaylistPicker by remember { mutableStateOf(false) }
    var playlistTrackIds by remember { mutableStateOf(emptyList<String>()) }
    val playbackViewModel: PlaybackViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    )
    val scope = rememberCoroutineScope()
    val chromeScroll = rememberAppHeaderScrollState()
    val density = LocalDensity.current
    LaunchedEffect(artistId) { chromeScroll.resetExpanded() }

    val coverScheme = rememberCoverSchemeFromUrl(
        scope = "artist|$artistId",
        artId = artistId,
        imageUrl = artistArtUrl,
    )
    ArtBackdrop(scheme = coverScheme) {
        // ADR-0187: hero joins collapsing chrome; only TabRow stays pinned. Floating
        // back stays hittable after art scrolls away (uno-reverse: always-on overlay).
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .nestedScroll(chromeScroll.nestedScrollConnection),
            ) {
                // NavHost / ADR-0107 pattern: measure chrome unbounded so
                // onSizeChanged never sees the clipped visible height (avoids
                // headerHeightPx ratcheting down while collapsing).
                val chromeMeasured = chromeScroll.headerHeightPx > 0f
                Box(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (chromeMeasured) {
                                Modifier
                                    .height(with(density) { chromeScroll.visibleHeightPx.toDp() })
                                    .clipToBounds()
                            } else {
                                Modifier
                            },
                        )
                        .testTag("artist_collapsing_chrome"),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.Top, unbounded = true)
                            .onSizeChanged { chromeScroll.updateHeaderHeight(it.height.toFloat()) }
                            .graphicsLayer {
                                if (chromeMeasured) translationY = -chromeScroll.offsetPx
                            },
                    ) {
                        // Hero — square Mix parity; scrolls away with chrome (ADR-0188).
                        val showAbout = ArtistBioUi.shouldShowAbout(
                            state.biography,
                            state.publicRating,
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .semantics { testTag = "artist_detail_cover_art" },
                        ) {
                            if (artistArtUrl != null) {
                                AsyncImage(
                                    model = artistArtUrl,
                                    contentDescription = state.name,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                            } else {
                                Box(
                                    Modifier.fillMaxSize().background(Color(0xFF1E1E1E)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Default.Person,
                                        null,
                                        tint = Color(0xFF444444),
                                        modifier = Modifier.size(iconLarge()),
                                    )
                                }
                            }
                            // Bottom band only — square stays visible; title readable (Mix parity).
                            Box(
                                Modifier.fillMaxSize().background(
                                    Brush.verticalGradient(
                                        colorStops = arrayOf(
                                            0.0f to Color.Transparent,
                                            0.62f to Color.Transparent,
                                            1.0f to LocalFtpColors.current.background.copy(alpha = 0.94f),
                                        ),
                                    ),
                                ),
                            )
                            Row(
                                Modifier.align(Alignment.TopEnd).padding(spacingL()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FavoriteThumbButton(
                                    icon = Icons.Filled.ThumbUp,
                                    active = state.artistId in state.likedArtistIds,
                                    contentDescription = if (state.artistId in state.likedArtistIds) {
                                        "Unlike artist"
                                    } else {
                                        "Like artist"
                                    },
                                    onClick = { viewModel.toggleArtistLike(state.artistId) },
                                )
                                FavoriteThumbButton(
                                    icon = Icons.Filled.ThumbDown,
                                    active = state.artistId in state.dislikedArtistIds,
                                    activeTint = Color(0xFFE84040),
                                    contentDescription = if (state.artistId in state.dislikedArtistIds) {
                                        "Remove dislike"
                                    } else {
                                        "Dislike artist"
                                    },
                                    onClick = { viewModel.toggleArtistDislike(state.artistId) },
                                )
                            }
                            Column(
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .fillMaxWidth()
                                    .padding(
                                        start = spacingXL(),
                                        end = if (showAbout) adp(88f) else spacingXL(),
                                        top = spacingL(),
                                        bottom = spacingL(),
                                    ),
                            ) {
                                Text(
                                    state.name.ifEmpty { "Artist" },
                                    color = Color.White,
                                    fontSize = textDisplay(),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    Modifier.padding(top = spacingXS()),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "${state.albums.size} albums",
                                        color = coverScheme.onBgSecondary,
                                        fontSize = textLabelM(),
                                    )
                                    if (state.albums.isNotEmpty() && state.tracks.isNotEmpty()) {
                                        Text(
                                            " · ",
                                            color = coverScheme.onBgSecondary.copy(alpha = 0.5f),
                                            fontSize = textLabelM(),
                                        )
                                    }
                                    if (state.tracks.isNotEmpty()) {
                                        Text(
                                            "${state.tracks.size} tracks",
                                            color = coverScheme.onBgSecondary,
                                            fontSize = textLabelM(),
                                        )
                                    }
                                }
                            }
                            if (showAbout) {
                                Text(
                                    text = stringResource(R.string.artist_about),
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = textLabelM(),
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(end = spacingXL(), bottom = spacingL())
                                        .minimumInteractiveComponentSize()
                                        .testTag("artist_about")
                                        .semantics { role = Role.Button }
                                        .clickable { showBioSheet = true },
                                )
                            }
                        }
                        // Play All only — order from Settings (ADR-0141); no artist Shuffle chrome
                        DetailActionRow(
                            playLabel = "Play All",
                            onPlay = { viewModel.playAll() },
                            onShuffle = null,
                            onMore = { showArtistSheet = true },
                            enabled = state.tracks.isNotEmpty() && !state.isPreparingPlay,
                        )
                        if (state.showAddDesired) {
                            TextButton(
                                onClick = { viewModel.toggleDesired() },
                                modifier = Modifier
                                    .padding(horizontal = spacingL())
                                    .testTag("artist_add_desired"),
                            ) {
                                Text(
                                    if (state.isDesired) "Remove from Desired" else "Add to Desired",
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        // Similar artists (last.fm)
                        if (state.similarArtists.isNotEmpty()) {
                            Text(
                                "Similar Artists",
                                color = Color(0xFF888888),
                                fontSize = textLabelM(),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = spacingL(), vertical = 2.dp),
                            )
                            LazyRow(
                                Modifier.fillMaxWidth().padding(horizontal = spacingL()),
                                contentPadding = PaddingValues(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                itemsIndexed(
                                    state.similarArtists,
                                    key = { _, sa -> sa.mbid?.takeIf { it.isNotBlank() } ?: sa.name },
                                ) { _, sa ->
                                    Column(
                                        Modifier.clickable {
                                            viewModel.resolveSimilarArtist(sa.name) { resolvedId ->
                                                if (resolvedId != null) {
                                                    onArtistClick(resolvedId)
                                                } else {
                                                    android.widget.Toast.makeText(
                                                        context,
                                                        "“${sa.name}” not in your library",
                                                        android.widget.Toast.LENGTH_SHORT,
                                                    ).show()
                                                }
                                            }
                                        }.width(64.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Box(
                                            Modifier.size(52.dp).clip(CircleShape).background(Color(0xFF1E1E2E)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                sa.name.take(1).uppercase(),
                                                color = MaterialTheme.colorScheme.primary,
                                                fontSize = textHeadingL(),
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            sa.name,
                                            color = Color.White,
                                            fontSize = textLabelM(),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                // Tab row pinned — Albums first (market discography-led); Songs = full catalog
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("artist_tab_row"),
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = {
                            Text(
                                "Albums",
                                fontSize = textBodyM(),
                                fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Medium,
                                color = if (selectedTab == 0) MaterialTheme.colorScheme.primary else Color(0xFF888888),
                            )
                        },
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = {
                            Text(
                                "Songs",
                                fontSize = textBodyM(),
                                fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Medium,
                                color = if (selectedTab == 1) MaterialTheme.colorScheme.primary else Color(0xFF888888),
                            )
                        },
                    )
                }
                // Tab content — weight(1f) bounds the inner LazyColumn/Grid
                Box(Modifier.weight(1f)) {
                    if (selectedTab == 0) {
                        AlbumsTab(state = state, viewModel = viewModel, onAlbumClick = onAlbumClick)
                    } else {
                        TracksTab(
                            state = state,
                            viewModel = viewModel,
                            onTrackMenu = { showTrackSheet = it },
                            currentTrackId = currentTrackId,
                            isPlaying = isPlaying,
                        )
                    }
                }
            }

            DetailBackButton(
                onBack = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .zIndex(1f),
            )

            val aboutEligible = ArtistBioUi.shouldShowAbout(state.biography, state.publicRating)
            if (showBioSheet && aboutEligible) {
                ArtistAboutSheet(
                    artistName = state.name.ifEmpty { "Artist" },
                    biography = state.biography?.takeIf { it.isNotBlank() },
                    publicRating = state.publicRating,
                    publicRatingVotes = state.publicRatingVotes,
                    onDismiss = { showBioSheet = false },
                )
            } else if (showBioSheet) {
                LaunchedEffect(Unit) { showBioSheet = false }
            }

            // ═══ Artist Action Sheet ═══
            if (showArtistSheet) {
                val catalogCount = state.catalogTrackCount.takeIf { it > 0 } ?: state.tracks.size
                ArtistActionSheet(
                    trackCount = catalogCount,
                    onPlayNextAll = {
                        viewModel.playNextAll()
                        android.widget.Toast.makeText(
                            context,
                            "Playing next",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        showArtistSheet = false
                    },
                    onAddAllToQueue = {
                        viewModel.addAllToQueue()
                        android.widget.Toast.makeText(
                            context,
                            "$catalogCount tracks added to queue",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        showArtistSheet = false
                    },
                    onAddAllToPlaylist = {
                        showArtistSheet = false
                        scope.launch {
                            val ids = viewModel.catalogTrackIds()
                            if (ids.isEmpty()) return@launch
                            playlistTrackIds = ids
                            showPlaylistPicker = true
                        }
                    },
                    onDownloadAll = {
                        viewModel.downloadAll()
                        showArtistSheet = false
                    },
                    onDismiss = { showArtistSheet = false },
                )
            }

            // ═══ Track Action Sheet ═══
            showTrackSheet?.let { idx ->
                val track = state.tracks.getOrNull(idx) ?: return@let
                ArtistTrackActionSheet(
                    track = track,
                    onAddToQueue = {
                        val url = viewModel.buildStreamUrl(track.id)
                        viewModel.addToQueueTrack(track, url)
                        android.widget.Toast.makeText(
                            context,
                            "Added to queue",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        showTrackSheet = null
                    },
                    onPlayNext = {
                        val url = viewModel.buildStreamUrl(track.id)
                        viewModel.playNextTrack(track, url)
                        android.widget.Toast.makeText(
                            context,
                            "Playing next",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                        showTrackSheet = null
                    },
                    onAddToPlaylist = {
                        playlistTrackIds = listOf(track.id)
                        showPlaylistPicker = true
                        showTrackSheet = null
                    },
                    onDownload = {
                        viewModel.downloadTrack(track)
                        showTrackSheet = null
                    },
                    onShare = {
                        shareTrack = track
                        showTrackSheet = null
                    },
                    onDismiss = { showTrackSheet = null },
                )
            }

            shareTrack?.let { track ->
                ShareTrackSheet(
                    title = track.title,
                    artist = track.artist,
                    onConfirm = { action, onComplete ->
                        when (action) {
                            is ShareTrackAction.Link -> {
                                playbackViewModel.shareTrack(
                                    context,
                                    track.id,
                                    track.title,
                                    track.artist,
                                    action.expiresAtMs,
                                )
                                onComplete()
                            }
                            ShareTrackAction.ShareFile -> {
                                playbackViewModel.shareTrackFile(
                                    context,
                                    track.id,
                                    track.title,
                                    track.artist,
                                    onComplete,
                                )
                            }
                            ShareTrackAction.SaveToDownloads -> {
                                playbackViewModel.saveTrackToDownloads(
                                    context,
                                    track.id,
                                    track.title,
                                    track.artist,
                                    onComplete,
                                )
                            }
                        }
                    },
                    onDismiss = { shareTrack = null },
                )
            }

            // ═══ Playlist Picker ═══
            if (showPlaylistPicker) {
                val playlists by viewModel.playlists.collectAsStateWithLifecycle()
                LaunchedEffect(showPlaylistPicker) { viewModel.loadPlaylists() }
                com.lucasdss.ftpmusic.app.ui.playlist.AddToPlaylistPickerSheet(
                    playlists = playlists.map {
                        com.lucasdss.ftpmusic.app.ui.playlist.PlaylistPickerItem(it.id, it.name, it.trackCount)
                    },
                    onPick = { plId ->
                        viewModel.addToPlaylist(plId, playlistTrackIds)
                        showPlaylistPicker = false
                        playlistTrackIds = emptyList()
                    },
                    onDismiss = {
                        showPlaylistPicker = false
                        playlistTrackIds = emptyList()
                    },
                )
            }
        }
    }
    val showOverwrite by viewModel.showOverwriteModal.collectAsStateWithLifecycle()
    if (showOverwrite) {
        com.lucasdss.ftpmusic.app.ui.components.OverwriteModal(
            contextName = state.name.ifBlank { "this artist" },
            onKeepQueue = { viewModel.resolveOverwrite(false) },
            onClearAndPlay = { viewModel.resolveOverwrite(true) },
        )
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun TracksTab(
    state: ArtistDetailState,
    viewModel: ArtistDetailViewModel,
    onTrackMenu: (Int) -> Unit,
    currentTrackId: String? = null,
    isPlaying: Boolean = false,
) {
    val listState = rememberLazyListState(
        cacheWindow = LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.2f),
    )
    var showSortSheet by remember { mutableStateOf(false) }
    // A sort change replaces the whole list; start from the top.
    LaunchedEffect(state.songsSort) { listState.scrollToItem(0) }
    val autoCenter = LocalListChromePrefs.current.autoCenterNowPlaying
    val trackIds = remember(state.tracks) { state.tracks.map { it.id } }
    val nowPlayingLazyIndex = remember(trackIds, currentTrackId) {
        resolveLazyIndex(headerCount = 0, trackIndex = indexOfTrackId(trackIds, currentTrackId))
    }
    ScrollToNowPlayingEffect(
        enabled = autoCenter && state.tracks.isNotEmpty(),
        listState = listState,
        targetLazyIndex = nowPlayingLazyIndex,
        scrollKey = currentTrackId,
        onlyIfNotVisible = true,
    )
    Column(Modifier.fillMaxSize()) {
        ArtistSongsSortBar(
            sort = state.songsSort,
            onClick = { showSortSheet = true },
        )
        val miniBottomPad = LocalMiniPlayerBottomContentPadding.current
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = spacingXL()),
            contentPadding = PaddingValues(
                top = spacingS(),
                bottom = spacingS() + miniBottomPad,
            ),
        ) {
            itemsIndexed(
                state.tracks,
                key = { _, track -> track.id },
                contentType = { _, _ -> "song" },
            ) { index, track ->
                val isActive = currentTrackId != null && track.id == currentTrackId && isPlaying
                TrackRow(
                    track = track,
                    isActive = isActive,
                    onClick = { viewModel.playTrack(index) },
                    onLongClick = { onTrackMenu(index) },
                    isLiked = track.id in state.likedTrackIds,
                    isDisliked = track.id in state.dislikedTrackIds,
                    onToggleLike = { viewModel.toggleTrackLike(track.id) },
                    onToggleDislike = { viewModel.toggleTrackDislike(track.id) },
                    downloadStatus = downloadStatus(
                        viewModel.isDownloaded(track.id),
                        viewModel.isQueued(track.id),
                        viewModel.isCached(track.id),
                    ),
                )
            }
            if (state.isLoadingSongs && state.tracks.isEmpty()) {
                item(key = "songs-loading") {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
            // Load-more trigger: when near the end, fetch the next page
            if (state.hasMoreTracks) {
                item(key = "load-more") {
                    LaunchedEffect(state.tracks.size) { viewModel.loadMoreTracks() }
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.isLoadingMoreTracks) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text("Loading more...", color = Color(0xFF666666), fontSize = textLabelM())
                        }
                    }
                }
            } else if (state.tracks.isEmpty() && !state.isLoadingSongs) {
                item(key = "songs_empty", contentType = "empty") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                        Text("No tracks found", color = Color(0xFF666666), fontSize = textBodyM())
                    }
                }
            }
        }
    }
    if (showSortSheet) {
        ArtistSongsSortSheet(
            sort = state.songsSort,
            onSelect = { viewModel.setSongsSort(it) },
            onDismiss = { showSortSheet = false },
        )
    }
}

/** Compact Songs sort trigger — opens [ArtistSongsSortSheet]. */
@Composable
private fun ArtistSongsSortBar(sort: ArtistSongsSort, onClick: () -> Unit) {
    val summary = artistSongsSortSummary(sort)
    val cd = stringResource(R.string.artist_songs_sort_button_cd, summary)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingXL(), vertical = spacingXS())
            .clip(RoundedCornerShape(cornerS()))
            .clickable(onClick = onClick)
            .testTag("artist_songs_sort_button")
            .semantics { contentDescription = cd },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.AutoMirrored.Filled.Sort,
            contentDescription = null,
            tint = Color(0xFF888888),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            summary,
            color = MaterialTheme.colorScheme.primary,
            fontSize = textLabelM(),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtistAboutSheet(
    artistName: String,
    biography: String?,
    publicRating: Double?,
    publicRatingVotes: Int?,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
        modifier = Modifier.testTag("artist_biography_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .ftpSheetBody()
                .verticalScroll(rememberScrollState()),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(Modifier.width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444)))
            }
            Text(
                stringResource(R.string.artist_bio_sheet_title, artistName),
                color = Color.White,
                fontSize = textHeadingS(),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(horizontal = spacingL(), vertical = spacingM())
                    .testTag("artist_biography_sheet_title"),
            )
            publicRating?.let { rating ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacingL())
                        .padding(bottom = spacingS())
                        .testTag("artist_about_sheet_rating"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "★ %.1f".format(rating),
                        color = Color(0xFFFFC107),
                        fontSize = textLabelM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                    publicRatingVotes?.let { votes ->
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.artist_about_rating_votes, votes),
                            color = Color(0xFF666666),
                            fontSize = textLabelM(),
                        )
                    }
                }
            }
            TextHtml.sanitizeBiography(biography)?.let { bio ->
                Text(
                    bio,
                    color = Color(0xFFCCCCCC),
                    fontSize = textBodyM(),
                    modifier = Modifier
                        .padding(horizontal = spacingL())
                        .testTag("artist_biography_sheet_body"),
                )
            }
            Text(
                stringResource(R.string.artist_bio_source),
                color = Color(0xFF666666),
                fontSize = textLabelM(),
                modifier = Modifier
                    .padding(horizontal = spacingL(), vertical = spacingM())
                    .testTag("artist_biography_sheet_source"),
            )
        }
    }
}

@Composable
private fun artistSongsSortSummary(sort: ArtistSongsSort): String = stringResource(
    when (sort) {
        ArtistSongsSort.PLAY_COUNT_DESC -> R.string.artist_songs_sort_summary_play_count_desc
        ArtistSongsSort.PLAY_COUNT_ASC -> R.string.artist_songs_sort_summary_play_count_asc
        ArtistSongsSort.RANDOM -> R.string.artist_songs_sort_summary_random
        ArtistSongsSort.ALBUM_NAME_ASC -> R.string.artist_songs_sort_summary_album_name_asc
        ArtistSongsSort.ALBUM_NAME_DESC -> R.string.artist_songs_sort_summary_album_name_desc
        ArtistSongsSort.ALBUM_YEAR_ASC -> R.string.artist_songs_sort_summary_album_year_asc
        ArtistSongsSort.ALBUM_YEAR_DESC -> R.string.artist_songs_sort_summary_album_year_desc
        ArtistSongsSort.TRACK_NAME_ASC -> R.string.artist_songs_sort_summary_track_name_asc
        ArtistSongsSort.TRACK_NAME_DESC -> R.string.artist_songs_sort_summary_track_name_desc
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistSongsSortSheet(sort: ArtistSongsSort, onSelect: (ArtistSongsSort) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .verticalScroll(rememberScrollState())
                .testTag("artist_songs_sort_sheet"),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(Modifier.width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444)))
            }
            Text(
                stringResource(R.string.artist_songs_sort_title),
                color = Color.White,
                fontSize = textHeadingS(),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
            )
            val modes = listOf(
                ArtistSongsMode.PLAY_COUNT,
                ArtistSongsMode.RANDOM,
                ArtistSongsMode.ALBUM_NAME,
                ArtistSongsMode.ALBUM_YEAR,
                ArtistSongsMode.TRACK_NAME,
            )
            modes.forEach { mode ->
                val natural = ArtistSongsSort.natural(mode)
                val selected = sort.mode == mode
                Box(Modifier.testTag("artist_songs_sort_${natural.key}")) {
                    OverwriteBehaviorOption(
                        label = stringResource(artistSongsModeLabel(mode)),
                        subtitle = stringResource(artistSongsModeSubtitle(mode)),
                        selected = selected,
                        // Re-selecting Random passes RANDOM again so the VM reshuffles.
                        onClick = { onSelect(if (selected) sort else natural) },
                    )
                }
                if (selected && sort.supportsDirection) {
                    SegmentedChipRow {
                        DirectionChip(
                            label = stringResource(artistSongsDirectionLabel(mode, ascending = true)),
                            selected = sort.ascending,
                            tag = "artist_songs_sort_dir_asc",
                            onClick = { onSelect(sort.withAscending(true)) },
                            modifier = Modifier.weight(1f),
                        )
                        DirectionChip(
                            label = stringResource(artistSongsDirectionLabel(mode, ascending = false)),
                            selected = !sort.ascending,
                            tag = "artist_songs_sort_dir_desc",
                            onClick = { onSelect(sort.withAscending(false)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DirectionChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SegmentedChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier.testTag(tag),
    )
}

private fun artistSongsModeLabel(mode: ArtistSongsMode): Int = when (mode) {
    ArtistSongsMode.PLAY_COUNT -> R.string.artist_songs_sort_play_count
    ArtistSongsMode.RANDOM -> R.string.artist_songs_sort_random
    ArtistSongsMode.ALBUM_NAME -> R.string.artist_songs_sort_album_name
    ArtistSongsMode.ALBUM_YEAR -> R.string.artist_songs_sort_album_year
    ArtistSongsMode.TRACK_NAME -> R.string.artist_songs_sort_track_name
}

private fun artistSongsModeSubtitle(mode: ArtistSongsMode): Int = when (mode) {
    ArtistSongsMode.PLAY_COUNT -> R.string.artist_songs_sort_play_count_sub
    ArtistSongsMode.RANDOM -> R.string.artist_songs_sort_random_sub
    ArtistSongsMode.ALBUM_NAME -> R.string.artist_songs_sort_album_name_sub
    ArtistSongsMode.ALBUM_YEAR -> R.string.artist_songs_sort_album_year_sub
    ArtistSongsMode.TRACK_NAME -> R.string.artist_songs_sort_track_name_sub
}

private fun artistSongsDirectionLabel(mode: ArtistSongsMode, ascending: Boolean): Int = when (mode) {
    ArtistSongsMode.PLAY_COUNT ->
        if (ascending) R.string.artist_songs_sort_least_played else R.string.artist_songs_sort_most_played

    ArtistSongsMode.ALBUM_YEAR ->
        if (ascending) R.string.artist_songs_sort_oldest else R.string.artist_songs_sort_newest

    else -> if (ascending) R.string.artist_songs_sort_az else R.string.artist_songs_sort_za
}

@Composable
private fun TrackRow(
    track: Track,
    isActive: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    isLiked: Boolean,
    isDisliked: Boolean,
    onToggleLike: () -> Unit,
    onToggleDislike: () -> Unit,
    downloadStatus: String = "none",
) {
    val coverUrl = rememberCoverArtUrl(track.coverArt, 48)
    SongListRow(
        title = track.title,
        subtitle = track.artist,
        isActive = isActive,
        downloadStatus = downloadStatus,
        durationLabel = track.duration?.let { formatSongDuration(it) },
        isLiked = isLiked,
        isDisliked = isDisliked,
        onLike = onToggleLike,
        onDislike = onToggleDislike,
        onMore = onLongClick,
        onClick = onClick,
        onLongClick = onLongClick,
        // Horizontal pad comes from the songs LazyColumn (spacingXL); vertical matches Mix/Album.
        modifier = Modifier.padding(vertical = spacingM()),
        leadingContent = {
            SongListLeadingCover(
                coverUrl = coverUrl,
                isActive = isActive,
                contentDescription = track.title,
            )
        },
    )
}

// ─── Artist Action Sheet ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistActionSheet(
    trackCount: Int,
    onPlayNextAll: () -> Unit,
    onAddAllToQueue: () -> Unit,
    onAddAllToPlaylist: () -> Unit,
    onDownloadAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .verticalScroll(rememberScrollState()),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(Modifier.width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444)))
            }
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Artist · $trackCount tracks", color = Color(0xFF888888), fontSize = textLabelM())
            }
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )
            ArtistSheetAction(
                "Play Next",
                "Insert $trackCount tracks after current",
                Icons.Default.ArrowUpward,
                MaterialTheme.colorScheme.primary,
                onPlayNextAll,
            )
            ArtistSheetAction(
                "Add to Queue",
                "Append $trackCount tracks",
                Icons.AutoMirrored.Filled.QueueMusic,
                Color(0xFF5B8DEE),
                onAddAllToQueue,
            )
            ArtistSheetAction(
                "Add to Playlist",
                "Save artist tracks to a playlist",
                Icons.AutoMirrored.Filled.PlaylistAdd,
                MaterialTheme.colorScheme.secondary,
                onAddAllToPlaylist,
            )
            ArtistSheetAction(
                "Download All",
                "Save all tracks offline",
                Icons.Default.Download,
                Color(0xFF888888),
                onDownloadAll,
            )
        }
    }
}

// ─── Artist Track Action Sheet ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistTrackActionSheet(
    track: Track,
    onAddToQueue: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .verticalScroll(rememberScrollState()),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(Modifier.width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444)))
            }
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                val coverUrl = rememberCoverArtUrl(track.coverArt, 120)
                if (coverUrl != null) {
                    AsyncImage(
                        model = coverUrl,
                        contentDescription = null,
                        modifier = Modifier.size(iconLarge()).clip(RoundedCornerShape(cornerS())),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(
                        Modifier.size(iconLarge()).clip(RoundedCornerShape(cornerS())).background(Color(0xFF1E1E1E)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.MusicNote, null, tint = LocalFtpColors.current.navUnselected, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        track.title,
                        color = Color.White,
                        fontSize = textHeadingS(),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    track.artist?.let {
                        Text(
                            it,
                            color = Color(0xFF888888),
                            fontSize = textLabelM(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )
            ArtistSheetAction(
                "Play Next",
                "Insert at top of Priority Queue",
                Icons.Default.ArrowUpward,
                MaterialTheme.colorScheme.primary,
                onPlayNext,
            )
            ArtistSheetAction(
                "Add to Queue",
                "Append to Priority Queue",
                Icons.AutoMirrored.Filled.QueueMusic,
                Color(0xFF5B8DEE),
                onAddToQueue,
            )
            ArtistSheetAction(
                "Add to Playlist",
                "Save to an existing playlist",
                Icons.AutoMirrored.Filled.PlaylistAdd,
                MaterialTheme.colorScheme.secondary,
                onAddToPlaylist,
            )
            ArtistSheetAction(
                stringResource(R.string.player_share_track),
                stringResource(R.string.player_share_track_subtitle),
                Icons.Default.Share,
                Color(0xFF5B8DEE),
                onShare,
            )
            ArtistSheetAction(
                "Download",
                "Save for offline playback",
                Icons.Default.Download,
                Color(0xFF888888),
                onDownload,
            )
        }
    }
}

@Composable
private fun ArtistSheetAction(label: String, subtitle: String, icon: ImageVector, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = spacingL(), vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(color.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            FittingText(
                text = label,
                color = Color.White,
                fontSize = textBodyM(),
                minFontSize = textMicro(),
                fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth(),
            )
            FittingText(
                text = subtitle,
                color = Color(0xFF888888),
                fontSize = textLabelM(),
                minFontSize = textMicro(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    HorizontalDivider(color = Color.White.copy(alpha = 0.04f), modifier = Modifier.padding(horizontal = spacingL()))
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun AlbumsTab(state: ArtistDetailState, viewModel: ArtistDetailViewModel, onAlbumClick: (String) -> Unit) {
    val albums = state.albums
    val albumDownloadStatus by viewModel.albumDownloadStatus.collectAsStateWithLifecycle()
    if (albums.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (state.isLoading) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            } else {
                Text("No albums found", color = Color(0xFF666666), fontSize = textBodyM())
            }
        }
        return
    }
    val gridState = rememberLazyGridState(
        cacheWindow = LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.2f),
    )
    val miniBottomPad = LocalMiniPlayerBottomContentPadding.current
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize().padding(horizontal = spacingM()),
        contentPadding = PaddingValues(
            top = spacingS(),
            bottom = spacingS() + miniBottomPad,
        ),
        horizontalArrangement = Arrangement.spacedBy(gridGapH()),
        verticalArrangement = Arrangement.spacedBy(gridGapV()),
    ) {
        items(albums, key = { it.id }, contentType = { "album" }) { album ->
            Column(Modifier.clickable { onAlbumClick(album.id) }) {
                // Cover art
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(cornerM())),
                    contentAlignment = Alignment.Center,
                ) {
                    val coverUrl = rememberCoverArtUrl(album.coverArt, 160)
                    if (coverUrl != null) {
                        CoverArtImage(
                            url = coverUrl,
                            contentDescription = album.name,
                            modifier = Modifier.fillMaxSize(),
                            decodeSize = 160.dp,
                        )
                    } else {
                        Box(
                            Modifier.fillMaxSize().background(Color(0xFF1E1E1E)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.Album,
                                null,
                                tint = Color(0xFF444444),
                                modifier = Modifier.size(40.dp),
                            )
                        }
                    }
                    AlbumDownloadBadge(
                        albumDownloadStatus[album.id] ?: "none",
                        Modifier.align(Alignment.BottomEnd).padding(4.dp),
                    )
                    // v43: Like/Dislike thumbs — top-left corner (Library card parity)
                    Row(
                        Modifier.align(Alignment.TopStart).padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FavoriteThumbButton(
                            icon = Icons.Filled.ThumbUp,
                            active = album.id in state.likedAlbumIds,
                            contentDescription = if (album.id in state.likedAlbumIds) "Unlike album" else "Like album",
                            onClick = { viewModel.toggleAlbumLike(album.id) },
                        )
                        FavoriteThumbButton(
                            icon = Icons.Filled.ThumbDown,
                            active = album.id in state.dislikedAlbumIds,
                            activeTint = Color(0xFFE84040),
                            contentDescription = if (album.id in
                                state.dislikedAlbumIds
                            ) {
                                "Remove dislike"
                            } else {
                                "Dislike album"
                            },
                            onClick = { viewModel.toggleAlbumDislike(album.id) },
                        )
                    }
                }
                Spacer(Modifier.height(spacingBelowArt()))
                // Album name
                Text(
                    album.name,
                    color = Color.White,
                    fontSize = textBodyM(),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Year or track count
                val subtitle = album.year?.toString() ?: album.songCount?.let { "$it tracks" } ?: ""
                if (subtitle.isNotEmpty()) {
                    Text(
                        subtitle,
                        color = Color(0xFF888888),
                        fontSize = textLabelM(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun formatDuration(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return "$m:${s.toString().padStart(2, '0')}"
}
