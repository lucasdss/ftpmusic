package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyHistoryDetail
import com.lucasdss.ftpmusic.app.party.PartyHistorySummary
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.party.PartyMember
import com.lucasdss.ftpmusic.app.party.PartySuggestion
import com.lucasdss.ftpmusic.app.party.PartySuggestionAction
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingXL

enum class PartyHubTab {
    Invite,
    People,
    Suggestions,
    History,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyHubSheet(
    tab: PartyHubTab,
    onTabChange: (PartyHubTab) -> Unit,
    spaUrl: String,
    joinCode: String?,
    listeningMode: PartyListeningMode,
    members: List<PartyMember>,
    pendingSuggestions: List<PartySuggestion>,
    resolvedSuggestions: List<PartySuggestion>,
    resolvingSuggestionIds: Set<String> = emptySet(),
    historyItems: List<PartyHistorySummary>,
    historyDetail: PartyHistoryDetail?,
    historyLoading: Boolean,
    historyError: String?,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onCopyJoinCode: () -> Unit = {},
    onResolveSuggestion: (suggestionId: String, action: PartySuggestionAction) -> Unit,
    onOpenHistoryDetail: (String) -> Unit,
    onBackHistoryList: () -> Unit,
    onRetryHistory: () -> Unit = {},
    onEndParty: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = partyModeAccent(listeningMode)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = Modifier.testTag("party_hub_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .ftpSheetBody(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ScrollableTabRow(
                selectedTabIndex = tab.ordinal,
                edgePadding = spacingXL(),
                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                contentColor = accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("party_hub_tabs"),
            ) {
                PartyHubTab.entries.forEach { hubTab ->
                    val label = when (hubTab) {
                        PartyHubTab.Invite -> stringResource(R.string.player_party_hub_invite)
                        PartyHubTab.People -> stringResource(R.string.player_party_hub_people)
                        PartyHubTab.Suggestions -> stringResource(R.string.player_party_hub_suggestions)
                        PartyHubTab.History -> stringResource(R.string.player_party_hub_history)
                    }
                    val badge = when (hubTab) {
                        PartyHubTab.People -> " (${members.size})"
                        PartyHubTab.Suggestions ->
                            if (pendingSuggestions.isNotEmpty()) " (${pendingSuggestions.size})" else ""
                        else -> ""
                    }
                    Tab(
                        selected = tab == hubTab,
                        onClick = { onTabChange(hubTab) },
                        text = { Text(label + badge) },
                        selectedContentColor = accent,
                        modifier = Modifier.testTag("party_hub_tab_${hubTab.name.lowercase()}"),
                    )
                }
            }
            Spacer(Modifier.height(spacingL()))
            // Bound tab bodies so tall invite/QR scrolls and footer stays pinned above nav.
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when (tab) {
                    PartyHubTab.Invite -> PartyInviteContent(
                        spaUrl = spaUrl,
                        joinCode = joinCode,
                        listeningMode = listeningMode,
                        memberCount = members.size,
                        onCopy = onCopy,
                        onShare = onShare,
                        onCopyJoinCode = onCopyJoinCode,
                        onPeople = { onTabChange(PartyHubTab.People) },
                        onHistory = { onTabChange(PartyHubTab.History) },
                        showChromeLinks = false,
                    )
                    PartyHubTab.People -> PartyMembersContent(
                        members = members,
                        onInviteMore = { onTabChange(PartyHubTab.Invite) },
                    )
                    PartyHubTab.Suggestions -> PartySuggestionInboxContent(
                        pending = pendingSuggestions,
                        resolved = resolvedSuggestions,
                        resolvingIds = resolvingSuggestionIds,
                        onResolve = onResolveSuggestion,
                    )
                    PartyHubTab.History -> PartyHistoryContent(
                        items = historyItems,
                        detail = historyDetail,
                        loading = historyLoading,
                        error = historyError,
                        onOpen = onOpenHistoryDetail,
                        onBackToList = onBackHistoryList,
                        onRetry = onRetryHistory,
                    )
                }
            }
            PartyHubFooter(
                tab = tab,
                onEndParty = onEndParty,
                onDismiss = onDismiss,
            )
            Spacer(Modifier.height(spacingM()))
        }
    }
}

/** Invite → End Party; other tabs → Done (dismiss). Swipe/back still dismiss-only. */
@Composable
internal fun PartyHubFooter(
    tab: PartyHubTab,
    onEndParty: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (tab == PartyHubTab.Invite) {
        TextButton(
            onClick = onEndParty,
            modifier = Modifier.testTag("party_hub_end"),
        ) {
            Text(stringResource(R.string.player_party_end))
        }
    } else {
        TextButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("party_hub_done"),
        ) {
            Text(stringResource(R.string.player_party_invite_done))
        }
    }
}
