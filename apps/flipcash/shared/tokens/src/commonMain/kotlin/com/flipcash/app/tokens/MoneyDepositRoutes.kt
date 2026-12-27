package com.flipcash.app.tokens

import com.flipcash.app.core.AppRoute
import com.flipcash.app.funding.PurchaseMethodController
import com.getcode.opencode.model.financial.Rate
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull

/** Add Money from Money itself or from the withdrawal fee tray. */
fun Flow<Rate>.moneyDepositRoutes(
    purchaseMethodController: PurchaseMethodController,
    popToRoot: Boolean,
    onOpen: () -> Unit,
): Flow<AppRoute> = this
    // Only the wait on the flags is replaceable: a second tap while it runs takes over, so
    // one route opens. Everything after it runs to completion, so a tap while the deposit
    // options are open doesn't cancel them.
    .mapLatest { rate -> rate to purchaseMethodController.awaitCoinbaseOnRampOn() }
    .mapNotNull { (rate, onRampOn) ->
        onOpen()
        if (onRampOn) {
            // Where the Coinbase onramp is offered, Add Money keeps the deposit options.
            purchaseMethodController.presentDepositOptions(popToRoot = popToRoot)
        } else {
            // No onramp: Deposit USDC directly. A rate that can't be written as a fraction
            // opens it in USD at 1:1 rather than the picker.
            AppRoute.Transfers.DepositUsdc(rate.toMoneyPurpose())
        }
    }

/**
 * How long Add Money waits for the onramp eligibility to settle before routing as if it were off.
 * Same bound as the messenger's `StartChattingPayer`, which sits in a module this one can't depend on.
 */
private val ONRAMP_SETTLE_TIMEOUT = 5.seconds

/**
 * Whether the Coinbase onramp is on, once the user flags have loaded. [PurchaseMethodState.coinbaseOnRampAvailable]
 * is false until then, so reading it straight away would send a user whose onramp is on to Deposit USDC.
 * An answer that never arrives routes as off, and is traced.
 */
private suspend fun PurchaseMethodController.awaitCoinbaseOnRampOn(): Boolean {
    val settled = withTimeoutOrNull(ONRAMP_SETTLE_TIMEOUT) {
        state.first { it.coinbaseOnRampSettled }
    }
    if (settled == null) {
        trace(
            tag = "OnRamp",
            message = "Onramp eligibility did not settle within $ONRAMP_SETTLE_TIMEOUT; routing as off",
            type = TraceType.Error,
        )
        return false
    }
    return !settled.coinbaseOnRampOff && settled.coinbaseOnRampAvailable
}
