package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
    suggestion: PartySuggestion,
    onResolve: (PartySuggestionAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val from = suggestion.suggestedByName.ifBlank { suggestion.suggestedByMemberId }.ifBlank { "Guest" }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = Modifier.testTag("party_suggestion_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingXL(), vertical = spacingL()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.player_party_suggestion_title),
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                color = BrandPurple,
            )
            Spacer(Modifier.height(spacingS()))
            Text(
                stringResource(R.string.player_party_suggestion_from, from),
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(spacingM()))
            Text(
                suggestion.title.ifBlank { suggestion.trackId },
                fontWeight = FontWeight.Medium,
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("party_suggestion_title"),
            )
            if (suggestion.artist.isNotBlank()) {
                Text(
                    suggestion.artist,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(spacingL()))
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
            Spacer(Modifier.height(spacingS()))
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
            Spacer(Modifier.height(spacingM()))
        }
    }
}
