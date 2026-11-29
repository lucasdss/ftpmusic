@file:Suppress("ForEachOnRange")

package com.lucasdss.ftpmusic.app.ui.playlist

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.model.Track
import com.lucasdss.ftpmusic.app.playback.PlaybackViewModel
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.BrandPurple
import com.lucasdss.ftpmusic.app.ui.BrandTeal
import com.lucasdss.ftpmusic.app.ui.Surface
import com.lucasdss.ftpmusic.app.ui.art.ArtBackdrop
import com.lucasdss.ftpmusic.app.ui.art.rememberCoverScheme
import com.lucasdss.ftpmusic.app.ui.components.CollectionCoverArt
import com.lucasdss.ftpmusic.app.ui.components.CollectionCoverSubject
import com.lucasdss.ftpmusic.app.ui.components.DetailBackButton
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.ScrollToNowPlayingEffect
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackAction
import com.lucasdss.ftpmusic.app.ui.components.ShareTrackSheet
import com.lucasdss.ftpmusic.app.ui.components.SongListRow
import com.lucasdss.ftpmusic.app.ui.components.downloadStatus
import com.lucasdss.ftpmusic.app.ui.components.formatSongDuration
import com.lucasdss.ftpmusic.app.ui.components.indexOfTrackId
import com.lucasdss.ftpmusic.app.ui.components.rememberCollectionCoverEditController
import com.lucasdss.ftpmusic.app.ui.components.rememberResolvedCollectionCover
import com.lucasdss.ftpmusic.app.ui.components.resolveLazyIndex

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: String,
    onBack: () -> Unit = {},
    onTrackClick: (Track) -> Unit = {},
    onNavigateToAlbum: (String) -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {},
    currentTrackId: String? = null,
    isPlaying: Boolean = false,
    viewModel: PlaylistDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val toast by viewModel.toast.collectAsStateWithLifecycle()
    LaunchedEffect(playlistId) { viewModel.loadPlaylist(playlistId) }
    val context = LocalContext.current
    val playbackViewModel: PlaybackViewModel = hiltViewModel(
        viewModelStoreOwner = LocalContext.current as ComponentActivity,
    )
    LaunchedEffect(toast) {
        toast?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    var menuTrackIndex by remember { mutableIntStateOf(-1) }
    var shareTrack by remember { mutableStateOf<Track?>(null) }
    var showPlaylistMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showPlaylistSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistPicker by remember { mutableStateOf(false) }
    // Seeded before opening the picker — never rely on menuTrackIndex after dismiss.
    var addToPlaylistTrackIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var showAddSongsSheet by remember { mutableStateOf(false) }
    var sortMode by rememberSaveable { mutableStateOf(PlaylistSortMode.CUSTOM) }
    var playlistSearch by rememberSaveable { mutableStateOf("") }
    var editMode by rememberSaveable { mutableStateOf(false) }
    var selectedEditIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val displayTracks = remember(state.tracks, sortMode, playlistSearch) {
        playlistDisplayTracks(state.tracks, sortMode, playlistSearch)
    }
    val canStructuralReorder = playlistReorderEnabled(sortMode, playlistSearch)
    val canReorder = editMode && canStructuralReorder
    val availablePlaylists by viewModel.availablePlaylists.collectAsStateWithLifecycle()
    val coverEdit = rememberCollectionCoverEditController(
        title = state.playlist?.name ?: "Playlist",
        hasFixedCover = state.playlist?.fixedCoverKind != null,
        subject = CollectionCoverSubject.PLAYLIST,
        collectionName = state.playlist?.name ?: "Playlist",
        onLibraryCover = viewModel::setFixedCoverFromLibrary,
        onCroppedBitmap = viewModel::setFixedCoverFromCroppedBitmap,
        onSavedCover = viewModel::setFixedCoverFromSaved,
        onBundledCover = viewModel::setFixedCoverFromBundled,
        onDerivedCover = viewModel::setFixedCoverFromDerived,
        onClear = viewModel::clearFixedCover,
        onLoadFailed = viewModel::notifyCoverCropLoadFailed,
        onExportFailed = viewModel::notifyCoverCropExportFailed,
    )

    val listState = rememberLazyListState(
        cacheWindow = LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.2f),
    )
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        if (!canReorder) return@rememberReorderableLazyListState
        val fromId = from.key as? String ?: return@rememberReorderableLazyListState
        val toId = to.key as? String ?: return@rememberReorderableLazyListState
        val fromIdx = state.tracks.indexOfFirst { it.id == fromId }
        val toIdx = state.tracks.indexOfFirst { it.id == toId }
        if (fromIdx >= 0 && toIdx >= 0) viewModel.applyLocalReorder(fromIdx, toIdx)
    }
    val autoCenter = LocalListChromePrefs.current.autoCenterNowPlaying
    // Auto-center against display order (sorted/filtered), not Room source order.
    val displayTrackIds = remember(displayTracks) { displayTracks.map { it.second.id } }
    // cover + optional actions + divider before track rows
    val headerCount = if (state.tracks.isNotEmpty()) 3 else 2
    val nowPlayingLazyIndex = remember(displayTrackIds, currentTrackId, headerCount) {
        resolveLazyIndex(
            headerCount = headerCount,
            trackIndex = indexOfTrackId(displayTrackIds, currentTrackId),
        )
    }
    ScrollToNowPlayingEffect(
        enabled = autoCenter && state.tracks.isNotEmpty(),
        listState = listState,
        targetLazyIndex = nowPlayingLazyIndex,
        scrollKey = currentTrackId,
        onlyIfNotVisible = true,
    )

    val derivedCoverIds = remember(state.tracks) {
        state.tracks.mapNotNull { it.coverArt }.distinct().take(4)
    }
    val resolvedCover = rememberResolvedCollectionCover(
        name = state.playlist?.name ?: "Playlist",
        fixedCoverKind = state.playlist?.fixedCoverKind,
        fixedCoverValue = state.playlist?.fixedCoverValue,
        derivedCoverArtIds = derivedCoverIds,
        serverCoverArtId = state.playlist?.coverArt,
        primaryArtist = state.tracks.firstOrNull()?.artist,
        primaryAlbum = state.tracks.firstOrNull()?.album,
        decodeSizePx = 160,
        subject = CollectionCoverSubject.PLAYLIST,
        scope = "playlist|$playlistId",
    )
    val serverScope = com.lucasdss.ftpmusic.app.di.ServerConfigState.value.url.ifBlank { "default" }
    val coverScheme = rememberCoverScheme(cover = resolvedCover, serverScope = serverScope)

    ArtBackdrop(scheme = coverScheme) {
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Column(
                        Modifier.combinedClickable(
                            onClick = {},
                            onLongClick = { showPlaylistMenu = true },
                        ),
                    ) {
                        Text(
                            state.playlist?.name ?: "Playlist",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = textHeadingM(),
                            fontWeight = FontWeight.Bold,
                            color = coverScheme.onBg,
                        )
                        if (state.playlist != null) {
                            Text(
                                "${state.playlist?.trackCount ?: state.tracks.size} tracks",
                                fontSize = textLabelM(),
                                color = coverScheme.onBgSecondary,
                            )
                        }
                        // Playlist action menu
                        DropdownMenu(expanded = showPlaylistMenu, onDismissRequest = { showPlaylistMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                onClick = {
                                    showPlaylistMenu = false
                                    showRenameDialog =
                                        true
                                },
                                leadingIcon = { Icon(Icons.Default.Edit, null) },
                            )
                            DropdownMenuItem(
                                text = { Text("Copy") },
                                onClick = {
                                    showPlaylistMenu = false
                                    viewModel.copyPlaylist()
                                },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                            )
                            DropdownMenuItem(
                                text = { Text("Sync from server") },
                                onClick = {
                                    showPlaylistMenu = false
                                    viewModel.syncFromServer()
                                },
                                leadingIcon = { Icon(Icons.Default.Sync, null) },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete") },
                                onClick = {
                                    showPlaylistMenu = false
                                    showDeleteConfirm =
                                        true
                                },
                                leadingIcon = { Icon(Icons.Default.Delete, null, tint = Color(0xFFE84040)) },
                            )
                        }
                    }
                },
                navigationIcon = {
                    DetailBackButton(onBack = onBack, inset = false)
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (state.isLoading && state.playlist == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BrandTeal)
                }
            } else if (state.error != null && state.playlist == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Error: ${state.error}", color = Color(0xFF888888))
                        Spacer(Modifier.height(spacingS()))
                        TextButton(onClick = { viewModel.loadPlaylist(playlistId) }) {
                            Text("Retry", color = BrandTeal)
                        }
                    }
                }
            } else {
                // Sync conflicts: AppHeader IssueStatusIcon + sheet (ADR-0120).
                LazyColumn(state = listState) {
                    // Cover art header — always present (fixed / derived / lettermark).
                    item {
                        val pl = state.playlist
                        val derived = state.tracks.mapNotNull { it.coverArt }.distinct().take(4)
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = spacingL()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CollectionCoverArt(
                                name = pl?.name ?: "Playlist",
                                fixedCoverKind = pl?.fixedCoverKind,
                                fixedCoverValue = pl?.fixedCoverValue,
                                derivedCoverArtIds = derived,
                                serverCoverArtId = pl?.coverArt,
                                primaryArtist = state.tracks.firstOrNull()?.artist,
                                primaryAlbum = state.tracks.firstOrNull()?.album,
                                decodeSize = 160.dp,
                                lettermarkLarge = true,
                                subject = CollectionCoverSubject.PLAYLIST,
                                contentDescription = "Playlist cover. Long-press to edit.",
                                modifier = Modifier
                                    .size(adp(160f))
                                    .clip(RoundedCornerShape(cornerS()))
                                    .combinedClickable(
                                        onClick = { coverEdit.openSheet() },
                                        onLongClick = { coverEdit.openSheet() },
                                    )
                                    .semantics { testTag = "playlist_cover_art" },
                            )
                        }
                        Spacer(Modifier.height(spacingS()))
                    }

                    // Action buttons — overflow always available (empty playlists can sync/rename).
                    if (PlaylistDetailChrome.showOverflowMenu(state.tracks.size) ||
                        PlaylistDetailChrome.showPlayShuffle(state.tracks.size)
                    ) {
                        item {
                            Row(
                                Modifier.padding(horizontal = spacingL()).padding(top = spacingS()),
                                horizontalArrangement = Arrangement.spacedBy(spacingS()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Play button — gradient (disabled when empty)
                                Box(
                                    Modifier.weight(1f).height(adp(42f)).clip(RoundedCornerShape(cornerM()))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(BrandTeal, BrandPurple),
                                                start = androidx.compose.ui.geometry.Offset(0f, 0f),
                                                end = androidx.compose.ui.geometry.Offset(
                                                    Float.POSITIVE_INFINITY,
                                                    Float.POSITIVE_INFINITY,
                                                ),
                                            ),
                                        )
                                        .clickable(
                                            enabled = PlaylistDetailChrome.showPlayShuffle(state.tracks.size),
                                        ) { viewModel.playAll() },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.PlayArrow,
                                            null,
                                            tint = Color.White,
                                            modifier = Modifier.size(knobSize()),
                                        )
                                        Spacer(Modifier.width(spacingS()))
                                        Text(
                                            "Play",
                                            color = Color.White,
                                            fontSize = textBodyM(),
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                                // Shuffle button — dark with gradient border (consistent across screens)
                                Box(
                                    Modifier.weight(1f).height(adp(42f)).clip(RoundedCornerShape(cornerM()))
                                        .background(Color(0xFF252538))
                                        .border(
                                            1.dp,
                                            Brush.horizontalGradient(listOf(BrandTeal, BrandPurple)),
                                            RoundedCornerShape(cornerM()),
                                        )
                                        .clickable(
                                            enabled = PlaylistDetailChrome.showPlayShuffle(state.tracks.size),
                                        ) { viewModel.shuffle() },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.Shuffle,
                                            null,
                                            tint = Color(0xFFCCCCCC),
                                            modifier = Modifier.size(knobSize()),
                                        )
                                        Spacer(Modifier.width(spacingS()))
                                        Text(
                                            "Shuffle",
                                            color = Color(0xFFCCCCCC),
                                            fontSize = textBodyM(),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                // ⋮ button
                                Box(
                                    Modifier.size(adp(40f)).clip(RoundedCornerShape(cornerM()))
                                        .background(Color(0xFF252538)).clickable { showPlaylistSheet = true },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        null,
                                        tint = Color(0xFFAAAAAA),
                                        modifier = Modifier.size(knobSize()),
                                    )
                                }
                            }
                            Spacer(Modifier.height(spacingS()))
                            // "+ Add Songs" — YouTube Music-style entry into the picker
                            Box(
                                Modifier.fillMaxWidth().padding(horizontal = spacingL())
                                    .height(adp(42f)).clip(RoundedCornerShape(cornerM()))
                                    .background(Color(0xFF252538))
                                    .border(
                                        1.dp,
                                        Brush.horizontalGradient(listOf(BrandTeal, BrandPurple)),
                                        RoundedCornerShape(cornerM()),
                                    )
                                    .clickable { showAddSongsSheet = true },
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.PlaylistAdd,
                                        null,
                                        tint = BrandTeal,
                                        modifier = Modifier.size(knobSize()),
                                    )
                                    Spacer(Modifier.width(spacingS()))
                                    Text(
                                        "Add Songs",
                                        color = Color(0xFFCCCCCC),
                                        fontSize = textBodyM(),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            Spacer(Modifier.height(spacingS()))
                            // Add / Sort / Edit cluster (market parity; sort is view-only)
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = spacingL()),
                                horizontalArrangement = Arrangement.spacedBy(spacingS()),
                            ) {
                                AssistChip(
                                    onClick = { showAddSongsSheet = true },
                                    label = { Text("Add") },
                                    colors = AssistChipDefaults.assistChipColors(
                                        labelColor = Color.White,
                                        containerColor = Color(0xFF252538),
                                    ),
                                )
                                var sortExpanded by remember { mutableStateOf(false) }
                                Box {
                                    AssistChip(
                                        onClick = { sortExpanded = true },
                                        label = { Text("Sort: ${sortMode.name.lowercase().replaceFirstChar { it.titlecase() }}") },
                                        colors = AssistChipDefaults.assistChipColors(
                                            labelColor = Color.White,
                                            containerColor = Color(0xFF252538),
                                        ),
                                    )
                                    DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                                        PlaylistSortMode.entries.forEach { mode ->
                                            DropdownMenuItem(
                                                text = { Text(mode.name.lowercase().replaceFirstChar { it.titlecase() }) },
                                                onClick = {
                                                    sortMode = mode
                                                    sortExpanded = false
                                                },
                                            )
                                        }
                                    }
                                }
                                AssistChip(
                                    onClick = {
                                        val leavingEdit = editMode
                                        editMode = !editMode
                                        if (leavingEdit) {
                                            // Flush coalesce before leaving edit; avoid mid-drag Done racing a stale job.
                                            viewModel.commitTrackOrder()
                                            selectedEditIds = emptySet()
                                        }
                                    },
                                    label = { Text(if (editMode) "Done" else "Edit") },
                                    colors = AssistChipDefaults.assistChipColors(
                                        labelColor = if (editMode) BrandTeal else Color.White,
                                        containerColor = Color(0xFF252538),
                                    ),
                                )
                            }
                            if (state.isConflicted) {
                                Text(
                                    state.conflictMessage ?: "Sync conflict — Sync to Server to resolve",
                                    color = Color(0xFFE84040),
                                    fontSize = textLabelM(),
                                    modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingXS()),
                                )
                            }
                            OutlinedTextField(
                                value = playlistSearch,
                                onValueChange = { playlistSearch = it },
                                placeholder = { Text("Search in playlist…", color = Color(0xFF666666)) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = spacingL(), vertical = spacingXS()),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = BrandTeal,
                                    unfocusedBorderColor = Color.Transparent,
                                    focusedContainerColor = Color(0xFF1C1C1C),
                                    unfocusedContainerColor = Color(0xFF1C1C1C),
                                    cursorColor = BrandTeal,
                                ),
                            )
                            if (editMode && selectedEditIds.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        viewModel.removeTracks(selectedEditIds)
                                        selectedEditIds = emptySet()
                                    },
                                    modifier = Modifier.padding(horizontal = spacingL()),
                                ) {
                                    Text("Remove ${selectedEditIds.size} selected", color = Color(0xFFE84040))
                                }
                            }
                            Spacer(Modifier.height(spacingS()))
                        }
                    }

                    // Divider
                    item { HorizontalDivider() }

                    // Track list
                    if (state.tracks.isEmpty() && state.pendingEntries.isEmpty() && !state.isLoading) {
                        item {
                            Box(
                                Modifier.fillMaxWidth().padding(spacing3XL()),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        null,
                                        tint = Color(0xFF333333),
                                        modifier = Modifier.size(iconLarge()),
                                    )
                                    Spacer(Modifier.height(spacingS()))
                                    Text(
                                        "No tracks in this playlist",
                                        color = Color(0xFF888888),
                                        fontSize = textBodyM(),
                                    )
                                    Spacer(Modifier.height(spacingL()))
                                    Box(
                                        Modifier.height(adp(42f)).clip(RoundedCornerShape(cornerM()))
                                            .background(
                                                Brush.linearGradient(listOf(BrandTeal, BrandPurple)),
                                            )
                                            .clickable { showAddSongsSheet = true }
                                            .padding(horizontal = spacingXL()),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.PlaylistAdd,
                                                null,
                                                tint = Color.White,
                                                modifier = Modifier.size(knobSize()),
                                            )
                                            Spacer(Modifier.width(spacingS()))
                                            Text(
                                                "Add Songs",
                                                color = Color.White,
                                                fontSize = textBodyM(),
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    items(
                        displayTracks.size,
                        key = { i -> displayTracks[i].second.id },
                        contentType = { _ -> "song" },
                    ) { displayIndex ->
                        val (sourceIndex, track) = displayTracks[displayIndex]
                        val index = sourceIndex
                        ReorderableItem(
                            reorderableState,
                            key = track.id,
                            enabled = canReorder,
                        ) {
                        val isCached = viewModel.isCached(track.id)
                        val isDownloaded = viewModel.isDownloaded(track.id)
                        val isQueued = viewModel.isQueued(track.id)
                        val ds = downloadStatus(isDownloaded, isQueued, isCached)
                        val isActive = currentTrackId != null && track.id == currentTrackId && isPlaying
                        val isSelected = track.id in selectedEditIds

                        SongListRow(
                            title = track.title,
                            subtitle = track.artist,
                            isActive = isActive || (editMode && isSelected),
                            downloadStatus = ds,
                            durationLabel = track.duration?.let { formatSongDuration(it) },
                            isLiked = if (editMode) null else track.id in state.likedTrackIds,
                            isDisliked = if (editMode) null else track.id in state.dislikedTrackIds,
                            onLike = if (editMode) null else ({ viewModel.toggleTrackLike(track.id) }),
                            onDislike = if (editMode) null else ({ viewModel.toggleTrackDislike(track.id) }),
                            onMore = if (editMode) null else ({ menuTrackIndex = index }),
                            onClick = {
                                if (editMode) {
                                    selectedEditIds = if (isSelected) {
                                        selectedEditIds - track.id
                                    } else {
                                        selectedEditIds + track.id
                                    }
                                } else {
                                    viewModel.playTrack(index)
                                }
                            },
                            // No long-click in edit mode — avoids fighting the drag handle.
                            onLongClick = if (editMode) null else ({ menuTrackIndex = index }),
                            modifier = Modifier.padding(horizontal = spacingL(), vertical = spacingS()),
                            leadingContent = when {
                                editMode -> {
                                    {
                                        Icon(
                                            if (isSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                            contentDescription = if (isSelected) "Selected" else "Not selected",
                                            tint = if (isSelected) BrandTeal else Color(0xFF666666),
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                isActive -> {
                                    {
                                        Box(
                                            Modifier.widthIn(min = 16.dp, max = 28.dp),
                                            contentAlignment = Alignment.Center,
                                        ) { AnimatedEqBars() }
                                    }
                                }

                                    LocalListChromePrefs.current.showListSequence -> {
                                        {
                                            Box(
                                                Modifier.widthIn(min = 16.dp, max = 28.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    "${index + 1}",
                                                    color = Color(0xFF666666),
                                                    fontSize = textLabelM(),
                                                )
                                            }
                                        }
                                    }

                                else -> null
                            },
                            trailingContent = if (canReorder) {
                                {
                                    Icon(
                                        Icons.Default.DragHandle,
                                        contentDescription = "Reorder",
                                        tint = Color(0xFF666666),
                                        modifier = Modifier
                                            .size(knobSize())
                                            .draggableHandle(),
                                    )
                                }
                            } else {
                                null
                            },
                        )

                        // Long-press menu
                        Box {
                            DropdownMenu(
                                expanded = menuTrackIndex == index,
                                onDismissRequest = { menuTrackIndex = -1 },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Play Next") },
                                    onClick = {
                                        viewModel.playNext(index)
                                        android.widget.Toast.makeText(
                                            context,
                                            "Playing next",
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                        menuTrackIndex = -1
                                    },
                                    leadingIcon = { Icon(Icons.Default.SkipNext, null) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Add to Queue") },
                                    onClick = {
                                        val url = viewModel.buildStreamUrl(track.id)
                                        viewModel.addToQueueTrack(track, url)
                                        android.widget.Toast.makeText(
                                            context,
                                            "Added to queue",
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                        menuTrackIndex = -1
                                    },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Download") },
                                    onClick = {
                                        viewModel.downloadTrack(track)
                                        menuTrackIndex = -1
                                    },
                                    leadingIcon = { Icon(Icons.Default.Download, null) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Move Up") },
                                    onClick = {
                                        viewModel.moveTrack(index, index - 1)
                                        menuTrackIndex = -1
                                    },
                                    enabled = canStructuralReorder && index > 0,
                                    leadingIcon = { Icon(Icons.Default.KeyboardArrowUp, null) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Move Down") },
                                    onClick = {
                                        viewModel.moveTrack(index, index + 1)
                                        menuTrackIndex = -1
                                    },
                                    enabled = canStructuralReorder && index < state.tracks.lastIndex,
                                    leadingIcon = { Icon(Icons.Default.KeyboardArrowDown, null) },
                                )
                                HorizontalDivider()
                                if (!track.albumId.isNullOrEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("Go to Album") },
                                        onClick = {
                                            onNavigateToAlbum(track.albumId!!)
                                            menuTrackIndex = -1
                                        },
                                        leadingIcon = { Icon(Icons.Default.Album, null) },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Add to Playlist") },
                                    onClick = {
                                        addToPlaylistTrackIds = resolvePickerSelection(
                                            mode = PlaylistPickerSeedMode.SINGLE,
                                            tracks = state.tracks,
                                            menuIndex = index,
                                        ).toList()
                                        viewModel.loadAvailablePlaylists()
                                        showAddToPlaylistPicker = true
                                        menuTrackIndex = -1
                                    },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.player_share_track)) },
                                    onClick = {
                                        shareTrack = track
                                        menuTrackIndex = -1
                                    },
                                    leadingIcon = { Icon(Icons.Default.Share, null) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Remove from Playlist") },
                                    onClick = {
                                        viewModel.removeFromPlaylist(track.id)
                                        menuTrackIndex = -1
                                    },
                                    leadingIcon = { Icon(Icons.Default.Remove, null, tint = Color(0xFFE84040)) },
                                )
                            }
                        }
                        } // ReorderableItem
                    }

                    // ADR-0171: unresolved external-import rows (not in Play/Shuffle).
                    if (state.pendingEntries.isNotEmpty()) {
                        item {
                            Text(
                                "Waiting for library (${state.pendingEntries.size})",
                                color = Color(0xFFAAAAAA),
                                fontSize = textBodyM(),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(
                                    horizontal = spacingL(),
                                    vertical = spacingS(),
                                ),
                            )
                        }
                        items(
                            state.pendingEntries.size,
                            key = { i -> "pending-${state.pendingEntries[i].id}" },
                            contentType = { _ -> "pending" },
                        ) { i ->
                            val pending = state.pendingEntries[i]
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = spacingL(), vertical = spacingXS()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        pending.title,
                                        color = Color(0xFF888888),
                                        fontSize = textBodyM(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        listOfNotNull(
                                            pending.artistName,
                                            "Waiting for library",
                                        ).joinToString(" · "),
                                        color = Color(0xFF666666),
                                        fontSize = textLabelM(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { viewModel.removePendingEntry(pending.id) }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Remove pending",
                                        tint = Color(0xFF888888),
                                    )
                                }
                            }
                        }
                    }

                    item { Spacer(Modifier.height(adp(80f))) }
                }
            }
        }
    }
    } // ArtBackdrop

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

    // ── Overwrite Protection (Ask mode) ──
    val showOverwrite by viewModel.showOverwriteModal.collectAsStateWithLifecycle()
    if (showOverwrite) {
        android.app.AlertDialog.Builder(context).apply {
            setTitle("Tracks in your queue")
            setMessage(
                "You have tracks in your Priority Queue. Do you want to clear them and play this playlist, or keep them?",
            )
            setNegativeButton("Keep Queue") { _, _ -> viewModel.resolveOverwrite(false) }
            setPositiveButton("Clear & Play") { _, _ -> viewModel.resolveOverwrite(true) }
            setOnCancelListener { viewModel.resolveOverwrite(false) }
            show()
        }
    }

    // ── Rename dialog ──
    if (showRenameDialog) {
        var newName by remember { mutableStateOf(state.playlist?.name ?: "") }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Playlist") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    placeholder = { Text("Playlist name") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renamePlaylist(newName)
                    showRenameDialog = false
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") } },
        )
    }

    // ── Delete confirmation ──
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Playlist") },
            text = { Text("Delete \"${state.playlist?.name}\"? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deletePlaylist { onBack() }
                    showDeleteConfirm = false
                }) {
                    Text("Delete", color = Color(0xFFE84040))
                }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } },
        )
    }

    // ── Playlist action sheet (⋮ menu) ──
    if (showPlaylistSheet) {
        PlaylistActionSheet(
            onAddSongs = {
                showPlaylistSheet = false
                showAddSongsSheet = true
            },
            onPlayNextAll = {
                viewModel.playNextAll()
                android.widget.Toast.makeText(context, "Playing next", android.widget.Toast.LENGTH_SHORT).show()
                showPlaylistSheet =
                    false
            },
            onAddToQueue = {
                viewModel.addToQueue()
                android.widget.Toast.makeText(context, "Added to queue", android.widget.Toast.LENGTH_SHORT).show()
                showPlaylistSheet =
                    false
            },
            onAddAllToPlaylist = {
                addToPlaylistTrackIds = resolvePickerSelection(
                    mode = PlaylistPickerSeedMode.ALL,
                    tracks = state.tracks,
                ).toList()
                viewModel.loadAvailablePlaylists()
                showAddToPlaylistPicker = true
                showPlaylistSheet = false
            },
            onDownloadAll = {
                viewModel.downloadAll()
                showPlaylistSheet = false
            },
            onSyncFromServer = {
                viewModel.syncFromServer()
                showPlaylistSheet = false
            },
            onSyncToServer = {
                viewModel.syncToServer()
                showPlaylistSheet = false
            },
            onRename = {
                showPlaylistSheet = false
                showRenameDialog = true
            },
            onCopy = {
                viewModel.copyPlaylist()
                showPlaylistSheet = false
            },
            onDelete = {
                showPlaylistSheet = false
                showDeleteConfirm = true
            },
            onRemoveLocal = {
                viewModel.removeLocally()
                showPlaylistSheet = false
                onBack()
            },
            onDismiss = { showPlaylistSheet = false },
        )
    }

    // ── Add to Playlist picker ──
    if (showAddToPlaylistPicker) {
        val selectionEmpty = addToPlaylistTrackIds.isEmpty()
        AlertDialog(
            onDismissRequest = {
                showAddToPlaylistPicker = false
                addToPlaylistTrackIds = emptyList()
            },
            title = { Text("Add to Playlist") },
            text = {
                when {
                    selectionEmpty -> Text("No tracks selected", color = Color(0xFF888888))
                    availablePlaylists.isEmpty() ->
                        Text("No other playlists available", color = Color(0xFF888888))
                    else -> {
                        LazyColumn {
                            itemsIndexed(availablePlaylists) { _, pl ->
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            pl.name,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent = {
                                        Text("${pl.trackCount} tracks", color = Color(0xFF888888))
                                    },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    modifier = Modifier.clickable {
                                        viewModel.addToPlaylist(pl.id, addToPlaylistTrackIds)
                                        showAddToPlaylistPicker = false
                                        addToPlaylistTrackIds = emptyList()
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = {
                        showAddToPlaylistPicker = false
                        addToPlaylistTrackIds = emptyList()
                    },
                ) { Text("Cancel") }
            },
        )
    }

    // ── Add Songs picker (add tracks INTO this playlist) ──
    if (showAddSongsSheet) {
        AddSongsSheet(
            existingTrackIds = state.tracks.map { it.id }.toSet(),
            search = viewModel::searchPickerTracks,
            suggestions = viewModel::pickerSuggestions,
            onAdd = { trackIds ->
                viewModel.addTracksToThisPlaylist(trackIds)
                showAddSongsSheet = false
            },
            onDismiss = { showAddSongsSheet = false },
        )
    }
}

@Composable
private fun RowScope.ActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.weight(1f),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, modifier = Modifier.size(iconSmall()))
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistActionSheet(
    onAddSongs: () -> Unit,
    onPlayNextAll: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddAllToPlaylist: () -> Unit,
    onDownloadAll: () -> Unit,
    onSyncFromServer: () -> Unit,
    onSyncToServer: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onRemoveLocal: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(Modifier.padding(bottom = spacing3XL())) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.width(
                        adp(32f),
                    ).height(adp(4f)).clip(RoundedCornerShape(adp(2f))).background(Color(0xFF444444)),
                )
            }
            Spacer(Modifier.height(spacingL()))
            PlaylistSheetAction(
                "Add Songs",
                "Add tracks to this playlist",
                Icons.Default.Add,
                BrandTeal,
                onAddSongs,
            )
            PlaylistSheetAction(
                "Play Next",
                "Insert all tracks after current",
                Icons.Default.ArrowUpward,
                BrandTeal,
                onPlayNextAll,
            )
            PlaylistSheetAction(
                "Add to Queue",
                "Add all tracks to play queue",
                Icons.AutoMirrored.Filled.QueueMusic,
                BrandPurple,
                onAddToQueue,
            )
            PlaylistSheetAction(
                "Add to Playlist",
                "Add all tracks to another playlist",
                Icons.AutoMirrored.Filled.PlaylistAdd,
                Color(0xFF5B8DEE),
                onAddAllToPlaylist,
            )
            PlaylistSheetAction(
                "Download All",
                "Save all tracks for offline listening",
                Icons.Default.Download,
                BrandTeal,
                onDownloadAll,
            )
            PlaylistSheetAction(
                "Sync from Server",
                "Download tracks for offline",
                Icons.Outlined.Sync,
                BrandTeal,
                onSyncFromServer,
            )
            PlaylistSheetAction(
                "Sync to Server",
                "Push local tracks to server",
                Icons.Default.CloudUpload,
                Color(0xFF5B8DEE),
                onSyncToServer,
            )
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )
            PlaylistSheetAction("Rename", "Change playlist name", Icons.Default.Edit, Color(0xFFCCCCCC), onRename)
            PlaylistSheetAction("Copy", "Duplicate this playlist", Icons.Default.ContentCopy, Color(0xFFCCCCCC), onCopy)
            PlaylistSheetAction(
                "Remove Locally",
                "Delete from library, keep on server",
                Icons.Default.DeleteSweep,
                Color(0xFFE84040),
                onRemoveLocal,
            )
            PlaylistSheetAction(
                "Delete Playlist",
                "Remove permanently from server",
                Icons.Default.Delete,
                Color(0xFFE84040),
                onDelete,
            )
        }
    }
}

@Composable
private fun PlaylistSheetAction(label: String, subtitle: String, icon: ImageVector, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = spacingL(), vertical = adp(14f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(adp(40f)).clip(CircleShape).background(color.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(adp(18f)))
        }
        Spacer(Modifier.width(spacingM()))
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
private fun AnimatedEqBars() {
    val transition = rememberInfiniteTransition(label = "eq")
    val bars = listOf(
        transition.animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            "b1",
        ),
        transition.animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(400, easing = FastOutSlowInEasing, delayMillis = 100), RepeatMode.Reverse),
            "b2",
        ),
        transition.animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(550, easing = FastOutSlowInEasing, delayMillis = 200), RepeatMode.Reverse),
            "b3",
        ),
    )
    Row(
        Modifier.width(12.dp).height(16.dp),
        horizontalArrangement = Arrangement.spacedBy(1.5.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        bars.forEach { anim ->
            Box(
                Modifier.weight(1f).fillMaxHeight(fraction = 0.35f + anim.value * 0.65f)
                    .clip(RoundedCornerShape(1.dp)).background(BrandTeal),
            )
        }
    }
}
