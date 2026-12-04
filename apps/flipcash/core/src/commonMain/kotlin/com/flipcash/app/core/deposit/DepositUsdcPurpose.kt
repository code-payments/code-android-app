package com.flipcash.app.core.deposit

import com.getcode.libs.parcelable.Parcelable
import com.getcode.libs.parcelable.Parcelize
import kotlinx.serialization.Serializable

/**
 * What a Deposit USDC screen is for. It sets the card, the way back and the currency the "You
 * deposited" bill restates the deposit in.
 *
 * Primitives only: `core` can't see the token module, so the suggestion's figures travel as numbers
 * and the rate as the exact fraction `Rational.toString` writes ("13712/10000" reduced). The card,
 * the armed rate and the bill all read the same snapshot, so they agree after the screen opens.
 */
@Serializable
sealed interface DepositUsdcPurpose : Parcelable {

    /** The currency the bill restates the deposit in. */
    val currencyCode: String

    /** Request currency units per 1 USD, as `numerator/denominator`. */
    val rate: String

    /**
     * Paying a request the balances can't cover: the card shows the suggested deposit and the way
     * back returns to the request. The figures are a `UsdcDepositSuggestion`'s.
     */
    @Parcelize
    @Serializable
    data class Request(
        override val currencyCode: String,
        override val rate: String,
        val haveMinor: Long,
        val addMinor: Long,
        val conversionFeesMinor: Long,
        val priceBufferMicros: Long,
        val usdcMicros: Long,
        val sellsCommunityCurrency: Boolean,
        val fxBufferApplied: Boolean,
    ) : DepositUsdcPurpose

    /** Adding money from the Money tab: no card, and the way back returns to Money. */
    @Parcelize
    @Serializable
    data class Money(
        override val currencyCode: String,
        override val rate: String,
    ) : DepositUsdcPurpose
}
