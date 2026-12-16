package com.lucasdss.ftpmusic.app.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.party.PartyQrEncoder
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL

/** Invite QR display size (party-create-readability-auto-spec). */
const val PARTY_INVITE_QR_DP = 260

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyInviteSheet(
    spaUrl: String,
    joinCode: String?,
    listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    memberCount: Int = 0,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onCopyJoinCode: () -> Unit = {},
    onPeople: () -> Unit = {},
    onHistory: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = Modifier.testTag("party_invite_sheet"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .ftpSheetBody(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PartyInviteContent(
                spaUrl = spaUrl,
                joinCode = joinCode,
                listeningMode = listeningMode,
                memberCount = memberCount,
                onCopy = onCopy,
                onShare = onShare,
                onCopyJoinCode = onCopyJoinCode,
                onPeople = onPeople,
                onHistory = onHistory,
                showChromeLinks = true,
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("party_invite_done"),
            ) {
                Text(stringResource(R.string.player_party_invite_done))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PartyInviteContent(
    spaUrl: String,
    joinCode: String?,
    listeningMode: PartyListeningMode = PartyListeningMode.HostSpeaker,
    memberCount: Int = 0,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onCopyJoinCode: () -> Unit = {},
    onPeople: () -> Unit = {},
    onHistory: () -> Unit = {},
    showChromeLinks: Boolean = true,
) {
    val accent = partyModeAccent(listeningMode)
    val qr: Bitmap? = remember(spaUrl) { PartyQrEncoder.encode(spaUrl, 640) }
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacingXL(), vertical = spacingL()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.player_party_invite_title),
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            color = accent,
        )
        Spacer(Modifier.height(spacingS()))
        Text(
            stringResource(PartyModeChrome.modeLabelRes(listeningMode)),
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            color = accent,
            modifier = Modifier.testTag("party_invite_mode_chip"),
        )
        Spacer(Modifier.height(spacingS()))
        Text(
            stringResource(
                if (listeningMode == PartyListeningMode.ListenAlong) {
                    R.string.player_party_invite_hint_listen_along
                } else {
                    R.string.player_party_invite_hint
                },
            ),
            textAlign = TextAlign.Center,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = spacingM()),
        )
        Spacer(Modifier.height(spacingL()))
        if (qr != null) {
            Image(
                bitmap = qr.asImageBitmap(),
                contentDescription = stringResource(R.string.player_party_qr_cd),
                modifier = Modifier
                    .size(PARTY_INVITE_QR_DP.dp)
                    .testTag("party_invite_qr"),
            )
        } else {
            Text(
                stringResource(R.string.player_party_qr_unavailable),
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
                modifier = Modifier.testTag("party_invite_qr_unavailable"),
            )
        }
        if (!joinCode.isNullOrBlank()) {
            Spacer(Modifier.height(spacingM()))
            Text(
                stringResource(R.string.player_party_join_code, joinCode),
                fontWeight = FontWeight.Medium,
                fontSize = 16.sp,
                modifier = Modifier
                    .combinedClickable(onClick = {}, onLongClick = onCopyJoinCode)
                    .testTag("party_invite_join_code"),
            )
        }
        Spacer(Modifier.height(spacingL()))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingM()),
        ) {
            OutlinedButton(
                onClick = onCopy,
                modifier = Modifier
                    .weight(1f)
                    .testTag("party_invite_copy"),
            ) {
                Text(stringResource(R.string.player_party_copy_link))
            }
            Button(
                onClick = onShare,
                modifier = Modifier
                    .weight(1f)
                    .testTag("party_invite_share"),
            ) {
                Text(stringResource(R.string.player_party_share_link))
            }
        }
        if (showChromeLinks) {
            Spacer(Modifier.height(spacingS()))
            OutlinedButton(
                onClick = onPeople,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("party_invite_people"),
            ) {
                Text(stringResource(R.string.player_party_people_button, memberCount))
            }
            TextButton(
                onClick = onHistory,
                modifier = Modifier.testTag("party_invite_history"),
            ) {
                Text(stringResource(R.string.player_party_history_open))
            }
        }
    }
}
