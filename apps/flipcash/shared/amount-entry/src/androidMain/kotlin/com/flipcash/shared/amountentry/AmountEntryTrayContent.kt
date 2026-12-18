package com.flipcash.shared.amountentry

// kmp-audit: will call AmountWithKeypad, which :apps:flipcash:core-ui declares in androidMain

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The amount keypad hosted inside a tray page, for the request creation tray's amount page (iOS
 * `TrayAmountEntry`). Unlike [AmountEntryScreen] it draws no scaffold, app bar or bottom bar: the
 * tray owns the title, the X and the action slot, and the page passes [controller]'s confirm state
 * to its own Next. It draws the amount, the [caption] under it ("Per person" in a private group,
 * null in a tip DM), drawn as an error when [isCaptionError], and the keypad.
 *
 * Stub: draws nothing. The creation tray slice fills it in; nothing calls it yet.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun AmountEntryTrayContent(
    controller: AmountEntryController,
    caption: String?,
    modifier: Modifier = Modifier,
    isCaptionError: Boolean = false,
) {
}
