package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.WithdrawEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Recheck eligibility when an attempt starts or settles, even if the balances have not changed. */
internal fun observeWithdrawEntry(
    funding: WithdrawalFunding,
    withdrawals: WithdrawSubmission,
): Flow<WithdrawEntry> = combine(
    funding.observe(),
    funding.observeEligibleHoldings(),
    withdrawals.unresolved,
) { inputs, held, unresolved ->
    if (unresolved != null) WithdrawEntry.Processing
    else withdrawEntryOf(inputs, held)
}.distinctUntilChanged()

/**
 * What Withdraw does on Money at [inputs] (1.1a, 1.1b).
 *
 * With no [inputs], no rate or fee to price with, [held] decides: nothing that a withdrawal may use is
 * held, so there is nothing to withdraw, which needs no rate. Anything else opens, and the flow says what is
 * wrong. So it does with a balance that could not be priced, since the shortfall may be that balance's.
 */
internal fun withdrawEntryOf(
    inputs: WithdrawalFundingInputs?,
    held: EligibleHoldings = EligibleHoldings.Unknown,
): WithdrawEntry {
    if (inputs == null) {
        return if (held == EligibleHoldings.None) WithdrawEntry.NothingToWithdraw else WithdrawEntry.Open
    }
    val state = inputs.moneyState()
    if (state != WithdrawalMoneyState.Spendable && inputs.unpriced.isNotEmpty()) return WithdrawEntry.Open
    return when (state) {
        WithdrawalMoneyState.Spendable -> WithdrawEntry.Open
        WithdrawalMoneyState.Zero -> WithdrawEntry.NothingToWithdraw
        WithdrawalMoneyState.AtOrBelowFee ->
            WithdrawEntry.BelowFee(WithdrawalMoneyText.money(inputs.flatFeeMicros, inputs.currency))
    }
}
