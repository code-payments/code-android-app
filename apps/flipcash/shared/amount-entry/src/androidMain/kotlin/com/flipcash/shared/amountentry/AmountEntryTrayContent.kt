package com.flipcash.shared.amountentry

// kmp-audit: calls AmountEntryField and CodeKeyPad, which :apps:flipcash:core-ui and :ui:components
// declare in androidMain

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.ui.AmountEntryField
import com.getcode.ui.theme.CodeKeyPad

/**
 * The amount keypad hosted inside a tray page, for the request creation tray's amount page (iOS
 * `TrayAmountEntry`). Unlike [AmountEntryScreen] it draws no scaffold, app bar or bottom bar: the
 * tray owns the title, the X and the action slot, and the page passes [controller]'s confirm state
 * to its own Next. It draws the amount, the [caption] under it ("Per person" in a private group,
 * null in a tip DM), drawn as an error when [isCaptionError], and the keypad.
 *
 * A tray wraps its content, so every height here is definite: a fixed amount block, and the
 * keypad at [AmountEntryScreen]'s 1.18 aspect ratio of the tray's width. A limit error from the
 * controller takes the caption's place while it shows.
 */
@Composable
fun AmountEntryTrayContent(
    controller: AmountEntryController,
    caption: String?,
    modifier: Modifier = Modifier,
    isCaptionError: Boolean = false,
    /** Applied to the amount itself (its symbol and digits), e.g. to share it with the next step. */
    amountModifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val config by controller.config.collectAsStateWithLifecycle()
    val limitError = (config.hint as? AmountEntryHint.Error)?.text

    Column(modifier.fillMaxWidth().testTag(AmountEntryTrayContentTag)) {
        Box(Modifier.fillMaxWidth().height(AmountBlockHeight)) {
            AmountEntryField(
                amountAnimatedModel = state.amountAnimatedModel,
                prefix = state.currency.selected?.symbol.orEmpty(),
                placeholder = "0",
                hint = limitError ?: caption.orEmpty(),
                isError = limitError != null || isCaptionError,
                decimalPlaces = state.currency.fractionUnits,
                amountModifier = amountModifier,
            )
        }
        CodeKeyPad(
            modifier = Modifier.fillMaxWidth().aspectRatio(KeypadAspectRatio),
            onNumber = { controller.onNumber(it) },
            onClear = { controller.onBackspace() },
            onDecimal = { controller.onDecimal() },
            isDecimal = state.currency.fractionUnits > 0,
        )
    }
}

const val AmountEntryTrayContentTag = "amount_entry_tray_content"

private val AmountBlockHeight = 132.dp
private const val KeypadAspectRatio = 1.18f
