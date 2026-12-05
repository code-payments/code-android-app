package com.getcode.ui.components.tray

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.FlipcashIcon
import com.getcode.util.resources.icons.CentralIcon

/**
 * One choice in a tray whose content is its own set of choices: an optional Central [icon], the
 * [title], and a check when [isSelected], on a rounded fill that rises when selected. Selection
 * snaps; a press answers with the bounded ripple and a selection tick on touch-down. Stack rows
 * [TrayMetrics.RowGap] apart.
 */
@Composable
fun TrayOptionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: CentralIcon? = null,
    isSelected: Boolean = false,
) {
    val shape = RoundedCornerShape(TrayMetrics.RowRadius)
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(interaction) {
        interaction.interactions.collect {
            if (it is PressInteraction.Press) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = TrayMetrics.RowHeight)
            .clip(shape)
            .background(if (isSelected) CodeTheme.colors.fillSelected else CodeTheme.colors.backgroundRow)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            // A button that reports its selection, as iOS's row adds the selected trait.
            .semantics { selected = isSelected }
            .padding(horizontal = TrayMetrics.RowInset),
        horizontalArrangement = Arrangement.spacedBy(TrayMetrics.RowIconGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            FlipcashIcon(icon, size = TrayMetrics.RowIconSize, tint = CodeTheme.colors.textMain)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = CodeTheme.colors.textMain,
            modifier = Modifier.weight(1f),
        )
        FlipcashIcon(
            CentralIcon.checkmark1,
            size = TrayMetrics.RowCheckSize,
            tint = CodeTheme.colors.textMain,
            modifier = Modifier.alpha(if (isSelected) 1f else 0f),
        )
    }
}
