package com.getcode.ui.theme

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.ContentAlpha
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.getcode.theme.CodeTheme

object CodeRadioButtonDefaults {
    val colors: RadioButtonColors
        @Composable get() {
            val colors = CodeTheme.colors
            // A ring in the main text colour, as iOS's RadioButton strokes it.
            return RadioButtonDefaults.colors(
                selectedColor = colors.textMain,
                unselectedColor = colors.textMain.copy(alpha = UNSELECTED_ALPHA),
                disabledSelectedColor = colors.textMain.copy(alpha = ContentAlpha.disabled),
                disabledUnselectedColor = colors.textMain.copy(alpha = ContentAlpha.disabled),
            )
        }

    private const val UNSELECTED_ALPHA = 0.5f
}

@Composable
fun CodeRadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    RadioButton(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = CodeRadioButtonDefaults.colors,
        interactionSource = interactionSource,
    )
}