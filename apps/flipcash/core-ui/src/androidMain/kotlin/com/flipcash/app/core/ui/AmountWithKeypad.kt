package com.flipcash.app.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.text.AmountAnimatedInputUiModel
import com.getcode.ui.components.text.AmountArea
import com.getcode.ui.theme.CodeKeyPad
import com.getcode.utils.network.LocalNetworkObserver

/**
 * Amount entry: an amount field stacked over a keypad, with an optional row between the two.
 *
 * The upper region and the strip above the keypad are slots, so a flow supplies whatever header
 * it needs rather than this component collecting a flag per variant. [AmountEntryField] is the
 * default header; [LargeAmountField] is the v2 (Get/Convert) one.
 */
@Composable
fun AmountWithKeypad(
    onNumberPressed: (Int) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    decimalPlaces: Int = 2,
    onDecimal: () -> Unit = { },
    /** Optional row rendered between the amount and the keypad (e.g. a Convert destination picker). */
    accessory: (@Composable () -> Unit)? = null,
    /**
     * The accessory's and keypad's opacity, read at draw time: a hosted swipe dims them as its
     * thumb travels, and leaves the amount (in [amountField]) as it is.
     */
    dimAlpha: () -> Float = { 1f },
    /** Takes the keypad out of touch and accessibility, so the amount can't change mid-send. */
    keypadLocked: Boolean = false,
    amountField: @Composable BoxScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        // Match iOS KeyPadView's 1.18 aspect ratio so keys stay proportional on tall phones,
        // while clamping on short viewports so the amount header never gets crushed.
        val idealKeypadHeight = maxWidth / KEYPAD_ASPECT_RATIO
        val maxKeypadHeight = maxHeight * KEYPAD_MAX_HEIGHT_FRACTION
        val keypadHeight = minOf(idealKeypadHeight, maxKeypadHeight)

        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                content = amountField,
            )

            accessory?.let {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .padding(bottom = CodeTheme.dimens.inset)
                        .graphicsLayer { alpha = dimAlpha() },
                ) { it() }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = CodeTheme.dimens.inset)
                    .height(keypadHeight)
                    .graphicsLayer { alpha = dimAlpha() }
                    .then(if (keypadLocked) Modifier.clearAndSetSemantics { } else Modifier),
            ) {
                CodeKeyPad(
                    modifier = Modifier.fillMaxSize(),
                    onNumber = onNumberPressed,
                    onClear = onBackspace,
                    onDecimal = onDecimal,
                    isDecimal = decimalPlaces > 0,
                )
                if (keypadLocked) {
                    // On top of the keys, which read raw motion events and ignore consumption, so
                    // the touch never reaches them.
                    Box(
                        Modifier
                            .matchParentSize()
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent().changes.forEach { it.consume() }
                                    }
                                }
                            }
                    )
                }
            }
        }
    }
}

/** iOS `KeyPadView`'s width-to-height ratio (`.aspectRatio(1.18, contentMode: .fit)`). */
private const val KEYPAD_ASPECT_RATIO = 1.18f

/** Cap the keypad's height share on short or split-screen viewports so the header stays readable. */
private const val KEYPAD_MAX_HEIGHT_FRACTION = 0.56f

/**
 * The default amount field: centred in its region at display-large. Carries no currency flag or
 * picker — the amount is always in the viewer's preferred currency.
 */
