package com.lucasdss.ftpmusic.app.ui.components

import androidx.compose.material3.MaterialTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lucasdss.ftpmusic.app.ui.LocalFtpColors
import com.lucasdss.ftpmusic.app.ui.adp
import com.lucasdss.ftpmusic.app.ui.spacingL
import com.lucasdss.ftpmusic.app.ui.spacingS
import com.lucasdss.ftpmusic.app.ui.textLabelL
import com.lucasdss.ftpmusic.app.ui.textMicro

/**
 * Brand-forward segmented control: teal fill when selected, LocalFtpColors.current.surfaceChip when idle.
 * Used by Library tabs and Favorites modes for one visual language.
 * ADR-0173: Role.Tab + selected semantics, min touch floor.
 */
@Composable
fun SegmentedChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FittingText(
        text = label,
        color = if (selected) Color.Black else Color.White,
        fontSize = textLabelL(),
        minFontSize = textMicro(),
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        modifier = modifier
            .heightIn(min = minTouchTarget())
            .clip(RoundedCornerShape(adp(20f)))
            .background(if (selected) MaterialTheme.colorScheme.primary else LocalFtpColors.current.surfaceChip)
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.Tab,
            )
            .padding(vertical = spacingS()),
    )
}

@Composable
fun SegmentedChipRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .selectableGroup()
            .padding(horizontal = spacingL(), vertical = spacingS()),
        horizontalArrangement = Arrangement.spacedBy(spacingS()),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
