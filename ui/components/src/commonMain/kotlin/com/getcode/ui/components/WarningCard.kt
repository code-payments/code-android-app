package com.getcode.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme

/** The X's tap target, kept at the minimum touch size whatever the grid preset scales to. */
private val DismissTarget = 44.dp

/** How far the X sits in from the card's trailing edge. */
private val DismissInset = 12.dp

/** The card never gets shorter than this, so a one-line subtitle still reads as a card. */
private val MinHeight = 70.dp

/**
 * A persistent warning in the list, such as "Notifications are off": a warning glyph, a title and a
 * subtitle on a neutral row, with an X at the end. The title and subtitle wrap rather than clip. The
 * whole card is the tap target; the X dismisses it and takes a 44 dp target of its own, so a stray
 * tap near the edge lands on the card instead of closing it.
 *
 * [dismissLabel] is the X's accessibility label.
 */
@Composable
fun WarningCard(
    title: String,
    subtitle: String,
    dismissLabel: String,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MinHeight)
            .clip(CodeTheme.shapes.large)
            .background(CodeTheme.colors.surfaceVariant)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.CenterStart)
                // Leave the X's slot clear so the text wraps before it.
                .padding(
                    start = CodeTheme.dimens.grid.x3,
                    end = DismissTarget + DismissInset * 2,
                    top = CodeTheme.dimens.grid.x3,
                    bottom = CodeTheme.dimens.grid.x3,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        ) {
            Icon(
                imageVector = Icons.Rounded.PriorityHigh,
                contentDescription = null,
                tint = CodeTheme.colors.bannerError,
                modifier = Modifier.size(CodeTheme.dimens.staticGrid.x6),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = CodeTheme.typography.textMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = CodeTheme.colors.textMain,
                )
                Text(
                    text = subtitle,
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = DismissInset)
                .size(DismissTarget)
                .clip(CircleShape)
                .clickable(onClick = onDismiss)
                .semantics { role = Role.Button }
                .testTag("warning_card_dismiss"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = dismissLabel,
                tint = CodeTheme.colors.textSecondary,
                modifier = Modifier.size(CodeTheme.dimens.staticGrid.x5),
            )
        }
    }
}
