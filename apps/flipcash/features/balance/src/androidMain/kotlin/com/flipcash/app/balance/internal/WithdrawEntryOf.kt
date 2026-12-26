package com.flipcash.app.balance.internal

import com.flipcash.shared.payments.withdrawal.EligibleHoldings
import com.flipcash.shared.payments.withdrawal.WithdrawalAvailability
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalMoneyState
import com.flipcash.shared.payments.withdrawal.WithdrawalMoneyText
import com.flipcash.shared.payments.withdrawal.moneyState

/**
 * What Withdraw does on Money at [inputs] (1.1a, 1.1b). [availability] narrows the balances first, so while
 * mixed withdrawals are paused only Dollars decide whether there is nothing to withdraw or only a fee's worth.
 *
 * With no [inputs], no rate or fee to price with, [held] decides: nothing that a withdrawal may use is
 * held, so there is nothing to withdraw, which needs no rate. Anything else opens, and the flow says what is
 * wrong. So it does with a balance that could not be priced, since the shortfall may be that balance's.
 */
internal fun withdrawEntryOf(
    inputs: WithdrawalFundingInputs?,
    availability: WithdrawalAvailability,
    held: EligibleHoldings = EligibleHoldings.Unknown,
): WithdrawEntry {
    if (inputs == null) {
        return if (held == EligibleHoldings.None) WithdrawEntry.NothingToWithdraw else WithdrawEntry.Open
    }
    val spendable = inputs.spendable(availability)
    val state = inputs.moneyState(availability)
    if (state != WithdrawalMoneyState.Spendable && spendable.unpriced.isNotEmpty()) return WithdrawEntry.Open
    return when (state) {
        WithdrawalMoneyState.Spendable -> WithdrawEntry.Open
        WithdrawalMoneyState.Zero -> WithdrawEntry.NothingToWithdraw
        WithdrawalMoneyState.AtOrBelowFee ->
            WithdrawEntry.BelowFee(WithdrawalMoneyText.money(inputs.flatFeeMicros, inputs.currency))
    }
}
