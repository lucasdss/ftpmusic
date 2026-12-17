package com.lucasdss.ftpmusic.app.ui.album

import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cache.CoverArtFallbackService
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.playback.PlaybackViewModel
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.components.CoverArtImage
import com.lucasdss.ftpmusic.app.ui.components.DetailActionRow
import com.lucasdss.ftpmusic.app.ui.components.DetailBackButton
import com.lucasdss.ftpmusic.app.ui.components.FavoriteThumbButton
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.InteractiveStarRating
import com.lucasdss.ftpmusic.app.ui.components.OverwriteModal
import com.lucasdss.ftpmusic.app.ui.components.ScrollToNowPlayingEffect
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackSheet
import com.lucasdss.ftpmusic.app.ui.components.SongListLeadingEqBars
import com.lucasdss.ftpmusic.app.ui.components.SongListRow
import com.lucasdss.ftpmusic.app.ui.components.downloadStatus
import com.lucasdss.ftpmusic.app.ui.components.indexOfTrackId
import com.lucasdss.ftpmusic.app.ui.components.resolveLazyIndex
import com.lucasdss.ftpmusic.app.ui.art.ArtBackdrop
import com.lucasdss.ftpmusic.app.ui.art.rememberCoverSchemeFromUrl
import com.lucasdss.ftpmusic.app.ui.library.PlaylistView
import com.lucasdss.ftpmusic.app.ui.library.rememberCoverArtUrl
import com.lucasdss.ftpmusic.app.ui.library.rememberPreferredCoverArt

/**
 * Cover + sticky Play/Shuffle/⋮ precede meta and track rows when tracks exist.
 * [albumDetailLazyHeaderCount] adds rating / public / soft-error / Desired slots.
 */
internal const val ALBUM_DETAIL_LAZY_HEADER_COUNT = 2

