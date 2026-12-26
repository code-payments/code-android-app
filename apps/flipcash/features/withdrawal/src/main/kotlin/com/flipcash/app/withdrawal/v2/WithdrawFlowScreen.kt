package com.flipcash.app.withdrawal.v2

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.getcode.ui.core.rememberAnimationScale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.features.withdrawal.R as WithdrawalR
import com.flipcash.shared.payments.withdrawal.WithdrawalReceipt
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.solana.keys.base58
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.utils.ConstraintMode
import com.getcode.ui.utils.constrain
import kotlinx.coroutines.awaitCancellation

internal const val REVIEW_SURFACE_TAG = "withdraw-surface-review"
internal const val BREAKDOWN_SURFACE_TAG = "withdraw-surface-breakdown"
internal const val RECEIPT_SURFACE_TAG = "withdraw-surface-receipt"

private sealed interface FlowStep {
    data object Amount : FlowStep
    data class Address(val amount: WithdrawAmountResult) : FlowStep
    data class Review(val amount: WithdrawAmountResult, val address: WithdrawAddressResult) : FlowStep
}

/**
 * Amount, address, review and receipt as one flow (D2/D3). Money's Withdraw opens it through [WithdrawFlowHost]
 * (D4). [onExit] leaves Withdraw for Money.
 */
@Composable
internal fun WithdrawFlowScreen(
    onExit: () -> Unit,
    flow: WithdrawFlowViewModel = hiltViewModel(),
    // The two steps that own a Hilt view model are slots, so a test can put its own model behind them.
    amountStep: @Composable (onBack: () -> Unit, onNext: (WithdrawAmountResult) -> Unit) -> Unit =
        { onBack, onNext -> AmountStep(onBack, onNext) },
    addressStep: @Composable (
        amount: WithdrawAmountResult,
        onBack: () -> Unit,
        onChangeAmount: () -> Unit,
        onProceed: (WithdrawAddressResult) -> Unit,
    ) -> Unit = { amount, onBack, onChangeAmount, onProceed -> AddressStep(amount, onBack, onChangeAmount, onProceed) },
) {
    var step by remember { mutableStateOf<FlowStep>(FlowStep.Amount) }
    val blocked by flow.blocked.collectAsStateWithLifecycle()
    if (blocked) {
        LaunchedEffect(Unit) { onExit() }
        return
    }
    val reduceMotion = rememberAnimationScale().value == 0f
    // One live copy per depth: a step is keyed by how far in it is, so a new address or review replaces its own
    // copy and a collector or a swipe is never doubled. The step on its way out takes no taps.
    AnimatedContent(
        targetState = step,
        modifier = Modifier.fillMaxSize(),
        contentKey = { it.depth },
        transitionSpec = { stepTransition(forward = targetState.depth > initialState.depth, reduceMotion) },
        label = "withdraw-step",
    ) { current ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CodeTheme.colors.backgroundMain)
                .inertWhen(leaving),
        ) {
            CompositionLocalProvider(LocalStepLeaving provides leaving) {
                when (current) {
                    FlowStep.Amount -> amountStep(onExit) { step = FlowStep.Address(it) }

                    is FlowStep.Address -> addressStep(
                        current.amount,
                        { step = FlowStep.Amount },
                        { step = FlowStep.Amount },
                        { step = FlowStep.Review(current.amount, it) },
                    )

                    is FlowStep.Review -> ReviewStep(
                        flow = flow,
                        address = current.address,
                        currencyCode = current.amount.currencyCode,
                        leaving = leaving,
                        onBack = {
                            flow.close()
                            step = FlowStep.Address(current.amount)
                        },
                        onChangeAmount = {
                            flow.close()
                            step = FlowStep.Amount
                        },
                        onExit = onExit,
                    )
                }
            }
        }
    }
}

/**
 * True for the step that is on its way out of the [AnimatedContent]: still drawn, no longer live. A step reads it
 * to hand Back to the host, to stop listening and to ask for nothing; it turns false again if the step is brought
 * back while it still slides. [ReviewStep] takes the flag as a parameter; the steps that are slots read it here.
 */
