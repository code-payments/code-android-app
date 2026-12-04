package com.flipcash.app.balance.internal

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.ui.theme.ButtonState
import com.getcode.ui.theme.CodeButton

@Composable
internal actual fun MoneyActionButton(
    text: String,
    primary: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) = CodeButton(
    text = text,
    modifier = modifier,
    buttonState = if (primary) ButtonState.Filled else ButtonState.Filled10,
    onClick = onClick,
)

// Filled10 is the white-10% secondary the Withdraw button already uses. Capsule, label centred, at
// least 44 dp (iOS `.subtleCompact`) and taller when the label needs it at a large font size: the
// vertical content padding is what keeps a two-line label off the capsule's edge once the minimum
// stops being the larger of the two. CodeButton's own minimum touch target then makes the tap area
// 48 dp, the same as the Withdraw button above it.
//
// Spoken as [contentDescription] rather than the label: clearAndSetSemantics replaces what the
// button's children say, so it re-adds the click that the inner clickable would have supplied.
@Composable
internal actual fun MoneySeeMoreButton(
    text: String,
    contentDescription: String,
    modifier: Modifier,
    onClick: () -> Unit,
) = CodeButton(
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
    buttonState = ButtonState.Filled10,
    shape = CircleShape,
    contentPadding = PaddingValues(vertical = CodeTheme.dimens.grid.x2),
    overrideContentPadding = true,
    onClick = onClick,
)
