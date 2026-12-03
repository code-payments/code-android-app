package com.flipcash.shared.amountentry

// kmp-audit: calls AmountWithKeypad, CodeButton and SlideToConfirm, which :apps:flipcash:core-ui and :ui:components declare in androidMain

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.ui.AmountEntryField
import com.flipcash.app.core.ui.AmountWithKeypad
import com.flipcash.app.core.ui.LargeAmountField
import com.flipcash.app.core.ui.ConfirmationStyle
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.SlideToConfirm
import com.getcode.ui.core.drawnMarker
import com.getcode.ui.theme.ButtonState
import com.getcode.ui.theme.CodeButton
import com.getcode.ui.theme.CodeScaffold

@Composable
fun AmountEntryScreen(
    controller: AmountEntryController,
    onConfirm: () -> Unit,
    appBar: (@Composable () -> Unit)? = null,
    /** v2 layout: top-anchored, left-aligned display-extra-large amount over an "$X available" line. */
    largeHeader: Boolean = false,
    /** Optional row rendered between the amount and the keypad. */
    accessory: (@Composable () -> Unit)? = null,
    /** Optional text rendered directly under the amount. [largeHeader] layouts only. */
    headerCaption: (@Composable () -> Unit)? = null,
) {
    val delegateState by controller.state.collectAsStateWithLifecycle()
    val config by controller.config.collectAsStateWithLifecycle()

    CodeScaffold(
        topBar = { appBar?.invoke() },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .fillMaxWidth()
                    .padding(horizontal = CodeTheme.dimens.inset)
                    .padding(bottom = CodeTheme.dimens.grid.x2),
            ) {
                when (config.action.style) {
                    ConfirmationStyle.Button -> {
                        val enabled = config.canConfirm && config.action.loadingState.isIdle
                        val (text, inlineContent) = config.action.label.annotated(enabled)
                        CodeButton(
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth(),
                            buttonState = ButtonState.Filled,
                            isLoading = config.action.loadingState.loading,
                            isSuccess = config.action.loadingState.success,
                            text = text,
                            inlineContent = inlineContent,
                        ) {
                            onConfirm()
                        }
                    }

                    ConfirmationStyle.Slide -> {
                        SlideToConfirm(
                            onConfirm = onConfirm,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = config.canConfirm && config.action.loadingState.isIdle,
                            isLoading = config.action.loadingState.loading,
                            isSuccess = config.action.loadingState.success,
                            label = config.action.label.text,
                        )
                    }
                }
            }
        },
    ) { padding ->
        val hintText = when (val hint = config.hint) {
            is AmountEntryHint.None -> ""
            is AmountEntryHint.Info -> hint.text
            is AmountEntryHint.Error -> hint.text
        }
        val isError = config.hint is AmountEntryHint.Error

        AmountWithKeypad(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // Timed by the screen-open benchmark: the amount reads with its currency symbol.
                .then(
                    if (delegateState.currency.selected != null) {
                        Modifier.drawnMarker("amount_entry_content")
                    } else {
                        Modifier
                    },
                ),
            decimalPlaces = delegateState.currency.fractionUnits,
            accessory = accessory,
            onNumberPressed = { controller.onNumber(it) },
            onBackspace = { controller.onBackspace() },
            onDecimal = { controller.onDecimal() },
        ) {
            if (largeHeader) {
                LargeAmountField(
                    amountAnimatedModel = delegateState.amountAnimatedModel,
                    prefix = delegateState.currency.selected?.symbol.orEmpty(),
                    placeholder = "0",
                    hint = hintText,
                    isError = isError,
                    decimalPlaces = delegateState.currency.fractionUnits,
                    caption = headerCaption,
                )
            } else {
                AmountEntryField(
                    amountAnimatedModel = delegateState.amountAnimatedModel,
                    prefix = delegateState.currency.selected?.symbol.orEmpty(),
                    placeholder = "0",
                    hint = hintText,
                    isError = isError,
                    decimalPlaces = delegateState.currency.fractionUnits,
                )
            }
        }
    }
}
