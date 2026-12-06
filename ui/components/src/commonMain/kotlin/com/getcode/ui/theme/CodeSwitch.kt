package com.getcode.ui.theme

import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.getcode.theme.CodeTheme
import com.getcode.theme.onAccent
import com.getcode.theme.switchDisabledCheckedTrack
import com.getcode.theme.switchDisabledThumb
import com.getcode.theme.switchUncheckedBorder

object CodeToggleSwitchDefaults {

    private const val DISABLED_ALPHA = 0.38f

    val colors: SwitchColors
        @Composable get() {
            val colors = CodeTheme.colors
            return SwitchDefaults.colors(
                disabledCheckedThumbColor = colors.switchDisabledThumb,
                disabledUncheckedThumbColor = colors.switchDisabledThumb,
                disabledCheckedTrackColor = colors.switchDisabledCheckedTrack,
                disabledUncheckedTrackColor = colors.toggleUncheckedTrackColor.copy(DISABLED_ALPHA),
                // White in both appearances, as iOS's switch thumb is.
                checkedThumbColor = colors.onAccent,
                uncheckedThumbColor = colors.onAccent,
                checkedTrackColor = colors.success,
                uncheckedTrackColor = colors.toggleUncheckedTrackColor,
                uncheckedBorderColor = colors.switchUncheckedBorder,
                checkedBorderColor = colors.success,
                disabledUncheckedBorderColor = colors.toggleUncheckedTrackColor.copy(DISABLED_ALPHA),
                disabledCheckedBorderColor = colors.switchDisabledCheckedTrack,
            )
        }
}

@Composable
fun CodeToggleSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCheckedChange: ((Boolean) -> Unit)? = null,
) {
    Switch(
        checked = checked,
        modifier = modifier,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
        colors = CodeToggleSwitchDefaults.colors
    )
}