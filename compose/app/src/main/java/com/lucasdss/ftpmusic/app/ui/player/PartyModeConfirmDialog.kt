package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.ui.BrandTeal
import com.lucasdss.ftpmusic.app.ui.DestructiveRed
import com.lucasdss.ftpmusic.app.ui.Dimmed
import com.lucasdss.ftpmusic.app.ui.Foreground
import com.lucasdss.ftpmusic.app.ui.Muted
import com.lucasdss.ftpmusic.app.ui.StatusOk
import com.lucasdss.ftpmusic.app.ui.Surface2
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXS

/** Pure selection helpers for the Start Party mode picker (unit-testable). */
object PartyModeConfirmSelection {
    fun defaultMode(): PartyListeningMode = PartyListeningMode.HostSpeaker

    /** Left → right visual order in the picker. */
    fun modesInDisplayOrder(): List<PartyListeningMode> =
        listOf(PartyListeningMode.ListenAlong, PartyListeningMode.HostSpeaker)

    fun canStart(partyStarting: Boolean): Boolean = !partyStarting

    fun indexOf(mode: PartyListeningMode): Int =
        modesInDisplayOrder().indexOf(mode).coerceAtLeast(0)
}

private val GreyscaleFilter: ColorFilter =
    ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

@Composable
fun PartyModeConfirmDialog(
    partyStarting: Boolean,
    onStart: (PartyListeningMode) -> Unit,
    onCancel: () -> Unit,
) {
    var selectedMode by rememberSaveable {
        mutableStateOf(PartyModeConfirmSelection.defaultMode().wire)
    }
    val selected = PartyListeningMode.fromWire(selectedMode)
    val canStart = PartyModeConfirmSelection.canStart(partyStarting)

    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.testTag("party_mode_confirm_dialog"),
        title = {
            Text(
                stringResource(R.string.player_party_confirm_title),
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    stringResource(R.string.player_party_confirm_body),
                    color = Foreground,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(spacingM()))
                PartyModePickerRow(
                    selected = selected,
                    onSelect = { selectedMode = it.wire },
                )
                Spacer(Modifier.height(spacingS()))
                Text(
                    stringResource(hintRes(selected)),
                    color = Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (canStart) onStart(selected) },
                enabled = canStart,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StatusOk,
                    contentColor = Foreground,
                    disabledContainerColor = StatusOk.copy(alpha = 0.4f),
                    disabledContentColor = Foreground.copy(alpha = 0.6f),
                ),
                modifier = Modifier.testTag("party_mode_confirm_start"),
            ) {
                Text(stringResource(R.string.player_party_confirm_start))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.testTag("party_mode_confirm_cancel"),
            ) {
                Text(
                    stringResource(R.string.player_party_confirm_cancel),
                    color = DestructiveRed.copy(alpha = 0.85f),
                )
            }
        },
    )
}

@Composable
private fun PartyModePickerRow(
    selected: PartyListeningMode,
    onSelect: (PartyListeningMode) -> Unit,
) {
    val modes = PartyModeConfirmSelection.modesInDisplayOrder()
    val selectedIndex = PartyModeConfirmSelection.indexOf(selected)
    val fraction by animateFloatAsState(
        targetValue = if (modes.size <= 1) 0f else selectedIndex.toFloat() / (modes.size - 1),
        animationSpec = tween(durationMillis = 220),
        label = "partyModeHighlight",
    )

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacingM()),
        ) {
            modes.forEach { mode ->
                PartyModeCard(
                    mode = mode,
                    selected = mode == selected,
                    onClick = { onSelect(mode) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(spacingS()))
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Surface2)
                .testTag("party_mode_slider_track"),
        ) {
            val thumbSize = 14.dp
            val travel = (maxWidth - thumbSize).coerceAtLeast(0.dp)
            Box(
                Modifier
                    .offset(x = travel * fraction)
                    .size(thumbSize)
                    .align(Alignment.CenterStart)
                    .clip(CircleShape)
                    .background(BrandTeal)
                    .testTag("party_mode_slider_thumb"),
            )
        }
    }
}

@Composable
private fun PartyModeCard(
    mode: PartyListeningMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    val borderColor = if (selected) BrandTeal else Dimmed
    Column(
        modifier
            .semantics { this.selected = selected }
            .clip(shape)
            .border(width = if (selected) 2.dp else 1.dp, color = borderColor, shape = shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(spacingXS())
            .testTag(
                when (mode) {
                    PartyListeningMode.ListenAlong -> "party_mode_card_listen_along"
                    PartyListeningMode.HostSpeaker -> "party_mode_card_host_speaker"
                },
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(104.dp)
                .graphicsLayer {
                    scaleX = if (selected) 1.03f else 1f
                    scaleY = if (selected) 1.03f else 1f
                    alpha = if (selected) 1f else 0.75f
                }
                .clip(RoundedCornerShape(10.dp))
                .background(Surface2),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(artRes(mode)),
                contentDescription = stringResource(labelRes(mode)),
                contentScale = ContentScale.Crop,
                colorFilter = if (selected) null else GreyscaleFilter,
                modifier = Modifier.size(104.dp),
            )
        }
        Spacer(Modifier.height(spacingXS()))
        Text(
            stringResource(labelRes(mode)),
            color = if (selected) BrandTeal else Muted,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(120.dp),
        )
    }
}

private fun artRes(mode: PartyListeningMode): Int =
    when (mode) {
        PartyListeningMode.ListenAlong -> R.drawable.party_mode_listen_along
        PartyListeningMode.HostSpeaker -> R.drawable.party_mode_host_speaker
    }

private fun labelRes(mode: PartyListeningMode): Int =
    when (mode) {
        PartyListeningMode.ListenAlong -> R.string.player_party_mode_listen_along
        PartyListeningMode.HostSpeaker -> R.string.player_party_mode_host_speaker
    }

private fun hintRes(mode: PartyListeningMode): Int =
    when (mode) {
        PartyListeningMode.ListenAlong -> R.string.player_party_mode_listen_along_hint
        PartyListeningMode.HostSpeaker -> R.string.player_party_mode_host_speaker_hint
    }
