package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyHistoryDetail
import com.lucasdss.ftpmusic.app.party.PartyHistorySummary
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyHistorySheet(
    items: List<PartyHistorySummary>,
    detail: PartyHistoryDetail?,
    loading: Boolean,
    error: String?,
    onOpen: (String) -> Unit,
    onBackToList: () -> Unit,
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = Modifier.testTag("party_history_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .ftpSheetBody(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PartyHistoryContent(
                items = items,
                detail = detail,
                loading = loading,
                error = error,
                onOpen = onOpen,
                onBackToList = onBackToList,
                onRetry = onRetry,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("party_history_done"),
            ) {
                Text(stringResource(R.string.player_party_invite_done))
            }
        }
    }
}

@Composable
fun PartyHistoryContent(
    items: List<PartyHistorySummary>,
    detail: PartyHistoryDetail?,
    loading: Boolean,
    error: String?,
    onOpen: (String) -> Unit,
    onBackToList: () -> Unit,
    onRetry: () -> Unit = {},
) {
    // Nested dismiss: detail → list before sheet dismiss (ADR-0063).
    BackHandler(enabled = detail != null) { onBackToList() }
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacingXL(), vertical = spacingL()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (detail == null) {
                stringResource(R.string.player_party_history_title)
            } else {
                stringResource(R.string.player_party_history_detail_title)
            },
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            color = MaterialTheme.colorScheme.secondary,
        )
        Spacer(Modifier.height(spacingS()))
        when {
            loading -> Text(stringResource(R.string.player_party_history_loading), fontSize = 13.sp)
            !error.isNullOrBlank() -> {
                Text(error, fontSize = 13.sp, modifier = Modifier.testTag("party_history_error"))
                Spacer(Modifier.height(spacingS()))
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("party_history_retry"),
                ) {
                    Text(stringResource(R.string.player_party_history_retry))
                }
            }
            detail != null -> HistoryDetailBody(detail)
            items.isEmpty() -> Text(stringResource(R.string.player_party_history_empty), fontSize = 13.sp)
            else -> {
                items.forEach { item ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .semantics { role = Role.Button }
                            .clickable { onOpen(item.id) }
                            .padding(vertical = spacingS())
                            .testTag("party_history_item_${item.id}"),
                    ) {
                        Text(
                            stringResource(
                                R.string.player_party_history_row_title,
                                item.joinCode.ifBlank { item.sessionId.take(8) },
                            ),
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp,
                        )
                        Text(
                            stringResource(
                                R.string.player_party_history_row_meta,
                                item.memberCount,
                                item.playedCount,
                                item.suggestCount,
                            ),
                            fontSize = 12.sp,
                        )
                        Text(item.endedAt.take(19).replace('T', ' '), fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(spacingM()))
                }
            }
        }
        if (detail != null) {
            TextButton(onClick = onBackToList, modifier = Modifier.testTag("party_history_back")) {
                Text(stringResource(R.string.player_party_history_back))
            }
        }
    }
}

@Composable
private fun HistoryDetailBody(detail: PartyHistoryDetail) {
    val modeLabel = if (detail.summary.listeningMode == PartyListeningMode.ListenAlong) {
        stringResource(R.string.player_party_mode_listen_along)
    } else {
        stringResource(R.string.player_party_mode_host_speaker)
    }
    Text(modeLabel, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
    Text(
        stringResource(
            R.string.player_party_history_row_meta,
            detail.members.size,
            detail.played.size,
            detail.suggestions.size,
        ),
        fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(spacingL()))
    Text(
        stringResource(R.string.player_party_people_title),
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth(),
    )
    detail.members.forEach { m ->
        Text(
            "${m.label} · ${if (m.isHost) stringResource(R.string.player_party_role_host) else stringResource(R.string.player_party_role_guest)}",
            fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(spacingL()))
    Text(
        stringResource(R.string.player_party_history_played_section),
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth(),
    )
    if (detail.played.isEmpty()) {
        Text(stringResource(R.string.player_party_history_none), fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
    } else {
        detail.played.forEach { p ->
            Text(
                "${p.title.ifBlank { p.trackId }} — ${p.artist}",
                fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Spacer(Modifier.height(spacingL()))
    Text(
        stringResource(R.string.player_party_history_suggestions_section),
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        modifier = Modifier.fillMaxWidth(),
    )
    if (detail.suggestions.isEmpty()) {
        Text(stringResource(R.string.player_party_history_none), fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
    } else {
        detail.suggestions.forEach { s ->
            Text(
                "${s.title.ifBlank { s.trackId }} · ${s.status}",
                fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    Spacer(Modifier.height(spacingL()))
}
