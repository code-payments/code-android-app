package com.flipcash.app.core.onramp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.ButtonColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flipcash.core.R
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonStyle

@Composable
fun buildExternalWalletButtonLabel(
    prefix: String,
    provider: OnRampProvider.UsesDeeplinks,
    isEnabled: Boolean = true,
    colors: ButtonColors = FlipcashButtonDefaults.colors(FlipcashButtonStyle.Filled),
): AnnotatedButtonLabel {
    val (title, icon) = when (provider) {
        OnRampProvider.Phantom -> stringResource(R.string.label_phantom) to painterResource(R.drawable.ic_phantom_wallet)
    }

    val currentIsEnabled by rememberUpdatedState(isEnabled)
    val currentColors by rememberUpdatedState(colors)

    return buildAnnotatedString {
        append(prefix)
        appendInlineContent("[icon]", alternateText = " ")
        append(title)
    } to mapOf(
        "[icon]" to InlineTextContent(
            placeholder = Placeholder(
                width = 25.sp,
                height = 14.sp,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter
            ),
            children = {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    val iconColor = if (currentIsEnabled) {
                        currentColors.contentColor
                    } else {
                        currentColors.disabledContentColor
                    }
                    Image(
                        modifier = Modifier.padding(
                            start = CodeTheme.dimens.staticGrid.x1 + 2.dp,
                            end = CodeTheme.dimens.staticGrid.x1
                        ),
                        painter = icon,
                        colorFilter = ColorFilter.tint(iconColor),
                        contentDescription = null
                    )
                }
            }
        )
    )
}
