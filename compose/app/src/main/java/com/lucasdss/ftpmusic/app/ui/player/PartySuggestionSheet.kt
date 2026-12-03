package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartySuggestion
import com.lucasdss.ftpmusic.app.party.PartySuggestionAction
import com.lucasdss.ftpmusic.app.ui.BrandPurple
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartySuggestionSheet(
    pending: List<PartySuggestion>,
    resolved: List<PartySuggestion>,
    onResolve: (suggestionId: String, action: PartySuggestionAction) -> Unit,
    onDismiss: () -> Unit,
) {
    if (pending.isEmpty() && resolved.isEmpty()) return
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacingXL(), vertical = spacingL()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.player_party_suggestion_inbox_title),
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                color = BrandPurple,
            )
            Spacer(Modifier.height(spacingS()))
            if (pending.isNotEmpty()) {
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
                        onResolve = { action -> onResolve(suggestion.id, action) },
                    )
                    Spacer(Modifier.height(spacingM()))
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
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("party_suggestion_inbox_done"),
            ) {
                Text(stringResource(R.string.player_party_invite_done))
            }
            Spacer(Modifier.height(spacingM()))
        }
    }
}

@Composable
private fun SuggestionCard(
    suggestion: PartySuggestion,
    onResolve: (PartySuggestionAction) -> Unit,
) {
    val from = suggestion.suggestedByName.ifBlank { suggestion.suggestedByMemberId }.ifBlank { "Guest" }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("party_suggestion_card_${suggestion.id}"),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            stringResource(R.string.player_party_suggestion_from, from),
            fontSize = 12.sp,
        )
        Text(
            suggestion.title.ifBlank { suggestion.trackId },
            fontWeight = FontWeight.Medium,
            fontSize = 16.sp,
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
            Text(suggestion.artist, fontSize = 14.sp)
        }
        Spacer(Modifier.height(spacingS()))
        Button(
            onClick = { onResolve(PartySuggestionAction.PlayNow) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("party_suggestion_play_now"),
        ) {
            Text(stringResource(R.string.player_party_suggestion_play_now))
        }
        Spacer(Modifier.height(spacingS()))
        OutlinedButton(
            onClick = { onResolve(PartySuggestionAction.PlayNext) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("party_suggestion_play_next"),
        ) {
            Text(stringResource(R.string.player_party_suggestion_play_next))
        }
        Spacer(Modifier.height(spacingS()))
        OutlinedButton(
            onClick = { onResolve(PartySuggestionAction.Add) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("party_suggestion_add"),
        ) {
            Text(stringResource(R.string.player_party_suggestion_add))
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            TextButton(
                onClick = { onResolve(PartySuggestionAction.Decline) },
                modifier = Modifier.testTag("party_suggestion_decline"),
            ) {
                Text(stringResource(R.string.player_party_suggestion_decline))
            }
        }
    }
}

@Composable
private fun ResolvedSuggestionCard(suggestion: PartySuggestion) {
    val from = suggestion.suggestedByName.ifBlank { suggestion.suggestedByMemberId }.ifBlank { "Guest" }
    val statusLabel = when (suggestion.status.lowercase()) {
        "accepted" -> stringResource(R.string.player_party_suggestion_status_accepted)
        "declined" -> stringResource(R.string.player_party_suggestion_status_declined)
        "superseded" -> stringResource(R.string.player_party_suggestion_status_superseded)
        else -> suggestion.status
    }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("party_suggestion_resolved_${suggestion.id}"),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            stringResource(R.string.player_party_suggestion_from, from),
            fontSize = 12.sp,
        )
        Text(
            suggestion.title.ifBlank { suggestion.trackId },
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
        )
        if (suggestion.artist.isNotBlank()) {
            Text(suggestion.artist, fontSize = 13.sp)
        }
        Text(statusLabel, fontSize = 12.sp, color = BrandPurple)
    }
}
