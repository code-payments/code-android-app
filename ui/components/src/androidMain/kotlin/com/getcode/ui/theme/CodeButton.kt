package com.getcode.ui.theme

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material.ButtonColors
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.LocalContentColor
import androidx.compose.material.ProvideTextStyle
import androidx.compose.material3.LocalContentColor as M3LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.ButtonLabel
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonCore
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.button.FlipcashButtonStyle

/**
 * The legacy button styles. Each draws as a [FlipcashButtonStyle]: see [toFlipcashButtonStyle].
 */
@Deprecated("Use FlipcashButton with a FlipcashButtonStyle.")
enum class ButtonState {
    Bordered,
    Filled,
    Filled50,
    Filled20,
    Filled10,
    Filled05,
    BgBlur20,
    Subtle,
    ;

    /** The M2 colours of the [FlipcashButtonStyle] this draws as, with [textColor] for the label when specified. */
    @Composable
    fun colors(
        textColor: Color = Color.Unspecified,
    ): ButtonColors {
        val colors = FlipcashButtonDefaults.colors(toFlipcashButtonStyle())
        return ButtonDefaults.buttonColors(
            backgroundColor = colors.containerColor,
            contentColor = textColor.takeOrElse { colors.contentColor },
            disabledBackgroundColor = colors.disabledContainerColor,
            disabledContentColor = colors.disabledContentColor,
        )
    }
}

/**
 * The redesign's mapping: the text-only [ButtonState.Subtle] becomes a text link, and every
 * translucent or outlined fill becomes the subtle capsule.
 */
@Suppress("DEPRECATION")
fun ButtonState.toFlipcashButtonStyle(): FlipcashButtonStyle = when (this) {
    ButtonState.Filled -> FlipcashButtonStyle.Filled
    ButtonState.Filled05 -> FlipcashButtonStyle.Filled05
    ButtonState.Subtle -> FlipcashButtonStyle.TextLink
    ButtonState.Bordered,
    ButtonState.Filled50,
    ButtonState.Filled20,
    ButtonState.Filled10,
    ButtonState.BgBlur20,
    -> FlipcashButtonStyle.Subtle
}

@Deprecated("FlipcashButton takes isLoading and isSuccess.")
sealed interface ButtonContentState {
    data object Loading : ButtonContentState
    data object Successful : ButtonContentState
    data object Content : ButtonContentState
}

/** An empty, disabled text link that holds a text link's height where none shows. */
@Deprecated("Use an empty disabled FlipcashButton with FlipcashButtonStyle.TextLink, or a Spacer.")
@Suppress("DEPRECATION")
@Composable
fun CodeButtonSpacer(modifier: Modifier = Modifier) {
    CodeButton(
        modifier = modifier,
        buttonState = ButtonState.Subtle,
        enabled = false,
        text = "",
    ) {
    }
}

/**
 * Draws a [FlipcashButton] in the style [buttonState] maps to. [overrideContentPadding] selects
 * the compact size, since the sites that set it are the inline pills. [shape], [contentPadding]
 * and [style] are ignored: every button is a capsule with the house label.
 */
@Deprecated(
    "Use FlipcashButton.",
    ReplaceWith(
        "FlipcashButton(text = text, modifier = modifier, enabled = enabled, isLoading = isLoading, isSuccess = isSuccess, onClick = onClick)",
        "com.getcode.ui.components.button.FlipcashButton",
    ),
)
@Suppress("DEPRECATION", "UNUSED_PARAMETER")
@Composable
fun CodeButton(
    text: String,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(
        top = CodeTheme.dimens.grid.x2,
        bottom = CodeTheme.dimens.grid.x2,
    ),
    overrideContentPadding: Boolean = false,
    buttonState: ButtonState = ButtonState.Filled,
    textColor: Color = Color.Unspecified,
    shape: Shape = CodeTheme.shapes.small,
    style: TextStyle = CodeTheme.typography.textMedium,
    onClick: () -> Unit,
) {
    if (textColor.isSpecified) {
        LegacyButton(onClick, modifier, isLoading, isSuccess, enabled, buttonState, overrideContentPadding, textColor) {
            ButtonLabel(text)
        }
    } else {
        FlipcashButton(
            text = text,
            modifier = modifier,
            style = buttonState.toFlipcashButtonStyle(),
            size = overrideContentPadding.toSize(),
            enabled = enabled,
            isLoading = isLoading,
            isSuccess = isSuccess,
            onClick = onClick,
        )
    }
}

