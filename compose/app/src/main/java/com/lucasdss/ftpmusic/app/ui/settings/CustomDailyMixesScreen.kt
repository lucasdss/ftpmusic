package com.lucasdss.ftpmusic.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lucasdss.ftpmusic.app.data.repository.CustomMix
import com.lucasdss.ftpmusic.app.data.repository.DailyMixRepository
import com.lucasdss.ftpmusic.app.data.repository.MixFilters
import com.lucasdss.ftpmusic.app.di.ServerConfigState
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.LocalMiniPlayerBottomContentPadding
import com.lucasdss.ftpmusic.app.ui.TextRole
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.onAccentFor
import com.lucasdss.ftpmusic.app.ui.art.ArtBackdrop
import com.lucasdss.ftpmusic.app.ui.art.rememberCoverScheme
import com.lucasdss.ftpmusic.app.ui.asp
import com.lucasdss.ftpmusic.app.ui.components.CollectionCoverArt
import com.lucasdss.ftpmusic.app.ui.components.CollectionCoverEditHost
import com.lucasdss.ftpmusic.app.ui.components.CollectionCoverSubject
import com.lucasdss.ftpmusic.app.ui.components.DetailBackButton
import com.lucasdss.ftpmusic.app.ui.components.FittingText
import com.lucasdss.ftpmusic.app.ui.components.SectionCard
import com.lucasdss.ftpmusic.app.ui.components.SectionDivider
import com.lucasdss.ftpmusic.app.ui.components.SectionToggleRow
import com.lucasdss.ftpmusic.app.ui.components.SettingsPageScaffold
import com.lucasdss.ftpmusic.app.ui.components.rememberResolvedCollectionCover
import com.lucasdss.ftpmusic.app.ui.components.settingsTextFieldColors
import com.lucasdss.ftpmusic.app.ui.knobSize
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingL
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelM
import com.lucasdss.ftpmusic.app.ui.textLabelS
import com.lucasdss.ftpmusic.app.ui.textMicro
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private val ORANGE = Color(0xFFFFA726)
private val RED = Color(0xFFE84040)

