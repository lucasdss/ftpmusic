package com.lucasdss.ftpmusic.app.ui.player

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
import com.lucasdss.ftpmusic.app.data.cache.NetworkPolicyState
import com.lucasdss.ftpmusic.app.ui.*
import com.lucasdss.ftpmusic.app.ui.BrandTeal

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

    Box(
        modifier = modifier
            .size(adp(36f))
            .clip(CircleShape)
            .background(
                if (isCasting) {
                    BrandTeal.copy(alpha = 0.15f)
                } else {
                    Color.White.copy(alpha = 0.06f)
                },
            )
            .border(
                width = adp(1f),
                color = if (isCasting) {
                    BrandTeal.copy(alpha = 0.30f)
                } else {
                    Color.White.copy(alpha = 0.08f)
                },
                shape = CircleShape,
            )
            .clickable(enabled = enabled) {
                CastButtonState.showDialog.value = true
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isCasting) Icons.Default.CastConnected else Icons.Default.Cast,
            contentDescription = if (isCasting) "Disconnect Cast" else "Cast to device",
            tint = if (isCasting) BrandTeal else Color(0xFF666666),
            modifier = Modifier.size(adp(15f)),
        )
    }
}