/** [CodeButton] with a styled [text] label and its [inlineContent]. */
@Deprecated("Use FlipcashButton.")
@Suppress("DEPRECATION", "UNUSED_PARAMETER")
@Composable
fun CodeButton(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(
        top = CodeTheme.dimens.grid.x2,
        bottom = CodeTheme.dimens.grid.x2,
    ),
    overrideContentPadding: Boolean = false,
    buttonState: ButtonState = ButtonState.Filled,
    textColor: Color = Color.Unspecified,
    shape: Shape = CodeTheme.shapes.small,
    style: TextStyle = CodeTheme.typography.textMedium,
    onClick: () -> Unit,
) {
    if (textColor.isSpecified) {
        LegacyButton(onClick, modifier, isLoading, isSuccess, enabled, buttonState, overrideContentPadding, textColor) {
            ButtonLabel(text, inlineContent)
        }
    } else {
        FlipcashButton(
            text = text,
            modifier = modifier,
            inlineContent = inlineContent,
            style = buttonState.toFlipcashButtonStyle(),
            size = overrideContentPadding.toSize(),
            enabled = enabled,
            isLoading = isLoading,
            isSuccess = isSuccess,
            onClick = onClick,
        )
    }
}

/** [CodeButton] with its own [content]; M2 and M3 content both take the label's colour and style. */
@Deprecated("Use FlipcashButton.")
@Suppress("DEPRECATION", "UNUSED_PARAMETER")
@Composable
fun CodeButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    enabled: Boolean = true,
    buttonState: ButtonState = ButtonState.Filled,
    shape: Shape = CodeTheme.shapes.small,
    contentPadding: PaddingValues = PaddingValues(
        top = CodeTheme.dimens.grid.x2,
        bottom = CodeTheme.dimens.grid.x2,
    ),
    overrideContentPadding: Boolean = false,
    contentColor: Color = Color.Unspecified,
    style: TextStyle = CodeTheme.typography.textMedium,
    sizeKey: Any? = null,
    content: @Composable RowScope.() -> Unit,
) {
    LegacyButton(onClick, modifier, isLoading, isSuccess, enabled, buttonState, overrideContentPadding, contentColor, content)
}

/** Draws through [FlipcashButtonCore], so the legacy sites share its click gate. */
@Suppress("DEPRECATION")
@Composable
private fun LegacyButton(
    onClick: () -> Unit,
    modifier: Modifier,
    isLoading: Boolean,
    isSuccess: Boolean,
    enabled: Boolean,
    buttonState: ButtonState,
    overrideContentPadding: Boolean,
    contentColor: Color,
    content: @Composable RowScope.() -> Unit,
) {
    FlipcashButtonCore(
        onClick = onClick,
        modifier = modifier,
        style = buttonState.toFlipcashButtonStyle(),
        size = overrideContentPadding.toSize(),
        enabled = enabled,
        isLoading = isLoading,
        isSuccess = isSuccess,
        contentColor = contentColor,
    ) {
        // Legacy content may be M2 Text, which reads M2's locals rather than M3's.
        CompositionLocalProvider(LocalContentColor provides M3LocalContentColor.current) {
            ProvideTextStyle(FlipcashButtonDefaults.labelStyle) {
                content()
            }
        }
    }
}

private fun Boolean.toSize() = if (this) FlipcashButtonSize.Compact else FlipcashButtonSize.Regular
