package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyMember
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyMembersSheet(
    members: List<PartyMember>,
    onInviteMore: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = Modifier.testTag("party_members_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .ftpSheetBody(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PartyMembersContent(
                members = members,
                onInviteMore = onInviteMore,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("party_members_done"),
            ) {
                Text(stringResource(R.string.player_party_invite_done))
            }
        }
    }
}

@Composable
fun PartyMembersContent(
    members: List<PartyMember>,
    onInviteMore: () -> Unit = {},
) {
    val ordered = members.sortedWith(
        compareByDescending<PartyMember> { it.isHost }.thenBy { it.joinedAt },
    )
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacingXL(), vertical = spacingL()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.player_party_people_title),
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            color = MaterialTheme.colorScheme.secondary,
        )
        Spacer(Modifier.height(spacingS()))
        Text(
            stringResource(R.string.player_party_people_hint, members.size),
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(spacingL()))
        if (members.size <= 1) {
            Text(
                stringResource(R.string.player_party_people_empty),
                fontSize = 13.sp,
                modifier = Modifier.testTag("party_members_empty"),
            )
            Spacer(Modifier.height(spacingM()))
            OutlinedButton(
                onClick = onInviteMore,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("party_members_invite_more"),
            ) {
                Text(stringResource(R.string.player_party_invite_more))
            }
            Spacer(Modifier.height(spacingL()))
        }
        ordered.forEach { member ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = spacingS())
                    .testTag("party_member_${member.memberId}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(member.label, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                }
                Text(
                    if (member.isHost) {
                        stringResource(R.string.player_party_role_host)
                    } else {
                        stringResource(R.string.player_party_role_guest)
                    },
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.height(spacingM()))
        }
    }
}