@Composable
fun BoxScope.AmountEntryField(
    amountAnimatedModel: AmountAnimatedInputUiModel,
    prefix: String = "",
    placeholder: String = "",
    decimalPlaces: Int = 2,
    hint: String = "",
    isError: Boolean = false,
    /** The hint's opacity, read at draw time; amount entry dims it under a travelling swipe. */
    hintAlpha: () -> Float = { 1f },
    /** Applied to the amount itself (its symbol and digits), not the field around it. */
    amountModifier: Modifier = Modifier,
    /** False draws each digit at once instead of rolling it in and out. */
    digitTransitions: Boolean = true,
) {
    val networkObserver = LocalNetworkObserver.current
    val networkState by networkObserver.state.collectAsStateWithLifecycle()

    AmountArea(
        amountModifier = amountModifier,
        modifier = Modifier
            .fillMaxWidth()
            .align(Alignment.Center)
            .padding(horizontal = CodeTheme.dimens.inset),
        amountPrefix = prefix,
        amountText = "",
        placeholder = placeholder,
        captionText = hint,
        currencyResId = null,
        isAltCaptionKinIcon = false,
        isAltCaption = isError,
        uiModel = amountAnimatedModel,
        isAnimated = true,
        isClickable = false,
        networkState = networkState,
        textStyle = CodeTheme.typography.displayLarge,
        decimalPlaces = decimalPlaces,
        captionTextStyle = CodeTheme.typography.textMedium,
        captionSpacing = CodeTheme.dimens.grid.x1,
        captionAlpha = hintAlpha,
        digitTransitions = digitTransitions,
    )
}

/**
 * v2 amount field: top-anchored and left-aligned at display-extra-large over an "$X available"
 * line. Carries no currency flag or chevron, like [AmountEntryField].
 *
 * @param caption optional text rendered immediately under the amount. It belongs here rather than
 * in [AmountWithKeypad]'s accessory strip: the strip sits at the bottom of the amount region, which
 * on this top-anchored layout leaves it floating above the keypad with the amount far overhead.
 */
@Composable
fun LargeAmountField(
    amountAnimatedModel: AmountAnimatedInputUiModel,
    modifier: Modifier = Modifier,
    prefix: String = "",
    placeholder: String = "",
    decimalPlaces: Int = 2,
    hint: String = "",
    isError: Boolean = false,
    caption: (@Composable () -> Unit)? = null,
    /** The hint's and [caption]'s opacity, read at draw time; amount entry dims them under a travelling swipe. */
    hintAlpha: () -> Float = { 1f },
    /** False draws each digit at once instead of rolling it in and out. */
    digitTransitions: Boolean = true,
) {
    val networkObserver = LocalNetworkObserver.current
    val networkState by networkObserver.state.collectAsStateWithLifecycle()

    Column(modifier = modifier.fillMaxSize()) {
        // The gap below the app bar, so the amount isn't jammed against the chrome — AmountArea's
        // own row contributes 8dp on top of this. height() rather than heightIn(max=): the latter
        // only lifts the max constraint, and a bare Spacer has no intrinsic size, so it measures to
        // the minimum and collapses to nothing. height() fixes both bounds, and still coerces into
        // the incoming constraints — so on a screen too short to grant the weighted share it gives
        // way rather than squeezing the 74sp digits.
        Spacer(
            modifier = Modifier
                .weight(1f, fill = false)
                .height(CodeTheme.dimens.grid.x8)
        )
        AmountArea(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CodeTheme.dimens.inset),
            amountPrefix = prefix,
            amountText = "",
            placeholder = placeholder,
            // Empty rather than null reserves a blank hint line, which would sit between the
            // amount and [caption]. Nothing here toggles a hint on and off mid-entry, so there is
            // no jump to guard against by holding the space.
            captionText = hint.takeIf { it.isNotEmpty() },
            currencyResId = null,
            isAltCaptionKinIcon = false,
            isAltCaption = isError,
            uiModel = amountAnimatedModel,
            isAnimated = true,
            isClickable = false,
            networkState = networkState,
            textStyle = CodeTheme.typography.displayExtraLarge,
            horizontalAlignment = Alignment.Start,
            contentColor = if (amountAnimatedModel.amountData.amount == 0.0) {
                CodeTheme.colors.textPlaceholder
            } else {
                CodeTheme.colors.textMain
            },
            decimalPlaces = decimalPlaces,
            // Amount entry v2 (iOS EnterAmountHeader): the hint reads 16sp Regular under the amount.
            captionTextStyle = CodeTheme.typography.textBody,
            captionSpacing = CodeTheme.dimens.grid.x1,
            captionAlpha = hintAlpha,
            digitTransitions = digitTransitions,
        )
        caption?.let {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CodeTheme.dimens.inset)
                    .padding(top = CodeTheme.dimens.grid.x1)
                    .graphicsLayer { alpha = hintAlpha() },
            ) { it() }
        }
    }
}
