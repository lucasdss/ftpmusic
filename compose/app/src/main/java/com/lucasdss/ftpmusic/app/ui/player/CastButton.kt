package com.lucasdss.ftpmusic.app.ui.player

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.lucasdss.ftpmusic.app.R
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.ui.*

/**
 * Cast button — adaptively sized circle per design v4.
 * Idle: rgba(255,255,255,0.06) bg, rgba(255,255,255,0.08) border, #666 icon.
 * Active (casting): rgba(0,200,180,0.15) bg, rgba(0,200,180,0.30) border, #00c8b4 icon.
 * Tap → opens Cast picker. Hidden off Wi‑Fi/Ethernet unless casting/connecting (ADR-0172).
 */
@Composable
fun CastButton(
    modifier: Modifier = Modifier,
    /** False while AppHeader collapsed — blocks ghost taps (ADR-0097 / ADR-0100). */
    enabled: Boolean = true,
    /** Now Playing plate: 48dp black circle. App header keeps the compact button. */
    prominent: Boolean = false,
) {
    // Collect transport so leaving Wi‑Fi recomposes visibility (ADR-0172).
    val onWifiOrEthernet by NetworkPolicyState.wifiOrEthernetFlow.collectAsState()
    val isCasting = CastButtonState.isCasting.value
    val connecting = CastButtonState.connectingDeviceName.value != null
    val visible = onWifiOrEthernet || isCasting || connecting

    LaunchedEffect(visible) {
        CastButtonState.dismissPickerIfNotVisible()
    }

    if (!visible) return

    val active = isCasting || connecting
    val description = stringResource(
        if (isCasting) R.string.player_cast_disconnect else R.string.player_cast_to_device,
    )
    Box(
        modifier = modifier
            .size(if (prominent) adp(48f) else adp(36f))
            .clip(CircleShape)
            .background(
                when {
                    prominent -> Color.Black.copy(alpha = 0.35f)
                    active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                    else -> Color.White.copy(alpha = 0.06f)
                },
            )
            .then(
                if (prominent) {
                    Modifier
                } else {
                    Modifier.border(
                        width = adp(1f),
                        color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.08f),
                        shape = CircleShape,
                    )
                },
            )
            .clickable(enabled = enabled) {
                CastButtonState.showDialog.value = true
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isCasting) Icons.Default.CastConnected else Icons.Default.Cast,
            contentDescription = description,
            tint = when {
                prominent && active -> MaterialTheme.colorScheme.primary
                prominent -> Color.White.copy(alpha = 0.85f)
                active -> MaterialTheme.colorScheme.primary
                else -> Color(0xFF666666)
            },
            modifier = Modifier.size(if (prominent) iconSmall() else adp(15f)),
        )
    }
}