internal val LocalStepLeaving = staticCompositionLocalOf { false }

private val FlowStep.depth: Int
    get() = when (this) {
        FlowStep.Amount -> 0
        is FlowStep.Address -> 1
        is FlowStep.Review -> 2
    }

/**
 * The app's own navigation motion: a step forward pushes in from the end, a step back mirrors it. With the
 * system's animation scale at zero the steps fade instead (F8, D2.10); the scale itself is never overridden.
 */
private fun stepTransition(forward: Boolean, reduceMotion: Boolean): ContentTransform = when {
    reduceMotion -> fadeIn(tween(300)) togetherWith fadeOut(tween(300))
    forward -> slideInHorizontally(initialOffsetX = { it }) togetherWith slideOutHorizontally(targetOffsetX = { -it })
    else -> slideInHorizontally(initialOffsetX = { -it }) togetherWith slideOutHorizontally(targetOffsetX = { it })
}

/** A surface on its way out takes no pointer input and is hidden from accessibility until it is gone. */
private fun Modifier.inertWhen(inert: Boolean): Modifier =
    if (!inert) this else this
        .clearAndSetSemantics { }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        }

@Composable
private fun AmountStep(onBack: () -> Unit, onNext: (WithdrawAmountResult) -> Unit) {
    val vm = hiltViewModel<WithdrawAmountViewModel>()
    val leaving = LocalStepLeaving.current
    val next by rememberUpdatedState(onNext)
    // A review asked for as the Amount leaves is dropped, not held: the collector is gone and the flow has no replay.
    LaunchedEffect(vm, leaving) {
        if (leaving) return@LaunchedEffect
        vm.review.collect { next(WithdrawAmountResult(it.amountMicros, it.currencyCode, vm.flatFeeMicros())) }
    }
    WithdrawAmountContent(controller = vm.controller, onBack = onBack, onNext = vm::onNext)
}

@Composable
internal fun AddressStep(
    amount: WithdrawAmountResult,
    onBack: () -> Unit,
    onChangeAmount: () -> Unit,
    onProceed: (WithdrawAddressResult) -> Unit,
    vm: WithdrawAddressViewModel = hiltViewModel(),
) {
    // R.12: Back, the system's and the predictive gesture's, goes to the amount like the top bar's arrow.
    // While the step slides out it holds no Back: a second one goes to whatever is behind the flow.
    val leaving = LocalStepLeaving.current
    BackHandler(enabled = !leaving, onBack = onBack)
    val state by vm.begin(amount).collectAsStateWithLifecycle()
    // F3: a copy made in another app is seen when this screen resumes or its window regains focus. Only the
    // clip's description is read here; the clip itself is read on the Paste tap.
    LifecycleResumeEffect(vm, leaving) {
        if (!leaving) vm.refreshClipboard()
        onPauseOrDispose { }
    }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(vm, windowInfo.isWindowFocused, leaving) {
        if (!leaving && windowInfo.isWindowFocused) vm.refreshClipboard()
    }
    // Events are collected only while the step is live. One that arrives as it leaves is dropped, not held: the
    // flows have no replay, so nothing is delivered when the step is brought back.
    val proceed by rememberUpdatedState(onProceed)
    val changeAmount by rememberUpdatedState(onChangeAmount)
    LaunchedEffect(vm, leaving) {
        if (leaving) return@LaunchedEffect
        vm.proceed.collect { proceed(it) }
    }
    LaunchedEffect(vm, leaving) {
        if (leaving) return@LaunchedEffect
        vm.changeAmount.collect { changeAmount() }
    }
    WithdrawAddressContent(
        state = state,
        textField = vm.textField,
        onTextChanged = vm::onTextChanged,
        onFocusChanged = vm::onFocusChanged,
        onPaste = vm::onPaste,
        onClear = vm::onClear,
        onRetry = vm::onRetry,
        onNext = vm::onNext,
        onNoWallet = vm::showNoWalletTray,
        onBack = onBack,
    )
}

