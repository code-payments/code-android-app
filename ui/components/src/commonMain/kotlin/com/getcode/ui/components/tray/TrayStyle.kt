package com.getcode.ui.components.tray

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.getcode.theme.CodeTheme

/**
 * The tone of a tray: a standard one, or one reporting a success or an error. Success draws as
 * standard. Error darkens the card under red fading down from its top edge and tints the icon red.
 */
enum class TrayStyle {
    /** Information, a decision or a confirmation. */
    Standard,

    /** Something finished as hoped. */
    Success,

    /** Something failed, or a warning before an action that can't be undone. */
    Error,
}

/** Whether the card darkens under red fading down from its top edge. */
internal val TrayStyle.fadesRed: Boolean
    get() = when (this) {
        TrayStyle.Standard, TrayStyle.Success -> false
        TrayStyle.Error -> true
    }

/** The header icon's tint. */
internal val TrayStyle.iconColor: Color
    @Composable get() = when (this) {
        TrayStyle.Standard, TrayStyle.Success -> CodeTheme.colors.textSecondary
        TrayStyle.Error -> CodeTheme.colors.textError
    }
