package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartySuggestion
import com.lucasdss.ftpmusic.app.party.PartySuggestionAction
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.library.rememberCoverArtUrl
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartySuggestionSheet(
    pending: List<PartySuggestion>,
    resolved: List<PartySuggestion>,
    resolvingIds: Set<String> = emptySet(),
    onResolve: (suggestionId: String, action: PartySuggestionAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = Modifier.testTag("party_suggestion_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .ftpSheetBody(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PartySuggestionInboxContent(
                pending = pending,
                resolved = resolved,
                resolvingIds = resolvingIds,
                onResolve = onResolve,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("party_suggestion_inbox_done"),
            ) {
                Text(stringResource(R.string.player_party_invite_done))
            }
        }
    }
}

@Composable
fun PartySuggestionInboxContent(
    pending: List<PartySuggestion>,
    resolved: List<PartySuggestion>,
    resolvingIds: Set<String> = emptySet(),
    onResolve: (suggestionId: String, action: PartySuggestionAction) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacingXL(), vertical = spacingL()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.player_party_suggestion_inbox_title),
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            color = MaterialTheme.colorScheme.secondary,
        )
        Spacer(Modifier.height(spacingS()))
        when {
            pending.isEmpty() && resolved.isEmpty() -> {
                Text(
                    stringResource(R.string.player_party_suggestions_empty),
                    textAlign = TextAlign.Center,
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("party_suggestion_empty"),
                )
            }
            pending.isNotEmpty() -> {
                Text(
                    stringResource(R.string.player_party_suggestion_inbox_hint, pending.size),
                    textAlign = TextAlign.Center,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(spacingL()))
                Text(
                    stringResource(R.string.player_party_suggestion_pending_section),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(spacingS()))
                pending.forEach { suggestion ->
                    SuggestionCard(
                        suggestion = suggestion,
                        busy = suggestion.id in resolvingIds,
                        onResolve = { action -> onResolve(suggestion.id, action) },
                    )
                    Spacer(Modifier.height(spacingM()))
                }
            }
        }
        if (resolved.isNotEmpty()) {
            Text(
                stringResource(R.string.player_party_suggestion_earlier_section),
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(spacingS()))
            resolved.forEach { suggestion ->
                ResolvedSuggestionCard(suggestion = suggestion)
                Spacer(Modifier.height(spacingM()))
            }
        }
    }
}

@Composable
private fun SuggestionCard(
    suggestion: PartySuggestion,
    busy: Boolean,
    onResolve: (PartySuggestionAction) -> Unit,
) {
    val from = suggestion.suggestedByName.ifBlank { suggestion.suggestedByMemberId }
        .ifBlank { stringResource(R.string.player_party_role_guest) }
    val coverUrl = rememberCoverArtUrl(suggestion.coverId.ifBlank { null }, size = 120)
    var menuOpen by remember(suggestion.id) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("party_suggestion_card_${suggestion.id}"),
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .testTag("party_suggestion_cover"),
                contentAlignment = Alignment.Center,
            ) {
                if (coverUrl != null) {
                    AsyncImage(
                        model = coverUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                }
            }
            Spacer(Modifier.width(spacingM()))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.player_party_suggestion_from, from),
                    fontSize = 12.sp,
                )
                Text(
                    suggestion.title.ifBlank { suggestion.trackId },
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("party_suggestion_title"),
                )
                if (suggestion.isAlbum && suggestion.trackCount > 0) {
                    Text(
                        stringResource(R.string.player_party_suggestion_album_meta, suggestion.trackCount),
                        fontSize = 13.sp,
                        modifier = Modifier.testTag("party_suggestion_album_meta"),
                    )
                }
                if (suggestion.artist.isNotBlank()) {
                    Text(
                        suggestion.artist,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    enabled = !busy,
                    modifier = Modifier.testTag("party_suggestion_more"),
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.player_party_suggestion_more),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.player_party_suggestion_play_next)) },
                        onClick = {
                            menuOpen = false
                            onResolve(PartySuggestionAction.PlayNext)
                        },
                        modifier = Modifier.testTag("party_suggestion_play_next"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.player_party_suggestion_add)) },
                        onClick = {
                            menuOpen = false
                            onResolve(PartySuggestionAction.Add)
                        },
                        modifier = Modifier.testTag("party_suggestion_add"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.player_party_suggestion_decline)) },
                        onClick = {
                            menuOpen = false
                            onResolve(PartySuggestionAction.Decline)
                        },
                        modifier = Modifier.testTag("party_suggestion_decline"),
                    )
                }
            }
        }
        Spacer(Modifier.height(spacingS()))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingS()),
        ) {
            Button(
                onClick = { onResolve(PartySuggestionAction.PlayNow) },
                enabled = !busy,
                modifier = Modifier
                    .weight(1f)
                    .testTag("party_suggestion_play_now"),
            ) {
                Text(stringResource(R.string.player_party_suggestion_play_now))
            }
            OutlinedButton(
                onClick = { onResolve(PartySuggestionAction.PlayNext) },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.player_party_suggestion_play_next))
            }
        }
    }
}

@Composable
private fun ResolvedSuggestionCard(suggestion: PartySuggestion) {
    val from = suggestion.suggestedByName.ifBlank { suggestion.suggestedByMemberId }
        .ifBlank { stringResource(R.string.player_party_role_guest) }
    val statusLabel = when (suggestion.status.lowercase()) {
        "accepted" -> stringResource(R.string.player_party_suggestion_status_accepted)
        "declined" -> stringResource(R.string.player_party_suggestion_status_declined)
        "superseded" -> stringResource(R.string.player_party_suggestion_status_superseded)
        else -> stringResource(R.string.player_party_suggestion_status_updated)
    }
    val coverUrl = rememberCoverArtUrl(suggestion.coverId.ifBlank { null }, size = 80)
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("party_suggestion_resolved_${suggestion.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (coverUrl != null) {
                AsyncImage(
                    model = coverUrl,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
            }
        }
        Spacer(Modifier.width(spacingM()))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.player_party_suggestion_from, from),
                fontSize = 12.sp,
            )
            Text(
                suggestion.title.ifBlank { suggestion.trackId },
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (suggestion.artist.isNotBlank()) {
                Text(suggestion.artist, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(statusLabel, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
        }
    }
}
