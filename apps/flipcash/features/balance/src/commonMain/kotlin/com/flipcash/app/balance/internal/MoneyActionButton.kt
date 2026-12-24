package com.flipcash.app.balance.internal

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.button.FlipcashButtonStyle

/**
 * One of the Money tab's two action buttons (node 13729:744): Add Money is [primary] and draws
 * Filled, Withdraw is not and draws Subtle.
 */
@Composable
internal fun MoneyActionButton(
    text: String,
    primary: Boolean,
    modifier: Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = FlipcashButton(
    text = text,
    modifier = modifier,
    enabled = enabled,
    style = if (primary) FlipcashButtonStyle.Filled else FlipcashButtonStyle.Subtle,
    onClick = onClick,
)

/**
 * The full-width button under the Money tab's last Recent Activity row (iOS `.subtleCompact`): the
 * Subtle capsule at the compact size, at least 44 dp tall.
 *
 * Spoken as [contentDescription] rather than the label: clearAndSetSemantics replaces what the
 * button's children say, so it re-adds the click that the inner clickable would have supplied.
 *
 * @param contentDescription What a screen reader reads in place of [text], naming where the button
 *   goes.
 */
@Composable
internal fun MoneySeeMoreButton(
    text: String,
    contentDescription: String,
    modifier: Modifier,
    onClick: () -> Unit,
) = FlipcashButton(
    text = text,
    modifier = modifier
        .fillMaxWidth()
        .heightIn(min = 44.dp)
        .clearAndSetSemantics {
            this.contentDescription = contentDescription
            role = Role.Button
            onClick {
                onClick()
                true
            }
        },
    style = FlipcashButtonStyle.Subtle,
    size = FlipcashButtonSize.Compact,
    onClick = onClick,
)