/**
 * The Review, and the frame it leaves behind. Back and Change amount close the session at once, so the live
 * opening is already Idle while this step slides out; what is drawn then is the Ready it last showed, held for
 * [leaving]'s span only (no timer, so a zero animation scale still cuts). The held frame is inert: it collects
 * nothing, holds no Back and asks for nothing. A step brought back while it is still leaving is the same slot
 * made live again, so it asks for its session again and drops what it held.
 */
@Composable
private fun ReviewStep(
    flow: WithdrawFlowViewModel,
    address: WithdrawAddressResult,
    currencyCode: String,
    leaving: Boolean,
    onBack: () -> Unit,
    onChangeAmount: () -> Unit,
    onExit: () -> Unit,
) {
    val resources = LocalContext.current.resources
    LaunchedEffect(address, currencyCode, leaving) { if (!leaving) flow.open(address, currencyCode) }
    val live by flow.opening.collectAsStateWithLifecycle()
    val held = remember { HeldOpening() }
    if (!leaving) held.keep(live)
    val opening = if (leaving) held.ready ?: live else live
    // R.10: until the review is up there is no top bar, and Back still returns to the address. Once it is
    // up, the card owns Back (see ReadyStep) so a submit's escapes stay what they were.
    BackHandler(enabled = !leaving && live !is FlowOpening.Ready, onBack = onBack)
    when (val o = opening) {
        FlowOpening.Idle, FlowOpening.Loading -> Box(modifier = Modifier.fillMaxSize())
        FlowOpening.Unavailable -> {
            Box(modifier = Modifier.fillMaxSize())
            LaunchedEffect(Unit) {
                BottomBarManager.showError(
                    title = resources.getString(WithdrawalR.string.withdrawV2_submit_rate_title),
                    message = resources.getString(WithdrawalR.string.withdrawV2_submit_rate_body),
                    actions = listOf(
                        BottomBarAction(
                            text = resources.getString(WithdrawalR.string.withdrawV2_submit_tryAgain),
                            onClick = { flow.open(address, currencyCode) },
                        ),
                    ),
                    showCancel = true,
                    onDismiss = { fromAction -> if (!fromAction) onBack() },
                )
            }
        }

        is FlowOpening.Ready -> ReadyStep(
            flow = flow,
            session = o.session,
            address = address,
            leaving = leaving,
            onBack = onBack,
            onChangeAmount = onChangeAmount,
            onExit = onExit,
        )
    }
}

/** The Ready a leaving [ReviewStep] keeps drawing; plain state, as it is only read when the step starts leaving. */
private class HeldOpening {
    var ready: FlowOpening.Ready? = null
        private set

    /** Idle is what a close leaves behind, so it keeps what was shown; a new request for the session drops it. */
    fun keep(live: FlowOpening) {
        when (live) {
            is FlowOpening.Ready -> ready = live
            FlowOpening.Loading, FlowOpening.Unavailable -> ready = null
            FlowOpening.Idle -> Unit
        }
    }
}

