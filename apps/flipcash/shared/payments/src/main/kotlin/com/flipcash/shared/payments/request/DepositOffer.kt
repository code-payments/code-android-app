package com.flipcash.shared.payments.request

import com.flipcash.app.core.deposit.DepositUsdcPurpose

/**
 * What a USDC deposit can do for a request the payer is short on, as the payment method sheet reads it.
 */
sealed interface DepositOffer {

    /** The balances already pay the request: no deposit is needed. */
    data object Covered : DepositOffer

    /** The balances fall short; [purpose] is the Deposit USDC route's payload that closes the gap. */
    data class Suggested(val purpose: DepositUsdcPurpose.Request) : DepositOffer

    /**
     * No suggestion can be made: the app holds no usable rate for the request's currency, or an amount
     * or balance is out of range. The payer still owes the request, so this is not [Covered].
     *
     * [purpose] is what the Deposit USDC screen opens with anyway: no amount card, and the bill in the
     * request's currency at the rate the app holds, else in USD at 1:1.
     */
    data class Unavailable(val purpose: DepositUsdcPurpose.Unpriced) : DepositOffer
}
