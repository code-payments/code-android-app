package com.getcode.ui.components.tray

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    enabled: Boolean = true,
) {
    TrayOptionRowSurface(
        onClick = onClick,
        // A button that reports its selection, as iOS's row adds the selected trait.
        modifier = modifier.semantics { selected = isSelected },
        isSelected = isSelected,
        enabled = enabled,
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

/**
 * A choice in a tray that acts at once, with its own body: [content] (such as a title over a
 * subtitle, and a trailing mark) on the option row's fill, with its press and haptic, padded
 * [TrayMetrics.RowContentInset] top and bottom for a body taller than one line. [enabled] false
 * drops the press.
 */
@Composable
fun TrayOptionRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    TrayOptionRowSurface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        verticalPadding = TrayMetrics.RowContentInset,
        content = content,
    )
}

@Composable
private fun TrayOptionRowSurface(
    onClick: () -> Unit,
    modifier: Modifier,
    isSelected: Boolean = false,
    enabled: Boolean = true,
    verticalPadding: Dp = 0.dp,
    content: @Composable RowScope.() -> Unit,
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
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = TrayMetrics.RowInset, vertical = verticalPadding),
        horizontalArrangement = Arrangement.spacedBy(TrayMetrics.RowIconGap),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