internal fun albumDetailLazyHeaderCount(
    hasTracks: Boolean,
    showPublicRating: Boolean,
    showSoftError: Boolean,
    showDesired: Boolean,
): Int {
    // cover always; sticky only with tracks; rating always after sticky (or after cover).
    var count = 1 + if (hasTracks) 1 else 0
    count += 1 // star rating
    if (showPublicRating) count += 1
    if (showSoftError) count += 1
    if (showDesired) count += 1
    return count
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumDetailScreen(
    albumId: String,
    onTrackClick: (Track) -> Unit = {},
    onPlayAll: (List<Track>) -> Unit = {},
    onShuffle: (List<Track>) -> Unit = {},
    onNavigateToAlbum: (String) -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {},
    onBack: () -> Unit = {},
    currentTrackId: String? = null,
    isPlaying: Boolean = false,
    viewModel: AlbumDetailViewModel = hiltViewModel(),
    playbackViewModel: PlaybackViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showTrackSheet by remember { mutableStateOf<Int?>(null) }
    var showAlbumSheet by remember { mutableStateOf(false) }
    var shareTrack by remember { mutableStateOf<Track?>(null) }
    var showPlaylistPicker by remember { mutableStateOf(false) }
    var playlistTrackIds by remember { mutableStateOf(emptyList<String>()) }

    LaunchedEffect(albumId) { viewModel.loadAlbum(albumId) }

    val context = LocalContext.current
    val listState = rememberLazyListState(
        cacheWindow = LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.2f),
    )
    var stickyActionsHeightPx by remember { mutableIntStateOf(0) }
    val autoCenter = LocalListChromePrefs.current.autoCenterNowPlaying
    val trackIds = remember(state.tracks) { state.tracks.map { it.id } }
    val hasAlbumContent = state.album != null || state.tracks.isNotEmpty()
    val showSoftError = state.error != null && hasAlbumContent
    val showPublicRating = state.publicRating != null
    val lazyHeaderCount = albumDetailLazyHeaderCount(
        hasTracks = state.tracks.isNotEmpty(),
        showPublicRating = showPublicRating,
        showSoftError = showSoftError,
        showDesired = state.showAddDesired,
    )
    val nowPlayingLazyIndex = remember(trackIds, currentTrackId, lazyHeaderCount) {
        resolveLazyIndex(headerCount = lazyHeaderCount, trackIndex = indexOfTrackId(trackIds, currentTrackId))
    }
    ScrollToNowPlayingEffect(
        enabled = autoCenter && state.tracks.isNotEmpty() && !state.isLoading && state.error == null,
        listState = listState,
        targetLazyIndex = nowPlayingLazyIndex,
        scrollKey = currentTrackId,
        onlyIfNotVisible = true,
        topInsetPx = stickyActionsHeightPx,
    )
    val fallbackService = remember { CoverArtFallbackService.getInstance(context) }
    val artUrl = rememberPreferredCoverArt(
        coverArtId = state.album?.coverArt,
        artist = state.album?.artist ?: "",
        album = state.album?.name ?: "",
        size = 600,
        fallbackService = fallbackService,
    ) ?: state.album?.coverArt?.let { viewModel.buildCoverArtUrl(it) }

    if (state.isLoading) {
        Box(Modifier.fillMaxSize().background(LocalFtpColors.current.background)) {
            DetailBackButton(onBack = onBack)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
        return
    }

    // Soft failure: keep painted content. Hard empty + error: Retry (ADR-0173).
    // Desired CTA is for empty catalog without a hard load failure — do not hide Retry.
    if (state.error != null && !hasAlbumContent) {
        Box(Modifier.fillMaxSize().background(LocalFtpColors.current.background)) {
            DetailBackButton(onBack = onBack)
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = spacing2XL()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(state.error ?: "Couldn't load album", color = Color.White, textAlign = TextAlign.Center)
                Spacer(Modifier.height(spacingM()))
                TextButton(onClick = { viewModel.loadAlbum(albumId) }) {
                    Text("Retry", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        return
    }

    val coverScheme = rememberCoverSchemeFromUrl(
        scope = "album|$albumId",
        artId = state.album?.coverArt,
        imageUrl = artUrl,
    )
    ArtBackdrop(scheme = coverScheme) {
        val miniBottomPad = LocalMiniPlayerBottomContentPadding.current
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = miniBottomPad),
        ) {
            // ═══ Hero — full-bleed square (Mix parity) ═══
            item(key = "album_detail_cover", contentType = "album_cover") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .semantics { testTag = "album_cover_art" },
                ) {
                    if (artUrl != null) {
                        CoverArtImage(
                            url = artUrl,
                            contentDescription = state.album?.name,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            fallbackArtist = state.album?.artist,
                            fallbackAlbum = state.album?.name,
                            decodeSize = 600.dp,
                            artKey = com.lucasdss.ftpmusic.app.data.cover.ThemedCoverArtKeys.album(
                                state.album?.coverArt,
                                state.album?.artist,
                                state.album?.name,
                            ),
                        )
                    } else {
                        Box(Modifier.fillMaxSize().background(Color(0xFF1E1E1E)), contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Album,
                                null,
                                tint = Color(0xFF444444),
                                modifier = Modifier.size(iconLarge()),
                            )
                        }
                    }
                    // Bottom band scrim — square stays visible; title readable.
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
                    DetailBackButton(onBack = onBack)
                    // Download badge top-right
                    val albumStatus = viewModel.getAlbumDownloadStatus()
                    if (albumStatus != "none") {
                        Row(
                            Modifier.align(Alignment.TopEnd).padding(top = spacingL(), end = spacingL())
                                .clip(RoundedCornerShape(50)).background(
                                    if (albumStatus == "downloaded") {
                                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.85f)
                                    } else {
                                        Color(0xFF1E1E30).copy(alpha = 0.85f)
                                    },
                                ).padding(horizontal = 10.dp, vertical = spacingXS()),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (albumStatus == "downloaded") Icons.Default.CheckCircle else Icons.Default.Check,
                                null,
                                tint = if (albumStatus == "downloaded") Color.White else Color(0xFFAAAAAA),
                                modifier = Modifier.size(iconMicro()),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (albumStatus == "downloaded") "Downloaded" else "Partial",
                                color = if (albumStatus == "downloaded") Color.White else Color(0xFFAAAAAA),
                                fontSize = textLabelM(),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    // Album like/dislike — top-end (below download badge when present)
                    Row(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(
                                top = if (albumStatus != "none") adp(52f) else spacingL(),
                                end = spacingL(),
                            ),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FavoriteThumbButton(
                            icon = Icons.Filled.ThumbUp,
                            active = albumId in state.likedAlbumIds,
                            contentDescription = if (albumId in state.likedAlbumIds) "Unlike album" else "Like album",
                            onClick = { viewModel.toggleAlbumLike(albumId) },
                        )
                        FavoriteThumbButton(
                            icon = Icons.Filled.ThumbDown,
                            active = albumId in state.dislikedAlbumIds,
                            activeTint = Color(0xFFE84040),
                            contentDescription = if (albumId in state.dislikedAlbumIds) {
                                "Remove dislike"
                            } else {
                                "Dislike album"
                            },
                            onClick = { viewModel.toggleAlbumDislike(albumId) },
                        )
                    }
                    // Album info at bottom
                    Column(
                        Modifier.align(Alignment.BottomStart).padding(horizontal = spacingXL(), vertical = spacingL()),
                    ) {
                        Text(
                            state.album?.name ?: "",
                            color = Color.White,
                            fontSize = textDisplay(),
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        state.album?.artist?.let { artistName ->
                            val artistId = state.album?.artistId
                            Text(
                                artistName,
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = textHeadingS(),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .then(
                                        if (!artistId.isNullOrBlank()) {
                                            Modifier.clickable {
                                                onNavigateToArtist(artistId)
                                            }
                                        } else {
                                            Modifier
                                        },
                                    ),
                            )
                        }
                        Row(
                            Modifier.padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            state.album?.year?.let {
                                Text("$it", color = coverScheme.onBgSecondary, fontSize = textLabelM())
                            }
                            if (state.album?.year != null && state.tracks.isNotEmpty()) {
                                Text(" · ", color = coverScheme.onBgSecondary.copy(alpha = 0.5f), fontSize = textLabelM())
                            }
                            Text(
                                "${state.tracks.size} tracks",
                                color = coverScheme.onBgSecondary,
                                fontSize = textLabelM(),
                            )
                        }
                    }
                }
            }

            if (state.tracks.isNotEmpty()) {
                stickyHeader(key = "album_detail_actions", contentType = "album_actions") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to coverScheme.bgTop,
                                        0.55f to coverScheme.bgMid,
                                        1.0f to coverScheme.bgMid,
                                    ),
                                ),
                            )
                            .onSizeChanged { stickyActionsHeightPx = it.height }
                            .semantics { testTag = "album_detail_sticky_actions" },
                    ) {
                        DetailActionRow(
                            playLabel = "Play",
                            onPlay = { viewModel.playAll() },
                            onShuffle = { viewModel.shuffle() },
                            onMore = { showAlbumSheet = true },
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    }
                }
            }

            // Rating / Desired sit below sticky so Play stays pinned.
            item(key = "album_detail_rating", contentType = "album_rating") {
                val alb = state.album
                val r = state.albumRating.takeIf { it > 0 } ?: (alb?.rating ?: 0)
                InteractiveStarRating(
                    rating = r,
                    onRate = { viewModel.rateAlbum(albumId, it) },
                    contentDescriptionPrefix = "Rate album",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacingXL(), vertical = spacingS()),
                )
            }

            if (showPublicRating) {
                item(key = "album_detail_public_rating", contentType = "album_public_rating") {
                    state.publicRating?.let { pr ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = spacingXL(), vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "★ %.1f".format(pr),
                                color = Color(0xFFFFC107),
                                fontSize = textLabelM(),
                                fontWeight = FontWeight.SemiBold,
                            )
                            state.publicRatingVotes?.let { votes ->
                                Spacer(Modifier.width(4.dp))
                                Text("($votes votes · MusicBrainz)", color = Color(0xFF666666), fontSize = textLabelM())
                            }
                        }
                    }
                }
            }

            if (showSoftError) {
                item(key = "album_detail_soft_error", contentType = "album_soft_error") {
                    Text(
                        state.error ?: "",
                        color = Color(0xFFFF6B6B),
                        fontSize = textLabelM(),
                        modifier = Modifier.padding(horizontal = spacingXL(), vertical = spacingS()),
                    )
                }
            }
            if (state.showAddDesired) {
                item(key = "album_detail_desired", contentType = "album_desired") {
                    TextButton(
                        onClick = { viewModel.toggleDesired() },
                        modifier = Modifier.padding(horizontal = spacingL()),
                    ) {
                        Text(
                            if (state.isDesired) "Remove from Desired" else "Add to Desired",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // ═══ Track list ═══
            itemsIndexed(
                state.tracks,
                key = { _, track -> track.id },
                contentType = { _, _ -> "song" },
            ) { index, track ->
                val isActive = currentTrackId != null && track.id == currentTrackId && isPlaying
                val isCached = viewModel.isCached(track.id)
                val isDownloaded = viewModel.isDownloaded(track.id)
                val isQueued = viewModel.isQueued(track.id)
                val ds = downloadStatus(isDownloaded, isQueued, isCached)
                val isLiked = viewModel.isTrackLiked(track.id)
                val isDisliked = viewModel.isTrackDisliked(track.id)

                SongListRow(
                    title = track.title,
                    isActive = isActive,
                    downloadStatus = ds,
                    durationLabel = track.formattedDuration.takeIf { it.isNotBlank() },
                    isLiked = isLiked,
                    isDisliked = isDisliked,
                    onLike = { viewModel.toggleTrackLike(track.id) },
                    onDislike = { viewModel.toggleTrackDislike(track.id) },
                    onMore = { showTrackSheet = index },
                    onClick = { viewModel.playTrack(index) },
                    onLongClick = { showTrackSheet = index },
                    modifier = Modifier.padding(horizontal = spacingXL(), vertical = spacingM()),
                    leadingContent = when {
                        isActive -> {
                            {
                                Box(
                                    Modifier.widthIn(min = 16.dp, max = 28.dp),
                                    contentAlignment = Alignment.Center,
                                ) { SongListLeadingEqBars() }
                            }
                        }

                        LocalListChromePrefs.current.showAlbumTrackNumbers -> {
                            {
                                Box(
                                    Modifier.widthIn(min = 16.dp, max = 28.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        track.trackNumber?.toString().orEmpty(),
                                        color = Color(0xFF666666),
                                        fontSize = textLabelM(),
                                        fontFamily = interFontFamily(),
                                    )
                                }
                            }
                        }

                        else -> null
                    },
                )
                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.05f),
                    modifier = Modifier.padding(horizontal = spacingXL()),
                )
            }
        }
    }

    // ═══ Track Action Sheet ═══
    showTrackSheet?.let { idx ->
        val track = state.tracks.getOrNull(idx) ?: return@let
        TrackActionSheet(
            track = track,
            onAddToQueue = {
                val url = viewModel.buildStreamUrl(track.id)
                viewModel.addToQueueTrack(track, url)
                android.widget.Toast.makeText(context, "Added to queue", android.widget.Toast.LENGTH_SHORT).show()
                showTrackSheet = null
            },
            onPlayNext = {
                val url = viewModel.buildStreamUrl(track.id)
                viewModel.playNextTrack(track, url)
                android.widget.Toast.makeText(context, "Playing next", android.widget.Toast.LENGTH_SHORT).show()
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

    // ═══ Album Action Sheet ═══
    if (showAlbumSheet) {
        AlbumActionSheet(
            album = state.album,
            trackCount = state.tracks.size,
            onPlayAlbum = {
                viewModel.playAll()
                showAlbumSheet = false
            },
            onPlayNextAll = {
                viewModel.playNextAll()
                showAlbumSheet = false
            },
            onAddAllToQueue = {
                viewModel.addToQueue()
                android.widget.Toast.makeText(
                    context,
                    "${state.tracks.size} tracks added to queue",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
                showAlbumSheet = false
            },
            onAddAllToPlaylist = {
                playlistTrackIds = state.tracks.map { it.id }
                showPlaylistPicker = true
                showAlbumSheet = false
            },
            onDownloadAll = {
                viewModel.downloadAlbum()
                showAlbumSheet = false
            },
            onDismiss = { showAlbumSheet = false },
        )
    }

    // ═══ Playlist Picker ═══
    if (showPlaylistPicker) {
        var showCreatePlaylist by remember { mutableStateOf(false) }
        var showServerPlaylists by remember { mutableStateOf(false) }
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
            onCreateNew = { showCreatePlaylist = true },
            onAddFromServer = { showServerPlaylists = true },
            onDismiss = {
                showPlaylistPicker = false
                playlistTrackIds = emptyList()
            },
        )
        // ── Create Playlist dialog ──
        if (showCreatePlaylist) {
            CreatePlaylistDialog(
                onCreate = { name ->
                    viewModel.createPlaylist(name) { newId ->
                        if (newId != null && playlistTrackIds.isNotEmpty()) {
                            viewModel.addToPlaylist(newId, playlistTrackIds)
                        }
                        showCreatePlaylist = false
                        playlistTrackIds = emptyList()
                    }
                },
                onDismiss = { showCreatePlaylist = false },
            )
        }
        // ── Add from Server sheet ──
        if (showServerPlaylists) {
            AddFromServerSheet(
                onImport = { id, name ->
                    viewModel.importPlaylist(id)
                    showServerPlaylists = false
                },
                onDismiss = { showServerPlaylists = false },
            )
        }
    }
    val showOverwrite by viewModel.showOverwriteModal.collectAsStateWithLifecycle()
    if (showOverwrite) {
        OverwriteModal(
            contextName = state.album?.name ?: "this album",
            onKeepQueue = { viewModel.resolveOverwrite(false) },
            onClearAndPlay = { viewModel.resolveOverwrite(true) },
        )
    }
}

// ─── Track Action Sheet ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackActionSheet(
    track: Track,
    onAddToQueue: () -> Unit,
    onPlayNext: () -> Unit = {},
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
            // Drag handle
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(Modifier.width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFF444444)))
            }
            // Header
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                val coverUrl = rememberCoverArtUrl(track.coverArt, 120)
                if (coverUrl != null) {
                    CoverArtImage(
                        url = coverUrl,
                        contentDescription = null,
                        modifier = Modifier.size(iconLarge()).clip(RoundedCornerShape(cornerS())),
                        decodeSize = iconLarge(),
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
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = buildString {
                        track.artist?.let { append(it) }
                        if (track.album != null) {
                            if (isNotEmpty()) append(" · ")
                            append(track.album)
                        }
                    }
                    if (subtitle.isNotEmpty()) {
                        Text(
                            subtitle,
                            color = Color(0xFF888888),
                            fontSize = textBodyM(),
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
            // Actions — Play Next first per design spec (App.tsx:317)
            SheetAction(
                "Play Next",
                "Insert at top of Priority Queue",
                Icons.Default.ArrowUpward,
                MaterialTheme.colorScheme.primary,
                onPlayNext,
            )
            SheetAction(
                "Add to Queue",
                "Append to Priority Queue",
                Icons.Default.QueueMusic,
                Color(0xFF5B8DEE),
                onAddToQueue,
            )
            SheetAction(
                "Add to Playlist",
                "Save to an existing playlist",
                Icons.AutoMirrored.Filled.PlaylistAdd,
                MaterialTheme.colorScheme.secondary,
                onAddToPlaylist,
            )
            SheetAction(
                stringResource(R.string.player_share_track),
                stringResource(R.string.player_share_track_subtitle),
                Icons.Default.Share,
                Color(0xFF5B8DEE),
                onShare,
            )
            SheetAction("Download", "Save for offline playback", Icons.Default.Download, Color(0xFF888888), onDownload)
        }
    }
}

// ─── Album Action Sheet ───
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumActionSheet(
    album: com.lucasdss.ftpmusic.app.data.model.Album?,
    trackCount: Int,
    onPlayAlbum: () -> Unit,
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
                val coverUrl = rememberCoverArtUrl(album?.coverArt, 120)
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
                        Icon(Icons.Default.Album, null, tint = LocalFtpColors.current.navUnselected, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        album?.name ?: "",
                        color = Color.White,
                        fontSize = textHeadingS(),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${album?.artist ?: ""} · $trackCount tracks",
                        color = Color(0xFF888888),
                        fontSize = textBodyM(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )
            // Per design spec (App.tsx:341-348): Play Album, Play Next, Add to Queue, Add to Playlist, Download
            SheetAction("Play Album", "Resets context queue", Icons.Default.PlayArrow, Color.White, onPlayAlbum)
            SheetAction(
                "Play Next",
                "Insert $trackCount tracks after current",
                Icons.Default.ArrowUpward,
                MaterialTheme.colorScheme.primary,
                onPlayNextAll,
            )
            SheetAction(
                "Add to Queue",
                "Append $trackCount tracks",
                Icons.Default.QueueMusic,
                Color(0xFF5B8DEE),
                onAddAllToQueue,
            )
            SheetAction(
                "Add to Playlist",
                "Save album to a playlist",
                Icons.AutoMirrored.Filled.PlaylistAdd,
                MaterialTheme.colorScheme.secondary,
                onAddAllToPlaylist,
            )
            SheetAction(
                "Download Album",
                "Save all tracks offline",
                Icons.Default.Download,
                Color(0xFF888888),
                onDownloadAll,
            )
        }
    }
}

