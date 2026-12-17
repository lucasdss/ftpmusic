package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerAudioProcessor
import com.lucasdss.ftpmusic.app.playback.eq.EqualizerController
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelS

@OptIn(ExperimentalMaterial3Api::class, UnstableApi::class)
@Composable
fun EqualizerSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var enabled by remember { mutableStateOf(EqualizerController.enabled) }
    var preamp by remember { mutableFloatStateOf(EqualizerController.preampDb) }
    var bands by remember { mutableStateOf(EqualizerController.bandsSnapshot()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacingL(), vertical = spacingM()),
        ) {
            Text(
                stringResource(R.string.player_equalizer_title),
                color = Color.White,
                fontSize = textHeadingS(),
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.player_equalizer_enabled),
                    color = Color.White,
                    fontSize = textLabelS(),
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        EqualizerController.setEnabled(context, it)
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EqualizerController.Preset.entries.forEach { preset ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            EqualizerController.applyPreset(context, preset)
                            enabled = true
                            preamp = EqualizerController.preampDb
                            bands = EqualizerController.bandsSnapshot()
                        },
                        label = { Text(preset.label) },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.player_equalizer_preamp, "%.1f".format(preamp)),
                color = Color.White,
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
                modifier = Modifier.semantics {
                    contentDescription = "Preamp $preamp dB"
                },
            )
            EqualizerAudioProcessor.BAND_HZ.forEachIndexed { index, hz ->
                val label = if (hz >= 1000f) "${(hz / 1000f).toInt()}k" else "${hz.toInt()}"
                val gain = bands.getOrElse(index) { 0f }
                Text(
                    "$label Hz  ${"%.1f".format(gain)} dB",
                    color = Color.White,
                    fontSize = textLabelS(),
                    modifier = Modifier.semantics {
                        contentDescription = "$label Hz equalizer band $gain dB"
                    },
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
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
