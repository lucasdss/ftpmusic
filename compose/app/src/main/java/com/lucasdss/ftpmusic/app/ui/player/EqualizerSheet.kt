package com.lucasdss.ftpmusic.app.ui.player

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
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
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, UnstableApi::class)
@Composable
fun EqualizerSheetContent(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(EqualizerController.enabled) }
    var preamp by remember { mutableFloatStateOf(EqualizerController.preampDb) }
    var bands by remember { mutableStateOf(EqualizerController.bandsSnapshot()) }
    var named by remember { mutableStateOf(EqualizerController.namedPresetNames()) }
    var draftName by remember { mutableStateOf("") }
    var presetMenuExpanded by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }
    val outputLabel = EqualizerController.outputDisplayName(context)
    val outputIcon = equalizerOutputIcon(EqualizerController.outputRouteKind())
    val editAlpha = if (enabled) 1f else 0.45f
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val primary = LocalFtpColors.current.primary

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
        Spacer(Modifier.height(12.dp))

        val curveKey = bands.contentHashCode() to preamp
        val matchedBuiltin = remember(curveKey) {
            EqualizerController.Preset.entries.firstOrNull { EqualizerController.matchesPreset(it) }
        }
        val selectedLabel = if (matchedBuiltin != null) {
            stringResource(equalizerPresetLabelRes(matchedBuiltin))
        } else {
            stringResource(R.string.player_equalizer_preset_custom)
        }
        val selectedIcon = matchedBuiltin?.let { EqualizerPresetIcons.forPreset(it) }
            ?: EqualizerPresetIcons.Custom

        ExposedDropdownMenuBox(
            expanded = presetMenuExpanded && enabled,
            onExpandedChange = { if (enabled) presetMenuExpanded = it },
            modifier = Modifier
                .fillMaxWidth()
                .alpha(editAlpha)
                .testTag("equalizer_preset_menu"),
        ) {
            OutlinedTextField(
                value = selectedLabel,
                onValueChange = {},
                readOnly = true,
                enabled = enabled,
                label = { Text(stringResource(R.string.player_equalizer_preset)) },
                leadingIcon = {
                    Icon(
                        selectedIcon,
                        contentDescription = null,
                        tint = if (enabled) primary else onVariant,
                        modifier = Modifier
                            .size(24.dp)
                            .testTag("equalizer_preset_icon"),
                    )
                },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetMenuExpanded) },
                modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = enabled)
                    .fillMaxWidth()
                    .testTag("equalizer_preset_field"),
            )
            ExposedDropdownMenu(
                expanded = presetMenuExpanded && enabled,
                onDismissRequest = { presetMenuExpanded = false },
            ) {
                EqualizerController.Preset.entries.forEach { preset ->
                    val label = stringResource(equalizerPresetLabelRes(preset))
                    val icon = EqualizerPresetIcons.forPreset(preset)
                    val selected = matchedBuiltin == preset
                    DropdownMenuItem(
                        text = { Text(label) },
                        leadingIcon = {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = if (selected) primary else onVariant,
                                modifier = Modifier.size(24.dp),
                            )
                        },
                        onClick = {
                            EqualizerController.applyPreset(context, preset)
                            syncFromController()
                            presetMenuExpanded = false
                        },
                        modifier = Modifier.testTag("equalizer_preset_${preset.name.lowercase()}"),
                    )
                }
            }
        }

        if (matchedBuiltin != null) {
            Text(
                stringResource(equalizerPresetBlurbRes(matchedBuiltin)),
                color = onVariant,
                fontSize = textLabelS(),
                modifier = Modifier
                    .padding(top = 10.dp)
                    .alpha(editAlpha)
                    .testTag("equalizer_preset_blurb"),
            )
        }

        Spacer(Modifier.height(16.dp))
        val advancedA11y = stringResource(
            if (advancedExpanded) {
                R.string.player_equalizer_advanced_collapse
            } else {
                R.string.player_equalizer_advanced_expand
            },
        )
        TextButton(
            onClick = { advancedExpanded = !advancedExpanded },
            modifier = Modifier
                .testTag("equalizer_advanced")
                .semantics { contentDescription = advancedA11y },
        ) {
            Icon(
                if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = onVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.size(4.dp))
            Text(stringResource(R.string.player_equalizer_advanced))
        }

        AnimatedVisibility(visible = advancedExpanded) {
            Column {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .alpha(editAlpha)
                        .testTag("equalizer_bands"),
                ) {
                    Text(
                        stringResource(R.string.player_equalizer_zones),
                        color = onVariant,
                        fontSize = textLabelS(),
                        modifier = Modifier.testTag("equalizer_zones"),
                    )
                    Spacer(Modifier.height(8.dp))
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
                        val hzLabel = if (hz >= 1000f) "${(hz / 1000f).toInt()}k" else "${hz.toInt()}"
                        val role = stringResource(equalizerBandRoleRes(index))
                        val gain = bands.getOrElse(index) { 0f }
                        val bandA11y = stringResource(R.string.player_equalizer_band_a11y, hzLabel, role)
                        val bandState = stringResource(
                            R.string.player_equalizer_db_state,
                            "%.1f".format(gain),
                        )
                        Text(
                            stringResource(R.string.player_equalizer_band_label, hzLabel, role) +
                                "  ${"%.1f".format(gain)} dB",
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
            }
        }
        Spacer(Modifier.height(spacingM()))
    }
}