@Composable
private fun SheetAction(label: String, subtitle: String, icon: ImageVector, color: Color, onClick: () -> Unit) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreatePlaylistDialog(onCreate: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var syncing by remember { mutableStateOf(false) }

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
                    Modifier.width(
                        adp(32f),
                    ).height(adp(4f)).clip(RoundedCornerShape(adp(2f))).background(Color(0xFF444444)),
                )
            }
            Spacer(Modifier.height(spacingL()))
            Text("Create Playlist", color = Color.White, fontSize = textHeadingM(), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(spacingL()))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text("Playlist name\u2026", color = Color(0xFF666666)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.1f),
                    focusedContainerColor = Color(0xFF252538),
                    unfocusedContainerColor = Color(0xFF252538),
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
                modifier = Modifier.fillMaxWidth(),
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
                    Text("Cancel", color = Color(0xFF999999), fontSize = textBodyM(), fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        syncing = true
                        onCreate(name.trim())
                    },
                    enabled = name.isNotBlank() && !syncing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent.copy(alpha = 0.4f),
                    ),
                    modifier = Modifier.weight(1f).height(adp(48f)).background(
                        Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)),
                        RoundedCornerShape(cornerM()),
                    ),
                ) {
                    Text(
                        if (syncing) "Syncing\u2026" else "Create & Sync",
                        color = Color.White,
                        fontSize = textBodyM(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.height(spacingS()))
            Text(
                "Synced via createPlaylist",
                color = Color(0xFF666666),
                fontSize = textLabelM(),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddFromServerSheet(onImport: (String, String) -> Unit, onDismiss: () -> Unit) {
    val viewModel: AlbumDetailViewModel = hiltViewModel()
    val serverPlaylists by viewModel.serverPlaylists.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.loadServerPlaylists() }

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
                Box(
                    Modifier.width(
                        adp(32f),
                    ).height(adp(4f)).clip(RoundedCornerShape(adp(2f))).background(Color(0xFF444444)),
                )
            }
            Text(
                "Add from Server",
                color = Color.White,
                fontSize = textHeadingM(),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingM()),
            )
            Spacer(Modifier.height(spacingS()))
            if (serverPlaylists.isEmpty()) {
                Text(
                    "All playlists already imported",
                    color = Color(0xFF888888),
                    modifier = Modifier.padding(horizontal = spacingL(), vertical = spacing3XL()),
                )
            } else {
                LazyColumn {
                    serverPlaylists.forEach { pl ->
                        item {
                            Row(
                                Modifier.fillMaxWidth().clickable { onImport(pl.id, pl.name) }
                                    .padding(horizontal = spacingL(), vertical = spacingM()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.CloudDownload,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(iconSmall()),
                                )
                                Spacer(Modifier.width(spacingM()))
                                Text(
                                    pl.name,
                                    color = Color.White,
                                    fontSize = textBodyM(),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text("${pl.trackCount} tracks", color = Color(0xFF888888), fontSize = textLabelM())
                            }
                        }
                    }
                }
            }
        }
    }
}
