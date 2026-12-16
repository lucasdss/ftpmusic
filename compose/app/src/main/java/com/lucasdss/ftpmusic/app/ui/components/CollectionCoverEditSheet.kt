package com.lucasdss.ftpmusic.app.ui.components

import com.lucasdss.ftpmusic.app.ui.LocalFtpColors

import androidx.compose.material3.MaterialTheme

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lucasdss.ftpmusic.app.data.cover.CollectionCoverPackOrder
import com.lucasdss.ftpmusic.app.data.cover.CoverStylePackPreference
import com.lucasdss.ftpmusic.app.data.cover.DefaultCollectionCoverCatalog
import com.lucasdss.ftpmusic.app.data.cover.UserCoverLibrary
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingM
import com.lucasdss.ftpmusic.app.ui.textLabelS
import com.lucasdss.ftpmusic.app.ui.textMicro
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared cover edit sheet: Style packs (image pick) / Saved / albums / Device / Clear.
 * Opening a pack replaces that source list with a large scrolling gallery.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CollectionCoverEditSheet(
    title: String,
    hasFixedCover: Boolean,
    subject: CollectionCoverSubject,
    collectionName: String,
    onPickLibrary: () -> Unit,
    onPickDevice: () -> Unit,
    onPickSaved: (relativePath: String) -> Unit,
    onPickBundled: (assetPath: String) -> Unit,
    onPickDerived: () -> Unit = {},
    onClear: () -> Unit,
    onSavedRemoved: () -> Unit,
    onDismiss: () -> Unit,
    dominantGenre: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val deps = remember(context) {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            CollectionCoverEditEntryPoint::class.java,
        )
    }
    val catalog = remember(context) { DefaultCollectionCoverCatalog(context.applicationContext) }
    var savedEntries by remember { mutableStateOf<List<UserCoverLibrary.Entry>>(emptyList()) }
    var pendingDelete by remember { mutableStateOf<UserCoverLibrary.Entry?>(null) }
    var deleteUsageCount by remember { mutableStateOf(0) }
    var browsingPackId by rememberSaveable { mutableStateOf<String?>(null) }
    var browsingAssets by remember {
        mutableStateOf<List<DefaultCollectionCoverCatalog.PackAsset>>(emptyList())
    }
    var loadedPackId by remember { mutableStateOf<String?>(null) }
    val browsingLoading = packBrowseIsLoading(browsingPackId, loadedPackId)
    val activePack by deps.coverStylePackPreference().packId.collectAsStateWithLifecycle()
    // Gallery: only packs with own assets (classic aliases anime — hide duplicate).
    val galleryPacks = remember(catalog) { catalog.packsWithOwnCoverAssets() }
    // Alias-only themes (classic → anime) highlight the asset-owning gallery thumb.
    val highlightPackId = remember(activePack, galleryPacks) {
        CollectionCoverPackOrder.galleryHighlightPackId(
            activePackId = activePack,
            galleryPackIds = galleryPacks.map { it.id },
            coverAssetPackId = catalog::coverAssetPackId,
        )
    }
    val packThumbs = remember(activePack, subject, collectionName, dominantGenre, galleryPacks, highlightPackId) {
        CollectionCoverPackOrder.orderedThumbs(
            packs = galleryPacks,
            activePackId = highlightPackId,
            resolveAsset = { packId ->
                when (subject) {
                    CollectionCoverSubject.GENRE ->
                        catalog.resolveGenre(packId, collectionName)?.assetPath

                    CollectionCoverSubject.MIX ->
                        catalog.resolveMix(packId, collectionName, dominantGenre)?.assetPath

                    CollectionCoverSubject.PLAYLIST ->
                        catalog.resolvePlaylist(packId, collectionName, dominantGenre)?.assetPath
                }
            },
        )
    }

    LaunchedEffect(Unit) {
        savedEntries = deps.userCoverLibrary().list()
    }

    LaunchedEffect(browsingPackId) {
        val packId = browsingPackId
        if (packId == null) {
            browsingAssets = emptyList()
            loadedPackId = null
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) { catalog.listAssets(packId) }
        browsingAssets = loaded
        loadedPackId = packId
    }

    val sheetState = rememberModalBottomSheetState()
    LaunchedEffect(browsingPackId) {
        val packId = browsingPackId
        if (packId == null) {
            // A short source menu has no half-expanded anchor. partialExpand()
            // would target a missing anchor after Back.
            if (sheetState.currentValue == SheetValue.Hidden) return@LaunchedEffect
            withFrameNanos { }
            if (
                browsingPackId == null &&
                sheetState.hasPartiallyExpandedState &&
                sheetState.currentValue == SheetValue.Expanded
            ) {
                sheetState.partialExpand()
            }
            return@LaunchedEffect
        }
        snapshotFlow { sheetState.currentValue to sheetState.targetValue }
            .first { (current, target) -> current != SheetValue.Hidden && current == target }
        withFrameNanos { }
        if (browsingPackId == packId && sheetState.currentValue != SheetValue.Expanded) {
            sheetState.expand()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
        modifier = Modifier.semantics { testTag = "collection_cover_edit_sheet" },
    ) {
        val browsePack = browsingPackId
        Column(
            Modifier
                .then(if (browsePack != null) Modifier.fillMaxHeight() else Modifier)
                .ftpSheetBody()
                .then(
                    if (browsePack == null) {
                        Modifier.verticalScroll(rememberScrollState())
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(Modifier.fillMaxWidth().padding(top = spacingS()), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .width(32.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(LocalFtpColors.current.dimmed),
                )
            }
            Column(Modifier.padding(horizontal = spacingXL(), vertical = spacingM())) {
                FittingText(
                    text = title,
                    color = Color.White,
                    fontSize = textHeadingM(),
                    minFontSize = textMicro(),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Cover art",
                    color = LocalFtpColors.current.muted,
                    fontSize = textBodyM(),
                )
            }
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )

            if (browsePack != null) {
                val packLabel = catalog.packs().firstOrNull { it.id == browsePack }?.label ?: browsePack
                PackCoverBrowser(
                    packLabel = packLabel,
                    loading = browsingLoading,
                    assets = browsingAssets,
                    imageData = { catalog.assetUri(it.assetPath) },
                    onBack = { browsingPackId = null },
                    onPick = onPickBundled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
            if (browsePack == null && packThumbs.isNotEmpty()) {
                Text(
                    "Style packs",
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelS(),
                    modifier = Modifier.padding(horizontal = spacingXL(), vertical = spacingS()),
                )
                Text(
                    "Tap a pack to choose an image",
                    color = Color(0xFF666666),
                    fontSize = textMicro(),
                    modifier = Modifier.padding(horizontal = spacingXL()).padding(bottom = spacingS()),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = spacingXL()),
                    horizontalArrangement = Arrangement.spacedBy(spacingS()),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = spacingM())
                        .semantics { testTag = "collection_cover_edit_defaults" },
                ) {
                    items(packThumbs, key = { it.packId }) { thumb ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            AsyncImage(
                                model = catalog.assetUri(thumb.assetPath),
                                contentDescription = thumb.label,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(
                                        1.dp,
                                        galleryThumbBorderColor(
                                            highlighted = thumb.packId == highlightPackId,
                                            primary = MaterialTheme.colorScheme.primary,
                                            secondary = MaterialTheme.colorScheme.secondary,
                                            unselected = LocalFtpColors.current.navUnselected,
                                        ),
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable { browsingPackId = thumb.packId },
                            )
                            Text(
                                thumb.label,
                                color = LocalFtpColors.current.muted,
                                fontSize = textMicro(),
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
                // Opt-in track collage for mixes/playlists (DERIVED fixed kind).
                if (subject == CollectionCoverSubject.MIX || subject == CollectionCoverSubject.PLAYLIST) {
                    TextButton(
                        onClick = onPickDerived,
                        modifier = Modifier.padding(horizontal = spacingXL()),
                    ) {
                        Text("Track collage", color = MaterialTheme.colorScheme.primary)
                    }
                }
                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.06f),
                    modifier = Modifier.padding(horizontal = spacingL()),
                )
            }

            if (browsePack == null && savedEntries.isNotEmpty()) {
                Text(
                    "Saved",
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelS(),
                    modifier = Modifier.padding(horizontal = spacingXL(), vertical = spacingS()),
                )
                Text(
                    "Tap to use · long-press to remove",
                    color = Color(0xFF666666),
                    fontSize = textMicro(),
                    modifier = Modifier.padding(horizontal = spacingXL()).padding(bottom = spacingS()),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = spacingXL()),
                    horizontalArrangement = Arrangement.spacedBy(spacingS()),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = spacingM())
                        .semantics { testTag = "collection_cover_edit_saved" },
                ) {
                    items(savedEntries, key = { it.id }) { entry ->
                        AsyncImage(
                            model = entry.absolutePath,
                            contentDescription = "Saved cover",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(72.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .combinedClickable(
                                    onClick = { onPickSaved(entry.relativePath) },
                                    onLongClick = {
                                        scope.launch {
                                            deleteUsageCount =
                                                deps.userCoverLibrary().pointerCount(entry.relativePath)
                                            pendingDelete = entry
                                        }
                                    },
                                ),
                        )
                    }
                }
                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.06f),
                    modifier = Modifier.padding(horizontal = spacingL()),
                )
            }

            if (browsePack == null) {
                CoverEditAction(
                    label = "From albums",
                    icon = Icons.Default.PhotoLibrary,
                    color = MaterialTheme.colorScheme.primary,
                    testTag = "collection_cover_edit_library",
                    onClick = onPickLibrary,
                )
                CoverEditAction(
                    label = "From Device",
                    icon = Icons.Default.Image,
                    color = MaterialTheme.colorScheme.primary,
                    testTag = "collection_cover_edit_device",
                    onClick = onPickDevice,
                )
                if (hasFixedCover) {
                    CoverEditAction(
                        label = "Clear cover",
                        icon = Icons.Default.Clear,
                        color = Color(0xFFE84040),
                        testTag = "collection_cover_edit_clear",
                        onClick = onClear,
                    )
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        val usage = deleteUsageCount
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove saved image?") },
            text = {
                Text(
                    if (usage > 0) {
                        "Used by $usage collection${if (usage == 1) "" else "s"}. " +
                            "Those covers will clear; the image will be deleted permanently."
                    } else {
                        "This image will be deleted permanently. Collections keep other covers."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            deps.userCoverLibrary().deleteAndClearPointers(entry.id)
                            savedEntries = deps.userCoverLibrary().list()
                            pendingDelete = null
                            onSavedRemoved()
                        }
                    },
                ) { Text("Remove", color = Color(0xFFE84040)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun CoverEditAction(label: String, icon: ImageVector, color: Color, testTag: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = spacingL())
            .semantics { this.testTag = testTag },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(color.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(label, color = Color.White, fontSize = textBodyM(), fontWeight = FontWeight.Medium)
    }
    HorizontalDivider(color = Color.White.copy(alpha = 0.04f), modifier = Modifier.padding(horizontal = spacingL()))
}

/** Minimum cell size for the pack gallery. Not scaled, so phones stay at two columns. */
internal val PackCoverBrowseMinCell = 140.dp

private val PackCoverBrowseDecode = 180.dp

private const val PACK_ASSET_CONTENT_TYPE = "pack-asset"

/**
 * True from the moment a pack is chosen until that pack's assets are stored.
 * Keeps the first frame on the spinner instead of the empty-pack message.
 */
internal fun packBrowseIsLoading(selectedPackId: String?, loadedPackId: String?): Boolean =
    selectedPackId != null && selectedPackId != loadedPackId

/**
 * Gallery thumb border: high-luminance primaries (Noir, Futuristic cyan) use
 * [secondary] so the highlight still reads; unselected uses [unselected]
 * instead of faded primary.
 */
internal fun galleryThumbBorderColor(
    highlighted: Boolean,
    primary: Color,
    secondary: Color,
    unselected: Color,
): Color {
    if (!highlighted) return unselected
    return if (primary.luminance() > 0.6f) secondary else primary
}

/** TalkBack name for a bundled pack file, e.g. genres/thrash-metal.webp → "Genre, Thrash metal". */
internal fun packAssetContentDescription(folder: String, fileName: String): String {
    val kind = when (folder) {
        "genres" -> "Genre"
        "mixes" -> "Mix"
        "playlists" -> "Playlist"
        else -> sentenceCase(folder)
    }
    val name = sentenceCase(fileName.substringBeforeLast('.'))
    return if (name.isEmpty()) kind else "$kind, $name"
}

private fun sentenceCase(raw: String): String {
    val normalized = raw
        .replace('_', ' ')
        .replace('-', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
        .lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return ""
    return normalized.replaceFirstChar { char ->
        if (char.isLowerCase()) char.titlecase(Locale.ROOT) else char.toString()
    }
}

/**
 * Full-height pack gallery. The grid is the only scroller; callers hide other cover sources.
 */
@Composable
internal fun PackCoverBrowser(
    packLabel: String,
    loading: Boolean,
    assets: List<DefaultCollectionCoverCatalog.PackAsset>,
    imageData: (DefaultCollectionCoverCatalog.PackAsset) -> Any,
    onBack: () -> Unit,
    onPick: (assetPath: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val decodePx = remember(density) {
        with(density) { PackCoverBrowseDecode.roundToPx().coerceAtLeast(1) }
    }
    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingXL(), vertical = spacingS()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onBack,
                modifier = Modifier.semantics { testTag = "collection_cover_pack_back" },
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("Back", color = MaterialTheme.colorScheme.primary)
            }
            Text(
                packLabel,
                color = Color.White,
                fontSize = textLabelS(),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = spacingS()),
            )
        }
        when {
            loading -> {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                }
            }

            assets.isEmpty() -> {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = spacingXL()),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "No images in this pack",
                        color = LocalFtpColors.current.muted,
                        fontSize = textBodyM(),
                    )
                }
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = PackCoverBrowseMinCell),
                    contentPadding = PaddingValues(horizontal = spacingXL()),
                    horizontalArrangement = Arrangement.spacedBy(spacingS()),
                    verticalArrangement = Arrangement.spacedBy(spacingS()),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .semantics { testTag = "collection_cover_pack_browser" },
                ) {
                    items(
                        items = assets,
                        key = { it.assetPath },
                        contentType = { _ -> PACK_ASSET_CONTENT_TYPE },
                    ) { asset ->
                        PackCoverTile(
                            context = context,
                            decodePx = decodePx,
                            modelData = imageData(asset),
                            contentDescription = packAssetContentDescription(asset.folder, asset.fileName),
                            onClick = { onPick(asset.assetPath) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PackCoverTile(
    context: Context,
    decodePx: Int,
    modelData: Any,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val request = remember(modelData, decodePx, context) {
        ImageRequest.Builder(context)
            .data(modelData)
            .size(decodePx)
            .memoryCacheKey("$modelData@$decodePx")
            .crossfade(false)
            .bitmapConfig(Bitmap.Config.RGB_565)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(LocalFtpColors.current.surface)
            .clickable(
                onClickLabel = "Use as cover",
                role = Role.Button,
                onClick = onClick,
            ),
    )
}

/**
 * Auto-open sheet only when crop/picker not mid-flight.
 * Rotation restores [pendingCropUri]; [LaunchedEffect] must not re-open sheet on top.
 */
fun canAutoOpenCoverEditSheet(hasPendingCrop: Boolean, showAlbumPicker: Boolean): Boolean =
    !hasPendingCrop && !showAlbumPicker

/** Controller for long-press / button cover edit on one collection. */
class CollectionCoverEditController(
    val openSheet: () -> Unit,
    val openLibrary: () -> Unit,
    val openDevice: () -> Unit,
    val clear: () -> Unit,
)

/**
 * Remembers picker/crop/sheet state and renders overlays.
 * Call from any screen; use [CollectionCoverEditController] for buttons / long-press.
 */
@Composable
fun rememberCollectionCoverEditController(
    title: String,
    hasFixedCover: Boolean,
    onLibraryCover: (coverArtId: String) -> Unit,
    onCroppedBitmap: (Bitmap) -> Unit,
    onClear: () -> Unit,
    onLoadFailed: () -> Unit,
    onExportFailed: () -> Unit,
    onIdleDismiss: () -> Unit = {},
    subject: CollectionCoverSubject = CollectionCoverSubject.MIX,
    collectionName: String = title,
    dominantGenre: String? = null,
    onSavedCover: (relativePath: String) -> Unit = {},
    onBundledCover: (assetPath: String) -> Unit = {},
    onDerivedCover: () -> Unit = {},
    onSavedRemoved: () -> Unit = {},
): CollectionCoverEditController {
    val coverStore = rememberCollectionCoverStore()
    var showSheet by rememberSaveable { mutableStateOf(false) }
    var showAlbumPicker by rememberSaveable { mutableStateOf(false) }
    var pendingCropUri by rememberSaveable { mutableStateOf<Uri?>(null) }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            pendingCropUri = uri
        } else {
            onIdleDismiss()
        }
    }

    if (showSheet) {
        CollectionCoverEditSheet(
            title = title,
            hasFixedCover = hasFixedCover,
            subject = subject,
            collectionName = collectionName,
            dominantGenre = dominantGenre,
            onPickLibrary = {
                showSheet = false
                showAlbumPicker = true
            },
            onPickDevice = {
                showSheet = false
                photoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            onPickSaved = { path ->
                showSheet = false
                onSavedCover(path)
            },
            onPickBundled = { path ->
                showSheet = false
                onBundledCover(path)
            },
            onPickDerived = {
                showSheet = false
                onDerivedCover()
            },
            onClear = {
                showSheet = false
                onClear()
            },
            onSavedRemoved = onSavedRemoved,
            onDismiss = {
                showSheet = false
                onIdleDismiss()
            },
        )
    }

    if (showAlbumPicker) {
        AlbumCoverPickerSheet(
            onPicked = { coverArtId ->
                showAlbumPicker = false
                onLibraryCover(coverArtId)
            },
            onDismiss = {
                showAlbumPicker = false
                onIdleDismiss()
            },
        )
    }

    pendingCropUri?.let { cropUri ->
        CoverCropDialog(
            uri = cropUri,
            coverStore = coverStore,
            onConfirm = { cropped ->
                pendingCropUri = null
                onCroppedBitmap(cropped)
            },
            onDismiss = {
                pendingCropUri = null
                onIdleDismiss()
            },
            onLoadFailed = {
                pendingCropUri = null
                onLoadFailed()
            },
            onExportFailed = {
                pendingCropUri = null
                onExportFailed()
            },
        )
    }

    return CollectionCoverEditController(
        openSheet = {
            if (canAutoOpenCoverEditSheet(
                    hasPendingCrop = pendingCropUri != null,
                    showAlbumPicker = showAlbumPicker,
                )
            ) {
                showSheet = true
            }
        },
        openLibrary = { showAlbumPicker = true },
        openDevice = {
            photoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        clear = onClear,
    )
}

/**
 * Host that renders [content] with a [CollectionCoverEditController] receiver.
 */
@Composable
fun CollectionCoverEditHost(
    title: String,
    hasFixedCover: Boolean,
    onLibraryCover: (coverArtId: String) -> Unit,
    onCroppedBitmap: (Bitmap) -> Unit,
    onClear: () -> Unit,
    onLoadFailed: () -> Unit,
    onExportFailed: () -> Unit,
    subject: CollectionCoverSubject = CollectionCoverSubject.MIX,
    collectionName: String = title,
    dominantGenre: String? = null,
    onSavedCover: (relativePath: String) -> Unit = {},
    onBundledCover: (assetPath: String) -> Unit = {},
    onDerivedCover: () -> Unit = {},
    onSavedRemoved: () -> Unit = {},
    content: @Composable CollectionCoverEditController.() -> Unit,
) {
    val controller = rememberCollectionCoverEditController(
        title = title,
        hasFixedCover = hasFixedCover,
        onLibraryCover = onLibraryCover,
        onCroppedBitmap = onCroppedBitmap,
        onClear = onClear,
        onLoadFailed = onLoadFailed,
        onExportFailed = onExportFailed,
        onIdleDismiss = {},
        subject = subject,
        collectionName = collectionName,
        dominantGenre = dominantGenre,
        onSavedCover = onSavedCover,
        onBundledCover = onBundledCover,
        onDerivedCover = onDerivedCover,
        onSavedRemoved = onSavedRemoved,
    )
    controller.content()
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CollectionCoverEditEntryPoint {
    fun userCoverLibrary(): UserCoverLibrary
    fun coverStylePackPreference(): CoverStylePackPreference
}