@Composable
private fun ReadyStep(
    flow: WithdrawFlowViewModel,
    session: WithdrawSession,
    address: WithdrawAddressResult,
    leaving: Boolean,
    onBack: () -> Unit,
    onChangeAmount: () -> Unit,
    onExit: () -> Unit,
) {
    val resources = LocalContext.current.resources
    val haptics = LocalHapticFeedback.current
    val state by session.review.state.collectAsStateWithLifecycle()
    val submit by session.submit.state.collectAsStateWithLifecycle()
    var showBreakdown by remember(session) { mutableStateOf(false) }

    // A leaving frame has let go of its session already: it neither listens to it nor reports its lifecycle.
    LaunchedEffect(session, leaving) {
        if (leaving) return@LaunchedEffect
        session.submit.effects.collect { effect ->
            when (effect) {
                SubmitEffect.Exit -> onExit()
                SubmitEffect.ChangeAmount -> onChangeAmount()
                SubmitEffect.SuccessHaptic -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            }
        }
    }

    LifecycleStartEffect(session, leaving) {
        if (!leaving) session.submit.onForeground()
        onStopOrDispose { if (!leaving) session.submit.onBackground() }
    }

    // A leaving review no longer owns the send: a tray raised now would land on the step that replaced it.
    if (!leaving) {
        SubmitTrays(
            resources = resources,
            submit = session.submit,
            state = submit,
            amountMicros = state.amountMicros,
            flatFeeMicros = state.flatFeeMicros,
            currencyCode = state.currency.name,
        )
    }

    val receipt = submit.receipt
    // R.10: an idle card goes back to the address. A request in hand has its own back (locked, or 4.2's Done)
    // in WithdrawReviewContent, and the Breakdown below closes first. Handlers added later win.
    BackHandler(enabled = !leaving && !submit.holdsQuote && !showBreakdown, onBack = onBack)
    BackHandler(enabled = !leaving && showBreakdown && receipt == null) { showBreakdown = false }
    val surface = when {
        receipt != null -> ReadySurface.Receipt
        showBreakdown -> ReadySurface.Breakdown
        else -> ReadySurface.Review
    }
    val reduceMotion = rememberAnimationScale().value == 0f
    AnimatedContent(
        targetState = surface,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            if (targetState == ReadySurface.Receipt || initialState == ReadySurface.Receipt) {
                // 4.4: the receipt cross-fades in whatever the animation scale is (D2.10).
                fadeIn(tween(300)) togetherWith fadeOut(tween(300))
            } else {
                stepTransition(forward = targetState == ReadySurface.Breakdown, reduceMotion = reduceMotion)
            }
        },
        label = "withdraw-ready-surface",
    ) { shown ->
        val outgoing = transition.targetState == EnterExitState.PostExit
        when (shown) {
            ReadySurface.Receipt -> Box(
                Modifier
                    .testTag(RECEIPT_SURFACE_TAG)
                    .fillMaxSize()
                    .background(CodeTheme.colors.backgroundMain)
                    .inertWhen(outgoing),
            ) {
                receipt?.let {
                    LaunchedEffect(it) { session.submit.onPresented() }
                    WithdrawReceiptContent(receipt = it, onDone = session.submit::onExit)
                }
            }

            ReadySurface.Breakdown -> Box(
                Modifier
                    .testTag(BREAKDOWN_SURFACE_TAG)
                    .fillMaxSize()
                    .background(CodeTheme.colors.backgroundMain)
                    .inertWhen(outgoing),
            ) {
                val dollars = stringResource(WithdrawalR.string.withdrawV2_breakdown_dollars)
                WithdrawBreakdownContent(
                    rows = WithdrawBreakdown.rows(state.legs, tokenImageOf = flow::imageOf) { flow.nameOf(it, dollars) },
                    // The figure the Review above shows as its Amount, not a sum of the rows.
                    totalMicros = state.amountMicros,
                    currencyCode = state.currency,
                    onBack = { showBreakdown = false },
                )
            }

            ReadySurface.Review -> Box(
                Modifier
                    .testTag(REVIEW_SURFACE_TAG)
                    .fillMaxSize()
                    .background(CodeTheme.colors.backgroundMain)
                    .inertWhen(outgoing),
            ) {
                WithdrawReviewContent(
                    state = state,
                    onConfirm = { generation -> session.review.onConfirm(generation) },
                    onAccept = session.review::onAccept,
                    onShowBreakdown = { showBreakdown = true },
                    onShowFeesInfo = { showConversionFeesTray(resources, state.conversionRateBps) },
                    onBack = onBack,
                    onLeave = session.submit::onExit,
                    submit = submit,
                    backEnabled = !leaving,
                )
            }
        }
    }
}

private enum class ReadySurface { Review, Breakdown, Receipt }

/**
 * The trays over the review (4.2, 4.3a-d, 2.10). A tray's action closes it, so Check Status that finds nothing
 * new is shown again by the model moving [SubmitState.trayEpoch].
 */