@StringRes
fun equalizerPresetLabelRes(preset: EqualizerController.Preset): Int =
    when (preset) {
        EqualizerController.Preset.FLAT -> R.string.player_equalizer_preset_flat
        EqualizerController.Preset.BASS_BOOST -> R.string.player_equalizer_preset_bass_boost
        EqualizerController.Preset.TREBLE_BOOST -> R.string.player_equalizer_preset_treble_boost
        EqualizerController.Preset.VOCAL -> R.string.player_equalizer_preset_vocal
        EqualizerController.Preset.POP -> R.string.player_equalizer_preset_pop
        EqualizerController.Preset.ROCK -> R.string.player_equalizer_preset_rock
        EqualizerController.Preset.JAZZ -> R.string.player_equalizer_preset_jazz
        EqualizerController.Preset.CLASSICAL -> R.string.player_equalizer_preset_classical
        EqualizerController.Preset.DANCE -> R.string.player_equalizer_preset_dance
        EqualizerController.Preset.HIP_HOP -> R.string.player_equalizer_preset_hip_hop
        EqualizerController.Preset.ELECTRONIC -> R.string.player_equalizer_preset_electronic
        EqualizerController.Preset.ACOUSTIC -> R.string.player_equalizer_preset_acoustic
    }

@StringRes
fun equalizerPresetBlurbRes(preset: EqualizerController.Preset): Int =
    when (preset) {
        EqualizerController.Preset.FLAT -> R.string.player_equalizer_preset_blurb_flat
        EqualizerController.Preset.BASS_BOOST -> R.string.player_equalizer_preset_blurb_bass_boost
        EqualizerController.Preset.TREBLE_BOOST -> R.string.player_equalizer_preset_blurb_treble_boost
        EqualizerController.Preset.VOCAL -> R.string.player_equalizer_preset_blurb_vocal
        EqualizerController.Preset.POP -> R.string.player_equalizer_preset_blurb_pop
        EqualizerController.Preset.ROCK -> R.string.player_equalizer_preset_blurb_rock
        EqualizerController.Preset.JAZZ -> R.string.player_equalizer_preset_blurb_jazz
        EqualizerController.Preset.CLASSICAL -> R.string.player_equalizer_preset_blurb_classical
        EqualizerController.Preset.DANCE -> R.string.player_equalizer_preset_blurb_dance
        EqualizerController.Preset.HIP_HOP -> R.string.player_equalizer_preset_blurb_hip_hop
        EqualizerController.Preset.ELECTRONIC -> R.string.player_equalizer_preset_blurb_electronic
        EqualizerController.Preset.ACOUSTIC -> R.string.player_equalizer_preset_blurb_acoustic
    }

@StringRes
fun equalizerBandRoleRes(index: Int): Int =
    when (index) {
        0 -> R.string.player_equalizer_band_sub_bass
        1 -> R.string.player_equalizer_band_bass
        2 -> R.string.player_equalizer_band_low_bass
        3 -> R.string.player_equalizer_band_low_mid
        4 -> R.string.player_equalizer_band_mid
        5 -> R.string.player_equalizer_band_high_mid
        6 -> R.string.player_equalizer_band_upper_mid
        7 -> R.string.player_equalizer_band_presence
        8 -> R.string.player_equalizer_band_brilliance
        else -> R.string.player_equalizer_band_air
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
