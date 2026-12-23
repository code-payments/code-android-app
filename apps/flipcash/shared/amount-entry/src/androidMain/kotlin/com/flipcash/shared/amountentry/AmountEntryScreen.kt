package com.flipcash.shared.amountentry

// kmp-audit: calls AmountWithKeypad and SlideToConfirm, which :apps:flipcash:core-ui and :ui:components declare in androidMain

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.ui.AmountEntryField
import com.flipcash.app.core.ui.AmountWithKeypad
import com.flipcash.app.core.ui.LargeAmountField
import com.flipcash.app.core.ui.ConfirmationStyle
import com.getcode.ui.components.SlideToConfirm
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.core.drawnMarker
import com.getcode.ui.components.button.FlipcashButton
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
    /** False draws typed digits at once instead of rolling them in and out. */
    digitTransitions: Boolean = true,
) {
    val delegateState by controller.state.collectAsStateWithLifecycle()
    val config by controller.config.collectAsStateWithLifecycle()

    // A hosted swipe's travel: everything but the amount, the swipe and an error dims as it grows,
    // and the keypad locks while the thumb is off rest, so the amount can't change mid-send.
    var swipeProgress by remember { mutableFloatStateOf(0f) }
    val swipeOffRest by remember { derivedStateOf { swipeProgress > 0f } }
    val dimAlpha = { 1f - (1f - SWIPE_MAX_DIM) * swipeProgress.coerceIn(0f, 1f) }

    CodeScaffold(
        topBar = { appBar?.invoke() },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    // The action slot: 32 from the screen's sides and bottom edge for the button
                    // and the swipe alike (iOS's `ActionSlotInsets`).
                    .bottomEdgePadding(ACTION_SLOT_INSET)
                    .padding(horizontal = ACTION_SLOT_INSET),
            ) {
                when (config.action.style) {
                    ConfirmationStyle.Button -> {
                        val enabled = config.canConfirm && config.action.loadingState.isIdle
                        val (text, inlineContent) = config.action.label.annotated(enabled)
                        FlipcashButton(
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth(),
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
                            onProgress = { swipeProgress = it },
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
        // An error stays bright while the rest dims.
        val hintAlpha = if (isError) ({ 1f }) else dimAlpha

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
            dimAlpha = dimAlpha,
            keypadLocked = swipeOffRest,
            onNumberPressed = { controller.onNumber(it) },
            onBackspace = { controller.onBackspace() },
            onDecimal = { controller.onDecimal() },
        ) {
            if (largeHeader) {
                LargeAmountField(
                    amountAnimatedModel = delegateState.amountAnimatedModel,
                    prefix = config.symbolOverride ?: delegateState.currency.selected?.symbol.orEmpty(),
                    placeholder = "0",
                    hint = hintText,
                    isError = isError,
                    decimalPlaces = delegateState.currency.fractionUnits,
                    caption = headerCaption,
                    hintAlpha = hintAlpha,
                    digitTransitions = digitTransitions,
                )
            } else {
                AmountEntryField(
                    amountAnimatedModel = delegateState.amountAnimatedModel,
                    prefix = config.symbolOverride ?: delegateState.currency.selected?.symbol.orEmpty(),
                    placeholder = "0",
                    hint = hintText,
                    isError = isError,
                    decimalPlaces = delegateState.currency.fractionUnits,
                    hintAlpha = hintAlpha,
                    digitTransitions = digitTransitions,
                )
            }
        }
    }
}

/** The opacity everything but the amount, the swipe and an error falls to at the swipe's full travel. */
private const val SWIPE_MAX_DIM = 0.1f

/** The action slot's inset from the screen's sides and bottom edge (iOS's `ActionSlotInsets`). */
private val ACTION_SLOT_INSET = 32.dp
