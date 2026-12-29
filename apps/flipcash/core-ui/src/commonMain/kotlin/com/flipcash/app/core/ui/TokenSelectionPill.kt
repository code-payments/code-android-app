package com.flipcash.app.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.tokens.brandedName
import com.getcode.opencode.model.financial.Token
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.core.pressable
import com.getcode.util.resources.icons.CentralIcon

@Composable
fun TokenSelectionPill(
    token: Token?,
    modifier: Modifier = Modifier,
    background: Color = Color.Transparent,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = CodeTheme.dimens.grid.x3,
        vertical = CodeTheme.dimens.grid.x2,
    ),
    textStyle: TextStyle = CodeTheme.typography.screenTitle,
    imageSize: Dp = CodeTheme.dimens.staticGrid.x5,
    // False draws the currency alone, with no dropdown mark and nothing to tap, for a flow that is
    // locked to one currency.
    showsPicker: Boolean = true,
    // False keeps the tap but drops the dropdown mark, as a collection's pay sheet draws it.
    showsDropdownMark: Boolean = showsPicker,
    onClick: () -> Unit
) {
    val hasBackground = background != Color.Transparent
    val applyPadding = hasBackground || showsPicker
    Row(
        modifier = modifier
            .then(if (showsPicker) Modifier.minimumInteractiveComponentSize() else Modifier)
            .background(color = background, shape = CircleShape)
            .then(
                if (showsPicker) {
                    Modifier.pressable(shape = CircleShape, onClick = onClick)
                } else {
                    Modifier.clip(CircleShape)
                }
            )
            .then(if (applyPadding) Modifier.padding(contentPadding) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(
            space = CodeTheme.dimens.grid.x1,
            alignment = Alignment.CenterHorizontally
        )
    ) {
        token?.let {
            TokenIconWithName(
                tokenName = token.brandedName(),
                tokenImage = token.imageUrl,
                imageSize = imageSize,
                spacing = CodeTheme.dimens.grid.x1,
                textStyle = textStyle,
            )

            if (showsPicker && showsDropdownMark) {
                FlipcashIcon(
                    icon = CentralIcon.chevronDownMedium,
                    modifier = Modifier.testTag(TOKEN_SELECTION_DROPDOWN_TAG),
                    size = 16.dp,
                    tint = CodeTheme.colors.textMain,
                )
            }
        }
    }
}

@Composable
fun TokenSelectionPill(
    tokenName: String,
    tokenImageUrl: String?,
    tokenSymbol: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight(),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable { onClick() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(
                space = CodeTheme.dimens.grid.x1,
                alignment = Alignment.CenterHorizontally
            )
        ) {
            TokenIconWithName(
                tokenName = tokenName,
                tokenImage = tokenImageUrl,
                imageSize = CodeTheme.dimens.staticGrid.x5,
                spacing = CodeTheme.dimens.grid.x1,
            )

            FlipcashIcon(
                icon = CentralIcon.chevronDownMedium,
                modifier = Modifier.testTag(TOKEN_SELECTION_DROPDOWN_TAG),
                size = 16.dp,
                tint = CodeTheme.colors.textMain,
            )
        }
    }
}

const val TOKEN_SELECTION_DROPDOWN_TAG = "token_selection_dropdown_mark"