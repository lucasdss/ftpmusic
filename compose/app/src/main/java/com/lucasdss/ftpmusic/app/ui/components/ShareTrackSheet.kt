package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.repository.ShareExpiryPreset
import com.lucasdss.ftpmusic.app.ui.BrandTeal
import com.lucasdss.ftpmusic.app.ui.Surface
import com.lucasdss.ftpmusic.app.ui.spacing3XL
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.spacingXL
import com.lucasdss.ftpmusic.app.ui.textBodyM
import com.lucasdss.ftpmusic.app.ui.textHeadingS
import com.lucasdss.ftpmusic.app.ui.textLabelM

/**
 * Expiry picker + confirm for guest createShare (ADR-0167).
 * Parent supplies [onConfirm] with chosen expiresAtMs; parent creates + chooser.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareTrackSheet(
    title: String,
    artist: String?,
    onConfirm: (expiresAtMs: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var preset by remember { mutableStateOf(ShareExpiryPreset.DEFAULT) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        shape = RoundedCornerShape(topStart = spacingXL(), topEnd = spacingXL()),
    ) {
        Column(
            Modifier
                .padding(bottom = spacing3XL())
                .testTag("share_track_sheet"),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = spacingS()),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(32.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFF444444)),
                )
            }
            Column(Modifier.padding(horizontal = spacingXL(), vertical = spacingL())) {
                Text(
                    stringResource(R.string.player_share_track_title),
                    color = Color.White,
                    fontSize = textHeadingS(),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    title,
                    color = Color.White,
                    fontSize = textBodyM(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = spacingS()),
                )
                val subtitle = artist?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.player_share_track_unknown_artist)
                Text(
                    subtitle,
                    color = Color(0xFF888888),
                    fontSize = textLabelM(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.player_share_track_subtitle),
                    color = Color(0xFF888888),
                    fontSize = textLabelM(),
                    modifier = Modifier.padding(top = spacingS()),
                )
            }
            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(horizontal = spacingL()),
            )
            Text(
                stringResource(R.string.player_share_track_expires),
                color = Color(0xFFAAAAAA),
                fontSize = textLabelM(),
                modifier = Modifier.padding(horizontal = spacingXL(), vertical = spacingS()),
            )
            SegmentedChipRow {
                ExpiryChip(
                    label = stringResource(R.string.player_share_track_expiry_1d),
                    selected = preset == ShareExpiryPreset.ONE_DAY,
                    onClick = { preset = ShareExpiryPreset.ONE_DAY },
                    modifier = Modifier.weight(1f).testTag("share_expiry_1d"),
                )
                ExpiryChip(
                    label = stringResource(R.string.player_share_track_expiry_7d),
                    selected = preset == ShareExpiryPreset.SEVEN_DAYS,
                    onClick = { preset = ShareExpiryPreset.SEVEN_DAYS },
                    modifier = Modifier.weight(1f).testTag("share_expiry_7d"),
                )
                ExpiryChip(
                    label = stringResource(R.string.player_share_track_expiry_30d),
                    selected = preset == ShareExpiryPreset.THIRTY_DAYS,
                    onClick = { preset = ShareExpiryPreset.THIRTY_DAYS },
                    modifier = Modifier.weight(1f).testTag("share_expiry_30d"),
                )
                ExpiryChip(
                    label = stringResource(R.string.player_share_track_expiry_1y),
                    selected = preset == ShareExpiryPreset.ONE_YEAR,
                    onClick = { preset = ShareExpiryPreset.ONE_YEAR },
                    modifier = Modifier.weight(1f).testTag("share_expiry_1y"),
                )
            }
            Spacer(Modifier.height(spacingL()))
            Button(
                onClick = {
                    onConfirm(preset.expiresAtMs())
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = BrandTeal, contentColor = Color.Black),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacingXL())
                    .testTag("share_track_confirm"),
            ) {
                Text(
                    stringResource(R.string.player_share_track_confirm),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun ExpiryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SegmentedChip(label = label, selected = selected, onClick = onClick, modifier = modifier)
}