@Composable
internal fun SubmitTrays(
    resources: Resources,
    submit: WithdrawSubmitModel,
    state: SubmitState,
    amountMicros: Long,
    flatFeeMicros: Long,
    currencyCode: String,
) {
    val tray = state.tray
    LaunchedEffect(tray, state.trayEpoch, state.doneOnly) {
        if (tray == null) return@LaunchedEffect
        fun text(id: Int) = resources.getString(id)
        fun action(id: Int, onClick: () -> Unit, tag: String? = null) =
            BottomBarAction(text = text(id), testTag = tag, onClick = onClick)
        // The tray is up: the record of this outcome can be marked seen.
        if (tray != SubmitTray.StillProcessing) submit.onPresented()
        when (tray) {
            SubmitTray.StillProcessing -> {
                // The first action is the primary, on the right.
                val message = BottomBarManager.BottomBarMessage(
                    type = BottomBarManager.BottomBarMessageType.DEFAULT,
                    title = text(WithdrawalR.string.withdrawV2_submit_processing_title),
                    subtitle = text(WithdrawalR.string.withdrawV2_submit_processing_body),
                    actions = listOf(
                        action(WithdrawalR.string.withdrawV2_submit_processing_check, submit::onCheckStatus, "withdraw-processing-check"),
                        action(WithdrawalR.string.withdrawV2_submit_processing_done, submit::onExit, "withdraw-processing-done"),
                    ),
                    showCancel = false,
                    showClose = true,
                    onClose = { if (it.index == -1) submit.onExit() },
                )
                BottomBarManager.showMessage(message)
                // The withdrawal can end while the tray is up: it goes down with no tap, for the end to show.
                try {
                    awaitCancellation()
                } finally {
                    BottomBarManager.setMessageShown(message.id)
                }
            }

            SubmitTray.RateUnavailable -> BottomBarManager.showError(
                title = text(WithdrawalR.string.withdrawV2_submit_rate_title),
                message = text(WithdrawalR.string.withdrawV2_submit_rate_body),
                actions = listOf(action(WithdrawalR.string.withdrawV2_submit_tryAgain, submit::onTryAgain)),
                showCancel = true,
                onDismiss = { fromAction -> if (!fromAction) submit.onCancel() },
            )

            SubmitTray.BalanceChanged -> BottomBarManager.showError(
                title = text(WithdrawalR.string.withdrawV2_submit_balance_title),
                message = text(WithdrawalR.string.withdrawV2_submit_balance_body),
                actions = listOf(action(WithdrawalR.string.withdrawV2_submit_changeAmount, submit::onChangeAmount)),
                showCancel = true,
                onDismiss = { fromAction -> if (!fromAction) submit.onExit() },
            )

            SubmitTray.SendFailed -> BottomBarManager.showError(
                title = text(WithdrawalR.string.withdrawV2_submit_failed_title),
                message = text(WithdrawalR.string.withdrawV2_submit_failed_body),
                actions = listOf(
                    action(WithdrawalR.string.withdrawV2_submit_tryAgain, submit::onTryAgain),
                    action(WithdrawalR.string.withdrawV2_submit_done, submit::onExit),
                ),
                onDismiss = { fromAction -> if (!fromAction) submit.onExit() },
            )

            SubmitTray.PartialConversion -> BottomBarManager.showError(
                title = text(WithdrawalR.string.withdrawV2_submit_partial_title),
                message = text(WithdrawalR.string.withdrawV2_submit_partial_body),
                actions = listOf(
                    action(WithdrawalR.string.withdrawV2_submit_partial_review, submit::onTryAgain),
                    action(WithdrawalR.string.withdrawV2_submit_done, submit::onExit),
                ),
                onDismiss = { fromAction -> if (!fromAction) submit.onExit() },
            )

            // OK, and any other way out, returns to the held review. Nothing is submitted again.
            SubmitTray.OtherTransactionPending -> BottomBarManager.showError(
                title = text(WithdrawalR.string.withdrawV2_pending_title),
                message = text(WithdrawalR.string.withdrawV2_pending_body),
                actions = listOf(BottomBarAction.Ok),
                showCancel = false,
                onDismiss = { submit.onCancel() },
            )

            SubmitTray.FeeExceedsAmount -> {
                val fee = WithdrawReviewCopy.money(
                    state.flatFeeMicros ?: flatFeeMicros,
                    com.getcode.opencode.model.financial.CurrencyCode.tryValueOf(currencyCode) ?: return@LaunchedEffect,
                )
                val amount = WithdrawReviewCopy.money(
                    amountMicros,
                    com.getcode.opencode.model.financial.CurrencyCode.tryValueOf(currencyCode) ?: return@LaunchedEffect,
                )
                BottomBarManager.showInfo(
                    title = text(WithdrawalR.string.withdrawV2_tray_larger_title),
                    message = resources.getString(WithdrawalR.string.withdrawV2_tray_larger_body, fee, amount),
                    actions = if (state.doneOnly) {
                        listOf(action(WithdrawalR.string.withdrawV2_submit_done, submit::onExit))
                    } else {
                        listOf(action(WithdrawalR.string.withdrawV2_tray_larger_change, submit::onChangeAmount))
                    },
                    showCancel = !state.doneOnly,
                    onDismiss = {
                        if (it.index == -1) {
                            if (state.doneOnly) submit.onExit() else submit.onCancel()
                        }
                    },
                )
            }
        }
    }
}

