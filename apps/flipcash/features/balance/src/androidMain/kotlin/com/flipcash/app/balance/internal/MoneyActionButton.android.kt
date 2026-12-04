package com.flipcash.app.balance.internal

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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

// Filled10 is the white-10% secondary the Withdraw button already uses; the compact size is a
// fixed 44 dp with the label centred, as on iOS.
@Composable
internal actual fun MoneySeeMoreButton(
    text: String,
    modifier: Modifier,
    onClick: () -> Unit,
) = CodeButton(
    text = text,
    modifier = modifier
        .fillMaxWidth()
        .height(44.dp),
    buttonState = ButtonState.Filled10,
    shape = CircleShape,
    contentPadding = PaddingValues(),
    overrideContentPadding = true,
    onClick = onClick,
)
