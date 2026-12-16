package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.party.PartyListeningMode
import com.lucasdss.ftpmusic.app.ui.DestructiveRed
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.StatusOk
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXS

/** Pure selection helpers for the Start Party mode picker (unit-testable). */
object PartyModeConfirmSelection {
    /** Readability overlay (party-create-readability-auto-spec): labels ≥22sp. */
    const val LABEL_SP = 22

    /** Selected hint floor. */
    const val HINT_SP = 20

    /**
     * Art slot aspect width:height (5:4 landscape). Width-driven so cards grow
     * horizontally with a wider dialog instead of tall fixed-height towers.
     */
    const val ART_ASPECT_W = 5
    const val ART_ASPECT_H = 4

    /** Dialog width as percent of window (platform default is too narrow). */
    const val DIALOG_WIDTH_FRACTION_PERCENT = 94

    fun artAspectRatio(): Float = ART_ASPECT_W.toFloat() / ART_ASPECT_H.toFloat()

    fun dialogWidthFraction(): Float = DIALOG_WIDTH_FRACTION_PERCENT / 100f

    fun defaultMode(): PartyListeningMode = PartyListeningMode.HostSpeaker

    /** Left → right visual order in the picker. */
    fun modesInDisplayOrder(): List<PartyListeningMode> =
        listOf(PartyListeningMode.ListenAlong, PartyListeningMode.HostSpeaker)

    fun canStart(partyStarting: Boolean): Boolean = !partyStarting
}

private val GreyscaleFilter: ColorFilter =
    ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

@Composable
fun PartyModeConfirmDialog(
    partyStarting: Boolean,
    onStart: (PartyListeningMode) -> Unit,
    onCancel: () -> Unit,
    onOpenHistory: () -> Unit = {},
) {
    var selectedMode by rememberSaveable {
        mutableStateOf(PartyModeConfirmSelection.defaultMode().wire)
    }
    val selected = PartyListeningMode.fromWire(selectedMode)
    val canStart = PartyModeConfirmSelection.canStart(partyStarting)

    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier
            .fillMaxWidth(PartyModeConfirmSelection.dialogWidthFraction())
            .testTag("party_mode_confirm_dialog"),
        properties = DialogProperties(usePlatformDefaultWidth = false),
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
                    color = LocalFtpColors.current.foreground,
                    fontSize = 22.sp,
                )
                Spacer(Modifier.height(spacingM()))
                PartyModePickerRow(
                    selected = selected,
                    onSelect = { selectedMode = it.wire },
                )
                Spacer(Modifier.height(spacingS()))
                val selectedHint = stringResource(hintRes(selected))
                Text(
                    selectedHint,
                    color = LocalFtpColors.current.muted,
                    fontSize = PartyModeConfirmSelection.HINT_SP.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = selectedHint
                        }
                        .testTag("party_mode_confirm_hint"),
                )
                Spacer(Modifier.height(spacingS()))
                TextButton(
                    onClick = onOpenHistory,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("party_mode_confirm_history"),
                ) {
                    Text(stringResource(R.string.player_party_history_open))
                }
                Spacer(Modifier.height(spacingM()))
                // Equal-width action buttons aligned under the mode cards.
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacingM()),
                ) {
                    Button(
                        onClick = onCancel,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DestructiveRed.copy(alpha = 0.22f),
                            contentColor = DestructiveRed.copy(alpha = 0.95f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("party_mode_confirm_cancel"),
                    ) {
                        Text(
                            stringResource(R.string.player_party_confirm_cancel),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Button(
                        onClick = { if (canStart) onStart(selected) },
                        enabled = canStart,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StatusOk,
                            contentColor = Color.White,
                            disabledContainerColor = StatusOk.copy(alpha = 0.4f),
                            disabledContentColor = Color.White.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("party_mode_confirm_start"),
                    ) {
                        Text(
                            stringResource(R.string.player_party_confirm_start),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        // Actions live in text Column for equal-width alignment with mode cards.
        confirmButton = {},
    )
}

@Composable
private fun PartyModePickerRow(
    selected: PartyListeningMode,
    onSelect: (PartyListeningMode) -> Unit,
) {
    val modes = PartyModeConfirmSelection.modesInDisplayOrder()
    Row(
        Modifier
            .fillMaxWidth()
            .selectableGroup()
            .testTag("party_mode_picker_group"),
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
}

@Composable
private fun PartyModeCard(
    mode: PartyListeningMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(16.dp)
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else LocalFtpColors.current.dimmed
    Column(
        modifier
            .semantics { this.selected = selected }
            .clip(shape)
            .border(width = if (selected) 2.dp else 1.dp, color = borderColor, shape = shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(spacingS())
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
                .fillMaxWidth()
                .aspectRatio(PartyModeConfirmSelection.artAspectRatio())
                .graphicsLayer {
                    scaleX = if (selected) 1.03f else 1f
                    scaleY = if (selected) 1.03f else 1f
                    alpha = if (selected) 1f else 0.85f
                }
                .clip(RoundedCornerShape(14.dp))
                .background(LocalFtpColors.current.surface2),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(artRes(mode)),
                contentDescription = stringResource(labelRes(mode)),
                contentScale = ContentScale.Crop,
                colorFilter = if (selected) null else GreyscaleFilter,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(spacingXS()))
        Text(
            stringResource(labelRes(mode)),
            color = if (selected) MaterialTheme.colorScheme.primary else LocalFtpColors.current.foreground,
            fontSize = PartyModeConfirmSelection.LABEL_SP.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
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