/** 4.4: the withdrawal went out. Nothing on it can be swiped, and back leaves for Money. */
@Composable
internal fun WithdrawReceiptContent(receipt: WithdrawalReceipt, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    val fullAddress = receipt.destinationOwner.base58()
    val shortAddress = if (fullAddress.length > 9) fullAddress.take(5) + "…" + fullAddress.takeLast(4) else fullAddress
    val sentTo = stringResource(WithdrawalR.string.withdrawV2_receipt_sentTo, shortAddress)
    val sentToFull = stringResource(WithdrawalR.string.withdrawV2_receipt_sentTo, fullAddress)
    val amount = stringResource(
        WithdrawalR.string.withdrawV2_receipt_amount,
        WithdrawReviewCopy.usdc(receipt.netUsdcCents),
    )
    CodeScaffold(
        bottomBar = {
            FlipcashButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .bottomEdgePadding()
                    .padding(horizontal = CodeTheme.dimens.inset)
                    .testTag("withdraw-receipt-done"),
                text = stringResource(WithdrawalR.string.withdrawV2_receipt_done),
                onClick = onDone,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = CodeTheme.dimens.inset),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                modifier = Modifier.testTag("withdraw-receipt-title").semantics { heading() },
                text = stringResource(WithdrawalR.string.withdrawV2_receipt_title),
                style = CodeTheme.typography.displaySmall,
                color = CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
            )
            // One line that shrinks to half the display size, like the iOS receipt (minimumScaleFactor 0.5).
            val amountStyle = CodeTheme.typography.displayMedium
            var amountSize by remember(amount, amountStyle) { mutableStateOf(amountStyle.fontSize) }
            Text(
                modifier = Modifier
                    .testTag("withdraw-receipt-amount")
                    .padding(top = CodeTheme.dimens.grid.x3)
                    .fillMaxWidth()
                    .constrain(
                        mode = ConstraintMode.AutoSize(minimum = amountStyle.copy(fontSize = amountStyle.fontSize * 0.5f)),
                        text = amount,
                        style = amountStyle,
                    ) { amountSize = it },
                text = amount,
                maxLines = 1,
                softWrap = false,
                style = amountStyle.copy(fontSize = amountSize),
                color = CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
            )
            Text(
                modifier = Modifier
                    .testTag("withdraw-receipt-destination")
                    .padding(top = CodeTheme.dimens.grid.x3)
                    .semantics { contentDescription = sentToFull },
                text = sentTo,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}