/** Settings page: manage up to 20 named Custom Daily Mixes with composite
 *  filters (genres + decades + artists). */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CustomDailyMixesScreen(onBack: () -> Unit = {}, viewModel: CustomDailyMixesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val toast by viewModel.toast.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(toast) {
        val message = toast ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearToast()
    }

    val editor = state.editor
    BackHandler(enabled = editor != null && state.pendingLeave == null) {
        if (viewModel.requestLeave(MixLeaveTarget.Settings)) onBack()
    }

    // The shell Scaffold already insets this route and does not consume those
    // insets. Default contentWindowInsets would apply the status bar and the
    // navigation bar again, leaving a LocalFtpColors.current.background band under the list and editor.
    Scaffold(
        modifier = Modifier.fillMaxSize().background(LocalFtpColors.current.background),
        containerColor = LocalFtpColors.current.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            // Content insets are zero so the page reaches the shell edge. The
            // overlay mini still covers this slot, so lift only the toast.
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = LocalMiniPlayerBottomContentPadding.current),
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (editor != null) {
                MixEditor(editor = editor, state = state, viewModel = viewModel)
            } else {
                MixList(state = state, onBack = onBack, viewModel = viewModel)
            }
        }
    }
    if (editor != null && state.pendingLeave != null) {
        UnsavedMixSheet(
            canSave = viewModel.canSave(editor),
            saving = state.isSaving,
            onSave = { viewModel.commitPendingLeave(onBack) },
            onStay = viewModel::stay,
            onIgnore = { viewModel.ignorePendingLeave(onBack) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnsavedMixSheet(
    canSave: Boolean,
    saving: Boolean,
    onSave: () -> Unit,
    onStay: () -> Unit,
    onIgnore: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onStay,
        containerColor = LocalFtpColors.current.surface,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            Modifier
                .ftpSheetBody()
                .padding(horizontal = 20.dp),
        ) {
            Text(
                "Save this mix?",
                color = Color.White,
                fontSize = textHeadingL(),
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (canSave) {
                    "Save this mix before leaving, or ignore the changes."
                } else {
                    "Add a name and at least one source to save. You can stay, or ignore these changes."
                },
                color = LocalFtpColors.current.muted,
                fontSize = textBodyM(),
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onSave,
                enabled = canSave && !saving,
                modifier = Modifier.fillMaxWidth().semantics { testTag = "mix_leave_save" },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onStay,
                modifier = Modifier.fillMaxWidth().semantics { testTag = "mix_leave_stay" },
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("Stay", color = Color.White, fontWeight = FontWeight.SemiBold)
            }
            TextButton(
                onClick = onIgnore,
                modifier = Modifier.fillMaxWidth().semantics { testTag = "mix_leave_ignore" },
            ) {
                Text("Ignore", color = LocalFtpColors.current.muted, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

// ─── List ─────────────────────────────────────────────────────────────────────

@Composable
private fun MixList(state: CustomDailyMixesUiState, onBack: () -> Unit, viewModel: CustomDailyMixesViewModel) {
    SettingsPageScaffold(title = "Custom Daily Mixes", onBack = onBack) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${state.mixes.size} / ${DailyMixRepository.MAX_MIXES} configured",
                color = LocalFtpColors.current.navUnselected,
                fontSize = textLabelS(),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { viewModel.openNew() },
                enabled = !state.atCapacity,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = Color(0x14FFFFFF),
                    disabledContentColor = LocalFtpColors.current.dimmed,
                ),
                shape = RoundedCornerShape(20.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.semantics { testTag = "custom_mixes_add" },
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add", fontSize = textLabelM(), fontWeight = FontWeight.Bold)
            }
        }

        Text(
            "Drag to set Home shelf order",
            color = LocalFtpColors.current.navUnselected,
            fontSize = textLabelS(),
            modifier = Modifier.padding(bottom = 8.dp),
        )

        if (state.atCapacity) {
            Box(
                Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(ORANGE.copy(alpha = 0.1f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    "Limit reached (${DailyMixRepository.MAX_MIXES}). Delete a mix to add another.",
                    color = ORANGE,
                    fontSize = textLabelM(),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (state.mixes.isEmpty()) {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("No mixes yet", color = LocalFtpColors.current.navUnselected, fontSize = textBodyM(), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Tap \"Add\" to create your first custom Daily Mix.",
                    color = LocalFtpColors.current.muted,
                    fontSize = textLabelM(),
                )
            }
            return@SettingsPageScaffold
        }

        val listState = rememberLazyListState()
        val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
            val fromId = from.key as? Long ?: return@rememberReorderableLazyListState
            val toId = to.key as? Long ?: return@rememberReorderableLazyListState
            val fromIdx = state.mixes.indexOfFirst { it.id == fromId }
            val toIdx = state.mixes.indexOfFirst { it.id == toId }
            if (fromIdx >= 0 && toIdx >= 0) viewModel.applyLocalReorder(fromIdx, toIdx)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.mixes, key = { it.id }) { mix ->
                ReorderableItem(reorderableState, key = mix.id) {
                    MixRow(
                        mix = mix,
                        missing = state.missingGenres[mix.id].orEmpty(),
                        onEdit = { viewModel.openEditor(mix) },
                        onDelete = { viewModel.delete(mix) },
                        dragHandle = {
                            Icon(
                                Icons.Default.DragHandle,
                                contentDescription = "Reorder",
                                tint = Color(0xFF666666),
                                modifier = Modifier
                                    .size(knobSize() * 2)
                                    .draggableHandle()
                                    .semantics { testTag = "custom_mix_drag_${mix.id}" },
                            )
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MixRow(
    mix: CustomMix,
    missing: List<String>,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    dragHandle: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(LocalFtpColors.current.surface)
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .semantics { testTag = "custom_mix_row_${mix.id}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        dragHandle()
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            FittingText(
                text = mix.name,
                color = Color.White,
                fontSize = textBodyM(),
                minFontSize = textMicro(),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                dimensionBadges(
                    mix.filters,
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.secondary,
                ).forEach { (label, color) ->
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(color.copy(alpha = 0.13f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(label, color = color, fontSize = textLabelS(), fontWeight = FontWeight.SemiBold)
                    }
                }
                if (mix.isDefault) {
                    Text("auto", color = LocalFtpColors.current.navUnselected, fontSize = textLabelS())
                }
                if (mix.autoCache) {
                    Icon(Icons.Default.ArrowDownward, "Auto-cache on", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                }
            }
            FittingText(
                text = sourceLabel(mix.filters),
                color = Color(0xFF666666),
                fontSize = textLabelS(),
                minFontSize = textMicro(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (missing.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Warning, null, tint = RED, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                    FittingText(
                        text = "Missing: ${missing.joinToString(", ")}",
                        color = RED,
                        fontSize = textLabelS(),
                        minFontSize = textMicro(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        IconButton(
            onClick = onEdit,
            modifier = Modifier.semantics { testTag = "custom_mix_edit_${mix.id}" },
        ) {
            Icon(Icons.Default.Tune, "Edit mix", tint = LocalFtpColors.current.navUnselected, modifier = Modifier.size(16.dp))
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.semantics { testTag = "custom_mix_delete_${mix.id}" },
        ) {
            Icon(Icons.Default.Close, "Delete mix", tint = LocalFtpColors.current.navUnselected, modifier = Modifier.size(16.dp))
        }
    }
}

private fun dimensionBadges(
    filters: MixFilters,
    primary: Color,
    secondary: Color,
): List<Pair<String, Color>> {
    val badges = mutableListOf<Pair<String, Color>>()
    if (filters.genres.isNotEmpty()) badges += "Genre" to primary
    if (filters.decades.isNotEmpty()) badges += "Decade" to ORANGE
    if (filters.artistIds.isNotEmpty() || filters.includeFavoriteArtists) {
        badges += "Artists" to secondary
    }
    return badges
}

private fun sourceLabel(filters: MixFilters): String {
    val parts = mutableListOf<String>()
    if (filters.genres.isNotEmpty()) {
        val shown = filters.genres.take(2).joinToString(", ")
        parts += if (filters.genres.size > 2) "$shown +${filters.genres.size - 2}" else shown
    }
    if (filters.decades.isNotEmpty()) parts += filters.decades.joinToString(", ")
    if (filters.includeFavoriteArtists) {
        parts += if (filters.artistIds.isEmpty()) {
            "All favorites"
        } else {
            "Favorites +${filters.artistIds.size}"
        }
    } else if (filters.artistIds.isNotEmpty()) {
        parts += "${filters.artistIds.size} artist${if (filters.artistIds.size != 1) "s" else ""}"
    }
    return parts.joinToString(" · ")
}

// ─── Editor ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MixEditor(editor: MixEditorState, state: CustomDailyMixesUiState, viewModel: CustomDailyMixesViewModel) {
    val mixName = editor.name.ifBlank { "Mix" }
    val dominantGenre = editor.genres.firstOrNull { it.isNotBlank() }
    val coverKind = if (editor.clearFixedCover) null else editor.fixedCoverKind
    val coverValue = if (editor.clearFixedCover) null else editor.fixedCoverValue
    val resolvedCover = rememberResolvedCollectionCover(
        name = mixName,
        fixedCoverKind = coverKind,
        fixedCoverValue = coverValue,
        derivedCoverArtIds = emptyList(),
        subject = CollectionCoverSubject.MIX,
        dominantGenre = dominantGenre,
        scope = "mix|editor|${editor.mixId ?: "new"}",
    )
    val serverScope = ServerConfigState.value.url.ifBlank { "default" }
    val coverScheme = rememberCoverScheme(cover = resolvedCover, serverScope = serverScope)

    ArtBackdrop(scheme = coverScheme) {
        Column(Modifier.fillMaxSize()) {
            // Top bar — leaf insets (20.dp) like SettingsPageScaffold
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DetailBackButton(
                    onBack = { viewModel.requestLeave(MixLeaveTarget.List) },
                    inset = false,
                )
                FittingText(
                    text = if (editor.isNew) "New Mix" else "Edit Mix",
                    color = Color.White,
                    fontSize = textHeadingL(),
                    minFontSize = textMicro(),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                if (!editor.isNew) {
                    IconButton(
                        onClick = viewModel::requestDelete,
                        modifier = Modifier.semantics { testTag = "mix_editor_trash" },
                    ) {
                        Icon(Icons.Default.Delete, "Delete mix", tint = RED, modifier = Modifier.size(18.dp))
                    }
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MixCoverEditorSection(editor = editor, viewModel = viewModel)

                Column(
                    Modifier.padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
            if (editor.pendingDelete) {
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(RED.copy(alpha = 0.12f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FittingText(
                        text = "Delete \"${editor.name}\"?",
                        color = Color.White,
                        fontSize = textLabelM(),
                        minFontSize = textMicro(),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = viewModel::cancelDelete,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0x14FFFFFF),
                            contentColor = Color(0xFFCCCCCC),
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Cancel", fontSize = textLabelS(), fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = viewModel::confirmDelete,
                        colors = ButtonDefaults.buttonColors(containerColor = RED, contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.semantics { testTag = "mix_editor_delete_confirm" },
                    ) {
                        Text("Delete", fontSize = textLabelS(), fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Name
            Column {
                Text("MIX NAME", color = LocalFtpColors.current.dimmed, fontSize = textLabelS(), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = editor.name,
                    onValueChange = viewModel::setName,
                    singleLine = true,
                    placeholder = { Text("Give it a name…", color = LocalFtpColors.current.navUnselected) },
                    colors = settingsTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().semantics { testTag = "mix_editor_name" },
                )
                Text(
                    "${editor.name.length}/${DailyMixRepository.NAME_MAX}",
                    color = LocalFtpColors.current.navUnselected,
                    fontSize = textLabelS(),
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }

            // Suggestions
            Column {
                Text("SUGGESTIONS", color = LocalFtpColors.current.navUnselected, fontSize = textLabelS(), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                val suggestions = remember(editor.activeTab, editor.genres, editor.decades) {
                    viewModel.suggestions(editor)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    suggestions.forEach { suggestion ->
                        SuggestionChip(
                            text = suggestion,
                            selected = editor.name == suggestion,
                            onClick = { viewModel.setName(suggestion) },
                        )
                    }
                }
            }

            // Source tabs (cumulative — switching keeps every dimension)
            Column {
                Text("SOURCE (combine freely)", color = LocalFtpColors.current.dimmed, fontSize = textLabelS(), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SourceTab(
                        label = "Genre (${editor.genres.size})",
                        color = MaterialTheme.colorScheme.primary,
                        selected = editor.activeTab == DailyMixRepository.KIND_GENRES,
                        onClick = { viewModel.setActiveTab(DailyMixRepository.KIND_GENRES) },
                        tag = "source_tab_genres",
                    )
                    SourceTab(
                        label = "Decade (${editor.decades.size})",
                        color = ORANGE,
                        selected = editor.activeTab == DailyMixRepository.KIND_DECADES,
                        onClick = { viewModel.setActiveTab(DailyMixRepository.KIND_DECADES) },
                        tag = "source_tab_decades",
                    )
                    SourceTab(
                        label = "Artists (${editor.artistIds.size + if (editor.includeFavoriteArtists) 1 else 0})",
                        color = MaterialTheme.colorScheme.secondary,
                        selected = editor.activeTab == DailyMixRepository.KIND_FAVORITE_ARTISTS,
                        onClick = { viewModel.setActiveTab(DailyMixRepository.KIND_FAVORITE_ARTISTS) },
                        tag = "source_tab_favoriteArtists",
                    )
                }
                Text(
                    "Tracks must match every dimension you fill (Rock ∩ 90s). " +
                        "Multiple picks in one dimension are any-of.",
                    color = LocalFtpColors.current.navUnselected,
                    fontSize = textLabelS(),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            when (editor.activeTab) {
                DailyMixRepository.KIND_GENRES -> GenresSection(editor, state, viewModel)
                DailyMixRepository.KIND_DECADES -> DecadesSection(editor, viewModel)
                else -> ArtistsSection(editor, state, viewModel)
            }

            SectionCard {
                SectionToggleRow(
                    label = "Auto-Cache Mix",
                    subtitle = if (editor.autoCache) {
                        "New tracks will be cached when this mix regenerates"
                    } else {
                        "Off — tracks cached only when added to queue"
                    },
                    checked = editor.autoCache,
                    onToggle = viewModel::setAutoCache,
                    testTagId = "mix_editor_autocache",
                )
                SectionDivider()
                SectionToggleRow(
                    label = "Fill from other mixes",
                    subtitle = if (editor.allowCrossMixFill) {
                        "Fill remaining slots from your other mix pools"
                    } else {
                        "When this mix is short, keep it smaller — no tracks from other mixes"
                    },
                    checked = editor.allowCrossMixFill,
                    onToggle = viewModel::setAllowCrossMixFill,
                    testTagId = "mix_editor_cross_mix_fill",
                )
            }

            Spacer(Modifier.height(8.dp))
                } // form column
            } // scroll

            // Sticky footer sits in the overlay mini band (ADR-0187) — pad like Library FABs.
            val miniBottomPad = LocalMiniPlayerBottomContentPadding.current
            Button(
                onClick = viewModel::save,
                enabled = viewModel.canSave(editor) && !state.isSaving,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = Color(0x14FFFFFF),
                    disabledContentColor = LocalFtpColors.current.dimmed,
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 16.dp + miniBottomPad)
                    .semantics { testTag = "mix_editor_save" },
            ) {
                Text(
                    if (editor.isNew) "Add Mix" else "Save Changes",
                    fontSize = textHeadingS(),
                    fontWeight = FontWeight.Bold,
                )
            }
        } // root column
    } // ArtBackdrop
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GenresSection(
    editor: MixEditorState,
    state: CustomDailyMixesUiState,
    viewModel: CustomDailyMixesViewModel,
) {
    val visible = viewModel.visibleGenres(editor)
    // Selected genres that vanished from the library have no chip in
    // `state.genres`; render them explicitly so they can be removed.
    val missingSelected = editor.genres
        .filter { name -> state.genres.none { it.name == name } }
        .sorted()
    Column {
        Text(
            "GENRES (${editor.genres.size} selected)",
            color = LocalFtpColors.current.navUnselected,
            fontSize = textLabelS(),
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            missingSelected.forEach { name ->
                PickChip(
                    text = "$name ✕",
                    color = RED,
                    selected = true,
                    onClick = { viewModel.toggleGenre(name) },
                    tag = "genre_chip_$name",
                )
            }
            visible.forEach { genre ->
                PickChip(
                    text = genre.name,
                    color = MaterialTheme.colorScheme.primary,
                    selected = genre.name in editor.genres,
                    onClick = { viewModel.toggleGenre(genre.name) },
                    tag = "genre_chip_${genre.name}",
                )
            }
        }
        if (viewModel.hasMoreGenres(editor)) {
            TextButton(
                onClick = viewModel::loadMoreGenres,
                modifier = Modifier.semantics { testTag = "genre_load_more" },
            ) {
                Text("Load more (${viewModel.remainingGenres(editor)} left)", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecadesSection(editor: MixEditorState, viewModel: CustomDailyMixesViewModel) {
    Column {
        Text(
            "DECADES (${editor.decades.size} selected)",
            color = LocalFtpColors.current.navUnselected,
            fontSize = textLabelS(),
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DailyMixRepository.DECADE_RANGES.keys.forEach { decade ->
                PickChip(
                    text = decade,
                    color = ORANGE,
                    selected = decade in editor.decades,
                    onClick = { viewModel.toggleDecade(decade) },
                    tag = "decade_chip_$decade",
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistsSection(
    editor: MixEditorState,
    state: CustomDailyMixesUiState,
    viewModel: CustomDailyMixesViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Legacy dynamic favorites
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(LocalFtpColors.current.surface)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                FittingText(
                    text = "All favorite artists",
                    color = Color.White,
                    fontSize = textBodyM(),
                    minFontSize = textMicro(),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth(),
                )
                FittingText(
                    text = "Dynamically includes every artist you thumb-up",
                    color = Color(0xFF666666),
                    fontSize = textLabelS(),
                    minFontSize = textMicro(),
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Switch(
                checked = editor.includeFavoriteArtists,
                onCheckedChange = viewModel::setIncludeFavoriteArtists,
                colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.secondary),
                modifier = Modifier.semantics { testTag = "artist_favorites_toggle" },
            )
        }

        OutlinedTextField(
            value = editor.artistQuery,
            onValueChange = viewModel::setArtistQuery,
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null, tint = LocalFtpColors.current.navUnselected, modifier = Modifier.size(18.dp)) },
            placeholder = { Text("Search artists…", color = LocalFtpColors.current.navUnselected) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f),
                unfocusedBorderColor = Color(0x14FFFFFF),
                cursorColor = MaterialTheme.colorScheme.secondary,
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().semantics { testTag = "artist_search" },
        )

        // Selected chips
        if (editor.artistIds.isNotEmpty()) {
            Text(
                "SELECTED (${editor.artistIds.size})",
                color = LocalFtpColors.current.navUnselected,
                fontSize = textLabelS(),
                fontWeight = FontWeight.Bold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                editor.artistIds.forEach { id ->
                    val name = state.selectedArtistNames[id] ?: id
                    PickChip(
                        text = "$name ✕",
                        color = MaterialTheme.colorScheme.secondary,
                        selected = true,
                        onClick = { viewModel.toggleArtist(ArtistOption(id, name, false)) },
                        tag = "artist_chip_$id",
                    )
                }
            }
        }

        // Results
        if (editor.artistResults.isNotEmpty()) {
            Text("RESULTS", color = LocalFtpColors.current.navUnselected, fontSize = textLabelS(), fontWeight = FontWeight.Bold)
            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(LocalFtpColors.current.surface)) {
                editor.artistResults.forEach { artist ->
                    ArtistResultRow(
                        artist = artist,
                        selected = artist.id in editor.artistIds,
                        onToggle = { viewModel.toggleArtist(artist) },
                    )
                }
            }
            if (!editor.artistResultsExhausted) {
                TextButton(
                    onClick = viewModel::loadMoreArtists,
                    modifier = Modifier.semantics { testTag = "artist_load_more" },
                ) {
                    Text("Load more artists", color = MaterialTheme.colorScheme.secondary)
                }
            }
        }
    }
}

@Composable
private fun ArtistResultRow(artist: ArtistOption, selected: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable { onToggle() }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { testTag = "artist_result_${artist.id}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(26.dp).clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.secondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Person,
                null,
                tint = onAccentFor(MaterialTheme.colorScheme.secondary),
                modifier = Modifier.size(14.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        FittingText(
            text = artist.name,
            color = Color.White,
            fontSize = textBodyM(),
            minFontSize = textMicro(),
            modifier = Modifier.weight(1f),
        )
        if (artist.isFavorite) {
            Icon(Icons.Filled.ThumbUp, "Liked artist", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
        }
        Icon(
            if (selected) Icons.Default.Check else Icons.Default.Add,
            contentDescription = if (selected) "Remove" else "Add",
            tint = if (selected) MaterialTheme.colorScheme.primary else LocalFtpColors.current.navUnselected,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.SourceTab(
    label: String,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    val bg = if (selected) color else LocalFtpColors.current.surface
    val fg = if (selected) onAccentFor(color) else LocalFtpColors.current.muted
    Box(
        Modifier.weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(vertical = 10.dp)
            .semantics { testTag = tag },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = textLabelM(), fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PickChip(text: String, color: Color, selected: Boolean, onClick: () -> Unit, tag: String) {
    val bg = if (selected) color else LocalFtpColors.current.surface
    val fg = if (selected) onAccentFor(color) else LocalFtpColors.current.navUnselected
    Box(
        Modifier.clip(RoundedCornerShape(20.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { testTag = tag },
    ) {
        Text(text, color = fg, fontSize = textLabelM(), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SuggestionChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    Box(
        Modifier.clip(RoundedCornerShape(20.dp))
            .background(if (selected) primary else LocalFtpColors.current.surface)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text,
            color = if (selected) onAccentFor(primary) else LocalFtpColors.current.muted,
            fontSize = textLabelM(),
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MixCoverEditorSection(editor: MixEditorState, viewModel: CustomDailyMixesViewModel) {
    val heroDecode = LocalConfiguration.current.screenWidthDp.dp
    val coverKind = if (editor.clearFixedCover) null else editor.fixedCoverKind
    val coverValue = if (editor.clearFixedCover) null else editor.fixedCoverValue
    CollectionCoverEditHost(
        title = editor.name.ifBlank { "Mix" },
        hasFixedCover = coverKind != null,
        subject = CollectionCoverSubject.MIX,
        collectionName = editor.name.ifBlank { "Mix" },
        dominantGenre = editor.genres.firstOrNull { it.isNotBlank() },
        onLibraryCover = viewModel::setFixedCoverFromLibrary,
        onCroppedBitmap = viewModel::setFixedCoverFromCroppedBitmap,
        onSavedCover = viewModel::setFixedCoverFromSaved,
        onBundledCover = viewModel::setFixedCoverFromBundled,
        onDerivedCover = viewModel::setFixedCoverFromDerived,
        onClear = viewModel::clearFixedCoverInEditor,
        onLoadFailed = viewModel::notifyCoverCropLoadFailed,
        onExportFailed = viewModel::notifyCoverCropExportFailed,
    ) {
        Column(Modifier.semantics { testTag = "mix_cover_section" }) {
            Text(
                "COVER IMAGE",
                color = LocalFtpColors.current.dimmed,
                fontSize = textLabelS(),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Fixed cover stays across regenerations. Local only. Tap art to edit.",
                color = LocalFtpColors.current.navUnselected,
                fontSize = textLabelS(),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(10.dp))
            CollectionCoverArt(
                name = editor.name.ifBlank { "Mix" },
                fixedCoverKind = coverKind,
                fixedCoverValue = coverValue,
                derivedCoverArtIds = emptyList(),
                decodeSize = heroDecode,
                lettermarkLarge = true,
                lettermarkFontSize = asp(64f, TextRole.Heading),
                subject = CollectionCoverSubject.MIX,
                dominantGenre = editor.genres.firstOrNull { it.isNotBlank() },
                contentDescription = "Mix cover. Tap to edit.",
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .combinedClickable(
                        onClick = { openSheet() },
                        onLongClick = { openSheet() },
                    )
                    .semantics { testTag = "mix_cover_art" },
            )
        }
    }
}
