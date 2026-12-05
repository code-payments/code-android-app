package com.getcode.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.getcode.theme.CodeTheme

/**
 * A persistent warning in the list, such as "Notifications are off": a warning glyph, a title and a
 * subtitle, with an X at the end. The whole card is the tap target; the X dismisses it and takes a
 * 44 dp target of its own, so a stray tap near the edge lands on the card instead of closing it.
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
    val error = CodeTheme.colors.bannerError
    // The error colour as a wash over the page, so the card reads as a warning without leaving the
    // dark ground; the glyph is the same colour lifted toward the text so it stays legible on it.
    val fill = error.copy(alpha = 0.22f).compositeOver(CodeTheme.colors.background)
    val glyph = lerp(error, CodeTheme.colors.textMain, 0.45f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CodeTheme.shapes.large)
            .background(fill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = CodeTheme.dimens.grid.x3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
    ) {
        Icon(
            imageVector = Icons.Rounded.PriorityHigh,
            contentDescription = null,
            tint = glyph,
            modifier = Modifier.size(CodeTheme.dimens.staticGrid.x6),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = CodeTheme.dimens.grid.x3),
        ) {
            Text(
                text = title,
                style = CodeTheme.typography.textMedium.copy(fontWeight = FontWeight.SemiBold),
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(CodeTheme.dimens.staticGrid.x11)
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
