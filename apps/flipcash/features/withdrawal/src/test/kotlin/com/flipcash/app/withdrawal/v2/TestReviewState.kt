package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.model.financial.CurrencyCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow

/** A mixed review (Dollars plus one token), ready to swipe: the card whose "Withdrawal amount" row opens the Breakdown. */
internal fun readyReviewState(): ReviewState {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val model = WithdrawReviewModel(
        scope = scope,
        address = "ADDRESS",
        amountMicros = 6_000_000,
        initial = WithdrawalFundingInputs(
            currency = CurrencyCode.USD,
            minorDigits = 2,
            flatFeeMicros = 250_000,
            balances = listOf(dollars(4_000_000), token("tok-a", 10_000_000)),
            usdRate = AT_PAR,
        ),
        funding = MutableSharedFlow(),
    )
    return model.state.value.also { scope.cancel() }
}
