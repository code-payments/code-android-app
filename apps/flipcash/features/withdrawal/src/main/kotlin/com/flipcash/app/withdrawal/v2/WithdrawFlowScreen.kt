package com.flipcash.app.withdrawal.v2

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    when (val current = step) {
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

@Composable
private fun AmountStep(onBack: () -> Unit, onNext: (WithdrawAmountResult) -> Unit) {
    val vm = hiltViewModel<WithdrawAmountViewModel>()
    LaunchedEffect(vm) {
        vm.review.collect { onNext(WithdrawAmountResult(it.amountMicros, it.currencyCode, vm.flatFeeMicros())) }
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
    BackHandler(onBack = onBack)
    val state by vm.begin(amount).collectAsStateWithLifecycle()
    // F3: a copy made in another app is seen when this screen resumes or its window regains focus. Only the
    // clip's description is read here; the clip itself is read on the Paste tap.
    LifecycleResumeEffect(vm) {
        vm.refreshClipboard()
        onPauseOrDispose { }
    }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(vm, windowInfo.isWindowFocused) { if (windowInfo.isWindowFocused) vm.refreshClipboard() }
    LaunchedEffect(vm) { vm.proceed.collect(onProceed) }
    LaunchedEffect(vm) { vm.changeAmount.collect { onChangeAmount() } }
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

@Composable
private fun ReviewStep(
    flow: WithdrawFlowViewModel,
    address: WithdrawAddressResult,
    currencyCode: String,
    onBack: () -> Unit,
    onChangeAmount: () -> Unit,
    onExit: () -> Unit,
) {
    val resources = LocalContext.current.resources
    LaunchedEffect(address, currencyCode) { flow.open(address, currencyCode) }
    val opening by flow.opening.collectAsStateWithLifecycle()
    // R.10: until the review is up there is no top bar, and Back still returns to the address. Once it is
    // up, the card owns Back (see ReadyStep) so a submit's escapes stay what they were.
    BackHandler(enabled = opening !is FlowOpening.Ready, onBack = onBack)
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
            onBack = onBack,
            onChangeAmount = onChangeAmount,
            onExit = onExit,
        )
    }
}

@Composable
private fun ReadyStep(
    flow: WithdrawFlowViewModel,
    session: WithdrawSession,
    address: WithdrawAddressResult,
    onBack: () -> Unit,
    onChangeAmount: () -> Unit,
    onExit: () -> Unit,
) {
    val resources = LocalContext.current.resources
    val haptics = LocalHapticFeedback.current
    val state by session.review.state.collectAsStateWithLifecycle()
    val submit by session.submit.state.collectAsStateWithLifecycle()
    var showBreakdown by remember(session) { mutableStateOf(false) }

    LaunchedEffect(session) {
        session.submit.effects.collect { effect ->
            when (effect) {
                SubmitEffect.Exit -> onExit()
                SubmitEffect.ChangeAmount -> onChangeAmount()
                SubmitEffect.SuccessHaptic -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            }
        }
    }

    LifecycleStartEffect(session) {
        session.submit.onForeground()
        onStopOrDispose { session.submit.onBackground() }
    }

    SubmitTrays(
        resources = resources,
        submit = session.submit,
        state = submit,
        amountMicros = state.amountMicros,
        flatFeeMicros = state.flatFeeMicros,
        currencyCode = state.currency.name,
    )

    val receipt = submit.receipt
    if (receipt != null) {
        LaunchedEffect(receipt) { session.submit.onPresented() }
        WithdrawReceiptContent(receipt = receipt, onDone = session.submit::onExit)
        return
    }

    // R.10: an idle card goes back to the address. A request in hand has its own back (locked, or 4.2's Done)
    // in WithdrawReviewContent, and the Breakdown below closes first. Handlers added later win.
    BackHandler(enabled = !submit.holdsQuote && !showBreakdown, onBack = onBack)
    BackHandler(enabled = showBreakdown) { showBreakdown = false }
    if (showBreakdown) {
        val dollars = stringResource(WithdrawalR.string.withdrawV2_breakdown_dollars)
        WithdrawBreakdownContent(
            rows = WithdrawBreakdown.rows(state.legs) { flow.nameOf(it, dollars) },
            currencyCode = state.currency,
            onBack = { showBreakdown = false },
        )
        return
    }
    WithdrawReviewContent(
        state = state,
        onConfirm = { generation -> session.review.onConfirm(generation) },
        onAccept = session.review::onAccept,
        onShowBreakdown = { showBreakdown = true },
        onShowFeesInfo = { showConversionFeesTray(resources, state.conversionRateBps) },
        onBack = onBack,
        onLeave = session.submit::onExit,
        submit = submit,
    )
}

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
