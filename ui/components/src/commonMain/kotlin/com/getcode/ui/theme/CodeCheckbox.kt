package com.getcode.ui.theme

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.ContentAlpha
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.getcode.theme.CodeTheme

object CodeCheckboxDefaults {

    val colors: CheckboxColors
        @Composable get() {
            val colors = CodeTheme.colors
            // The filled primary's box and ink: white with a black tick in dark, the reverse in light.
            return CheckboxDefaults.colors(
                checkedColor = colors.action,
                uncheckedColor = colors.textMain.copy(alpha = UNCHECKED_ALPHA),
                checkmarkColor = colors.textAction,
                disabledCheckedColor = colors.action.copy(alpha = ContentAlpha.disabled),
                disabledUncheckedColor = colors.textMain.copy(alpha = ContentAlpha.disabled),
            )
        }

    private const val UNCHECKED_ALPHA = 0.5f
}

@Composable
fun CodeCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = CodeCheckboxDefaults.colors,
        interactionSource = interactionSource,
    )
}