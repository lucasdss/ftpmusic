package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DevicesOther
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerAudioProcessor
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.ftpSheetBody
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelS

@OptIn(ExperimentalMaterial3Api::class, UnstableApi::class)
@Composable
fun EqualizerSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalFtpColors.current.surface,
    ) {
        EqualizerSheetContent(
            Modifier
                .fillMaxWidth()
                .ftpSheetBody()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacingL())
                .testTag("equalizer_sheet"),
        )
    }
}

/** Scrollable EQ body without [ModalBottomSheet] so Robolectric can assert layout. */
@OptIn(ExperimentalLayoutApi::class, UnstableApi::class)
@Composable
fun EqualizerSheetContent(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(EqualizerController.enabled) }
    var preamp by remember { mutableFloatStateOf(EqualizerController.preampDb) }
    var bands by remember { mutableStateOf(EqualizerController.bandsSnapshot()) }
    var named by remember { mutableStateOf(EqualizerController.namedPresetNames()) }
    var draftName by remember { mutableStateOf("") }
    val outputLabel = EqualizerController.outputDisplayName(context)
    val outputIcon = equalizerOutputIcon(EqualizerController.outputRouteKind())
    val editAlpha = if (enabled) 1f else 0.45f
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onVariant = MaterialTheme.colorScheme.onSurfaceVariant

    fun syncFromController() {
        enabled = EqualizerController.enabled
        preamp = EqualizerController.preampDb
        bands = EqualizerController.bandsSnapshot()
    }

    Column(modifier) {
        Text(
            stringResource(R.string.player_equalizer_title),
            color = onSurface,
            fontSize = textHeadingS(),
            modifier = Modifier.testTag("equalizer_title"),
        )
        Row(
            Modifier
                .padding(top = 4.dp)
                .testTag("equalizer_output"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                outputIcon,
                contentDescription = null,
                tint = onVariant,
                modifier = Modifier
                    .size(18.dp)
                    .testTag("equalizer_output_icon"),
            )
            Text(
                stringResource(R.string.player_equalizer_output, outputLabel),
                color = onVariant,
                fontSize = textLabelS(),
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.player_equalizer_enabled),
                color = onSurface,
                fontSize = textLabelS(),
            )
            Switch(
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    EqualizerController.setEnabled(context, it)
                },
                modifier = Modifier.testTag("equalizer_toggle"),
            )
        }
        Spacer(Modifier.height(8.dp))
        // Read bands/preamp so chip selection invalidates when the curve is edited.
        val curveKey = bands.contentHashCode() to preamp
        FlowRow(
            Modifier
                .fillMaxWidth()
                .alpha(editAlpha)
                .testTag("equalizer_builtin_presets"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EqualizerController.Preset.entries.forEach { preset ->
                val label = when (preset) {
                    EqualizerController.Preset.FLAT ->
                        stringResource(R.string.player_equalizer_preset_flat)
                    EqualizerController.Preset.BASS ->
                        stringResource(R.string.player_equalizer_preset_bass)
                    EqualizerController.Preset.TREBLE ->
                        stringResource(R.string.player_equalizer_preset_treble)
                }
                val selected = remember(curveKey, preset) {
                    EqualizerController.matchesPreset(preset)
                }
                FilterChip(
                    selected = selected,
                    onClick = {
                        EqualizerController.applyPreset(context, preset)
                        syncFromController()
                    },
                    label = { Text(label) },
                    modifier = Modifier.testTag("equalizer_preset_${preset.name.lowercase()}"),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        // Bands first: primary editing surface above the optional save form.
        Column(
            Modifier
                .fillMaxWidth()
                .alpha(editAlpha)
                .testTag("equalizer_bands"),
        ) {
            val preampLabel = stringResource(R.string.player_equalizer_preamp_a11y)
            val preampState = stringResource(
                R.string.player_equalizer_db_state,
                "%.1f".format(preamp),
            )
            Text(
                stringResource(R.string.player_equalizer_preamp, "%.1f".format(preamp)),
                color = onSurface,
                fontSize = textLabelS(),
            )
            Slider(
                value = preamp,
                onValueChange = {
                    preamp = it
                    EqualizerController.setPreamp(context, it)
                },
                valueRange = -12f..12f,
                enabled = enabled,
                modifier = Modifier
                    .testTag("equalizer_preamp")
                    .semantics {
                        contentDescription = preampLabel
                        stateDescription = preampState
                    },
            )
            EqualizerAudioProcessor.BAND_HZ.forEachIndexed { index, hz ->
                val label = if (hz >= 1000f) "${(hz / 1000f).toInt()}k" else "${hz.toInt()}"
                val gain = bands.getOrElse(index) { 0f }
                val bandA11y = stringResource(R.string.player_equalizer_band_a11y, label)
                val bandState = stringResource(
                    R.string.player_equalizer_db_state,
                    "%.1f".format(gain),
                )
                Text(
                    "$label Hz  ${"%.1f".format(gain)} dB",
                    color = onSurface,
                    fontSize = textLabelS(),
                )
                Slider(
                    value = gain,
                    onValueChange = { v ->
                        val next = bands.copyOf()
                        next[index] = v
                        bands = next
                        EqualizerController.setBand(context, index, v)
                    },
                    valueRange = -12f..12f,
                    enabled = enabled,
                    modifier = Modifier
                        .testTag("equalizer_band_$index")
                        .semantics {
                            contentDescription = bandA11y
                            stateDescription = bandState
                        },
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .alpha(editAlpha)
                .testTag("equalizer_save_section"),
        ) {
            if (named.isNotEmpty()) {
                Text(
                    stringResource(R.string.player_equalizer_presets),
                    color = onSurface,
                    fontSize = textLabelS(),
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    Modifier
                        .fillMaxWidth()
                        .testTag("equalizer_named_presets"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    named.forEach { name ->
                        val namedSelected = remember(curveKey, name) {
                            EqualizerController.matchesNamedPreset(name)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(
                                selected = namedSelected,
                                onClick = {
                                    EqualizerController.loadNamedPreset(context, name)
                                    syncFromController()
                                },
                                label = { Text(name) },
                                modifier = Modifier.testTag("equalizer_named_$name"),
                            )
                            val deleteDesc =
                                stringResource(R.string.player_equalizer_delete_preset, name)
                            IconButton(
                                onClick = {
                                    EqualizerController.deleteNamedPreset(context, name)
                                    named = EqualizerController.namedPresetNames()
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("equalizer_delete_$name")
                                    .semantics { contentDescription = deleteDesc },
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = onVariant,
                                    modifier = Modifier.testTag("equalizer_delete_icon_$name"),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(48) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("equalizer_preset_name"),
                    singleLine = true,
                    label = { Text(stringResource(R.string.player_equalizer_preset_name)) },
                )
                TextButton(
                    onClick = {
                        EqualizerController.saveNamedPreset(context, draftName)
                        named = EqualizerController.namedPresetNames()
                        draftName = ""
                    },
                    enabled = draftName.isNotBlank(),
                    modifier = Modifier.testTag("equalizer_save_preset"),
                ) {
                    Text(stringResource(R.string.player_equalizer_save_preset))
                }
            }
        }
        Spacer(Modifier.height(spacingM()))
    }
}

/** Maps [EqualizerController.OutputRouteKind] to a Material glyph for the EQ sheet. */
fun equalizerOutputIcon(kind: EqualizerController.OutputRouteKind): ImageVector =
    when (kind) {
        EqualizerController.OutputRouteKind.Default -> Icons.Default.Equalizer
        EqualizerController.OutputRouteKind.Speaker -> Icons.Default.Speaker
        EqualizerController.OutputRouteKind.Wired -> Icons.Default.Headphones
        EqualizerController.OutputRouteKind.Bluetooth -> Icons.Default.Bluetooth
        EqualizerController.OutputRouteKind.Usb -> Icons.Default.Usb
        EqualizerController.OutputRouteKind.Other -> Icons.Default.DevicesOther
    }
