package com.flipcash.shared.payments.request

import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.tokens.CollectionFundingPlan
import com.flipcash.app.tokens.FundingBalance
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.UsdcDepositQuote
import com.flipcash.app.tokens.UsdcDepositUnavailable
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.tokens.planCollectionFunding
import com.flipcash.app.tokens.suggestUsdcDeposit
import com.flipcash.app.tokens.toPurpose
import com.flipcash.app.tokens.unpricedPurpose
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.sellFeeBpsOrHouseRate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject

/**
 * Picks which of [balances] a deposit quote for [amount] paid in [paying] leaves out.
 * [CollectionFunder] passes the sources funding excluded for that amount and currency.
 */
typealias LeaveOut = (amount: Fiat, paying: Mint, balances: List<FundingBalance>) -> List<FundingBalance>

/**
 * What a collection's plan is made from besides the amount and the paying currency: the balances
 * funding can move and the minimum top-up, both in the request's currency. The Pay tray's funding
 * line and currency menu read these, so "Uses all your", ", the minimum" and each row's cost agree
 * with the plan. Mirrors iOS `PaymentRequestPayFunding`'s inputs.
 */
data class CollectionFundingInputs(
    val balances: List<FundingBalance>,
    val minimumTopUpMicros: Long,
)

/**
 * Turns the wallet into the funding planner's input and runs it. The pay sheet's gate, its fee
 * line and [CollectionFunder] all plan through here, so what the sheet promises is what funding
 * converts.
 *
 * Planner ids are mint addresses in base58.
 */
class CollectionFundingPlanner @Inject constructor(
    private val tokenCoordinator: TokenCoordinator,
    private val exchange: Exchange,
) {

    /**
     * Plans paying [amount] in [paying] from the balances as they stand, or null when it can't be
     * planned: no rate for the request's currency, a rate that isn't usable, or a balance that
     * can't be valued at it. A wallet that can't be valued is not an empty wallet, so no plan is
     * made rather than one that reads "short by the whole request" and orders a top-up. As on iOS
     * (`fundingInputs`, `fundingPlan`), where the plan is nil.
     */
    fun plan(amount: Fiat, paying: Mint): CollectionFundingPlan? {
        val rate = exchange.rateFor(amount.currencyCode) ?: return null
        val balances = balancesOrNull(rate, paying) ?: return null
        return plan(amount, paying, balances, rate)
    }

    /**
     * The inputs [plan] plans [amount] in [paying] from; null when [plan] would be. Reads the wallet
     * and moves nothing. [CollectionFunder]'s sheet plan also leaves out the sources a failed
     * funding attempt excluded; these don't.
     */
    fun inputs(amount: Fiat, paying: Mint): CollectionFundingInputs? {
        val rate = exchange.rateFor(amount.currencyCode) ?: return null
        val balances = balancesOrNull(rate, paying) ?: return null
        val minimum = minTopUpMicros(rate, amount.currencyCode.fractionDigits) ?: return null
        return CollectionFundingInputs(balances, minimum)
    }

    /** As [plan], over [balances] already valued at [rate]; null when [rate] isn't usable. */
    fun plan(amount: Fiat, paying: Mint, balances: List<FundingBalance>, rate: Rate): CollectionFundingPlan? {
        val minTopUp = minTopUpMicros(rate, amount.currencyCode.fractionDigits) ?: return null
        return planCollectionFunding(
            amountMicros = amount.quarks,
            minorDigits = amount.currencyCode.fractionDigits,
            minTopUpMicros = minTopUp,
            dollarsId = Mint.usdf.base58(),
            // The caller has already chosen: the pick in this sheet, else the last paid currency,
            // else Dollars.
            selected = paying.base58(),
            lastPaid = null,
            balances = balances,
        )
    }

    /**
     * The USDC deposit that lets the balances as they stand pay [amount] in [paying], as the route
     * payload the Deposit USDC screen opens with; null when they already cover it, there is no rate
     * for the request's currency, or the amount can't be suggested for.
     *
     * Built from the same [balances] as [plan] and with no minimum top-up. The rate is the exact
     * fraction the card, the armed wait and the bill all use: 1/1 for USD, else the request
     * currency's per US dollar. [leaveOut] picks balances to leave out of those, as [depositOffer]'s.
     */
    fun depositSuggestion(
        amount: Fiat,
        paying: Mint,
        leaveOut: LeaveOut = { _, _, _ -> emptyList() },
    ): DepositUsdcPurpose.Request? =
        (depositOffer(amount, paying, leaveOut) as? DepositOffer.Suggested)?.purpose

    /**
     * What the payment method sheet offers for [amount] paid in [paying]: a [DepositOffer.Suggested]
     * deposit, [DepositOffer.Covered] when the balances already pay it, or [DepositOffer.Unavailable]
     * when no suggestion can be made (no usable rate, an amount or balance out of range). Unavailable
     * is not covered: the payer still owes the request. Whatever the reason, the screen opens with no
     * amount card and the arrival bill restates at USD 1:1, as on iOS (`depositOffer(for:)`): a rate
     * that could not price the request is not trusted to restate the deposit either.
     *
     * [leaveOut] picks balances to leave out of [balancesOrNull]'s before quoting: [CollectionFunder]
     * passes the sources funding excluded, so an offer made after funding found the payment short
     * asks for what they were to cover.
     */
    fun depositOffer(
        amount: Fiat,
        paying: Mint,
        leaveOut: LeaveOut = { _, _, _ -> emptyList() },
    ): DepositOffer {
        val quote = depositQuote(amount, paying, leaveOut)
            ?: return DepositOffer.Unavailable(unpricedPurpose(currency = null, usdRate = null))
        return when (val result = quote.quote) {
            is UsdcDepositQuote.Covered -> DepositOffer.Covered
            is UsdcDepositQuote.Unavailable -> DepositOffer.Unavailable(
                unpricedPurpose(currency = null, usdRate = null),
            )
            is UsdcDepositQuote.Suggested -> DepositOffer.Suggested(
                result.suggestion.toPurpose(
                    currency = amount.currencyCode,
                    usdRate = quote.usdRate,
                    requestMicros = amount.quarks,
                    payingMint = paying.base58(),
                ),
            )
        }
    }

    /**
     * [request] made again at the app's rate as it stands now, for the moment the deposit address is
     * copied: the card and the rate the wait is armed with then come from one new snapshot.
     *
     * This re-reads [Exchange.rateFor], the rate the app already holds in memory; it fetches nothing.
     * A new suggestion replaces [request]. A quote that no longer suggests one (balances now cover it,
     * or it can't be priced) leaves [request] whole, figures and rate together, as iOS keeps its held
     * quote (`refreshedDepositQuote(after:)`): the card and the rate the wait is armed with must come
     * from one snapshot, and the old figures at a new rate are neither. [request] also comes back as
     * it is when it can't be made again (no inputs recorded) or the app holds no usable rate for its
     * currency.
     *
     * [leaveOut] is as [depositOffer]'s, so the quote made at Copy leaves out what the offer did.
     */
    fun refreshed(
        request: DepositUsdcPurpose.Request,
        leaveOut: LeaveOut = { _, _, _ -> emptyList() },
    ): DepositUsdcPurpose.Request {
        val currency = CurrencyCode.tryValueOf(request.currencyCode) ?: return request
        if (request.payingMint.isEmpty()) return request
        val paying = runCatching { Mint(request.payingMint) }.getOrNull() ?: return request
        val amount = Fiat(quarks = request.requestMicros, currencyCode = currency)
        val quote = depositQuote(amount, paying, leaveOut) ?: return request
        val suggested = quote.quote as? UsdcDepositQuote.Suggested ?: return request
        return suggested.suggestion.toPurpose(
            currency = currency,
            usdRate = quote.usdRate,
            requestMicros = request.requestMicros,
            payingMint = request.payingMint,
        )
    }

    /**
     * The rate the app holds for [currency] as an exact fraction, for restating a landed deposit: 1/1
     * for USD, else [Exchange.rateFor] as [Rational.fromRate]. Null when the app holds none or it
     * isn't usable. This reads memory; it fetches nothing.
     */
    fun heldRate(currency: CurrencyCode): Rational? {
        if (currency == CurrencyCode.USD) return Rational.parse("1")
        val rate = exchange.rateFor(currency) ?: return null
        return Rational.fromRate(rate.fx)
    }

    /** A [UsdcDepositQuote] and the exact rate fraction it was made at. */
    internal class RatedQuote(val quote: UsdcDepositQuote, val usdRate: Rational)

    /**
     * The quote for [amount] paid in [paying] from the balances as they stand, with the rate fraction
     * it was made at; null with no rate for the request's currency or one that can't be a fraction.
     *
     * The rate is the shortest decimal of the wire double, reduced ([Rational.fromBits]): 1/1 for USD.
     * Balances are floored from whole USD micros at that same fraction, so the quote never rests on
     * more than the wallet holds. Those [leaveOut] picks are left out.
     */
    internal fun depositQuote(
        amount: Fiat,
        paying: Mint,
        leaveOut: LeaveOut = { _, _, _ -> emptyList() },
    ): RatedQuote? {
        val currency = amount.currencyCode
        val rate = exchange.rateFor(currency) ?: return null
        val isUsd = currency == CurrencyCode.USD
        val usdRate = (if (isUsd) Rational.parse("1") else Rational.fromRate(rate.fx)) ?: return null
        val transferable = balancesOrNull(rate, paying)
            ?: return RatedQuote(UsdcDepositQuote.Unavailable(UsdcDepositUnavailable.Range), usdRate)
        val balances = transferable - leaveOut(amount, paying, transferable).toSet()
        val quote = suggestUsdcDeposit(
            amountMicros = amount.quarks,
            minorDigits = currency.fractionDigits,
            isUsd = isUsd,
            usdRate = usdRate,
            selected = paying.base58(),
            lastPaid = null,
            dollarsId = Mint.usdf.base58(),
            balances = balances,
        )
        return RatedQuote(quote, usdRate)
    }

    /**
     * The balances funding can move, valued in [rate]'s currency. Empty when the wallet can't be
     * valued; [balancesOrNull] says which.
     */
    fun balances(rate: Rate, paying: Mint): List<FundingBalance> = balancesOrNull(rate, paying).orEmpty()

    /**
     * [heldBalancesOrNull] less those under the server's minimum transfer in [rate]'s currency, or
     * null when the wallet can't be valued. The planner keeps a balance from half a minor unit, but
     * the server refuses a swap under a whole one, so a plan that sold one passed the sheet's gate
     * and then failed funding with an amount too small to transfer. [plan] and [depositQuote] both
     * read this set, so the sheet, the deposit suggestion and funding agree. The [paying] balance
     * stays whatever it holds: it pays the request as it is and is never sold.
     */
    internal fun balancesOrNull(rate: Rate, paying: Mint): List<FundingBalance>? =
        heldBalancesOrNull(rate)?.let { transferable(it, minimumTransferMicros(rate.currency), paying.base58()) }

    /**
     * Every held balance, valued in [rate]'s currency, floored to the micro from whole USD micros;
     * or null when [rate] isn't a positive finite rate or any balance's value is past signed 64
     * bits: a wallet that can't be valued exactly is not valued at all.
     */
    internal fun heldBalancesOrNull(rate: Rate): List<FundingBalance>? {
        val usdRate = Rational.fromRate(rate.fx) ?: return null
        val balances = ArrayList<FundingBalance>()
        for (token in tokenCoordinator.cachedTokens()) {
            val usd = tokenCoordinator.currentBalance(token.address)
            if (usd.quarks <= 0L) continue
            balances += FundingBalance(
                id = token.address.base58(),
                fiatMicros = fiatMicrosFromUsd(usd.quarks, usdRate) ?: return null,
                sellFeeBps = token.launchpadMetadata.sellFeeBpsOrHouseRate,
            )
        }
        return balances
    }

    /**
     * What to order for [plan]'s top-up, in USD cents: the top-up in the request's currency
     * converted back at [rate] and rounded up, so what lands covers the plan. Null without one, or
     * when [rate] isn't usable.
     */
    fun topUpUsdCents(plan: CollectionFundingPlan, rate: Rate): Long? {
        if (plan.topUpMicros <= 0L || !rate.pricesMoney()) return null
        val usdMicros = BigDecimal(plan.topUpMicros).divide(BigDecimal.valueOf(rate.fx), 0, RoundingMode.CEILING)
        return usdMicros.divide(BigDecimal(USD_MICROS_PER_CENT), 0, RoundingMode.CEILING).longOrNull()
    }

    internal companion object {
        /**
         * The server's minimum transfer in [currency], in micros: one unit of its smallest
         * denomination, a cent in USD (flipcash2 proto comments). Outside USD it is unverified.
         */
        fun minimumTransferMicros(currency: CurrencyCode): Long {
            var micros = 1L
            repeat(MICRO_DIGITS - currency.fractionDigits.coerceIn(0, MICRO_DIGITS)) { micros *= 10 }
            return micros
        }

        /**
         * [balances] less those under [minimum], which the server won't move, except [paying]'s
         * (by id): paying spends it without a conversion, so it counts at any size.
         */
        fun transferable(balances: List<FundingBalance>, minimum: Long, paying: String): List<FundingBalance> =
            balances.filter { it.id == paying || it.fiatMicros >= minimum }

        /** Google Pay's smallest top-up through Coinbase guest checkout: $5.00. */
        const val MIN_TOP_UP_USD_MICROS = 5_000_000L
        private const val USD_MICROS_PER_CENT = 10_000L

        /**
         * The $5.00 minimum in [rate]'s currency, rounded up to its minor unit, as the spec has the
         * caller convert it (group-collections spec, "Funding a payment"). Null when [rate] isn't
         * usable, or the minimum is past signed 64 bits: there is no minimum to state, and a wrapped
         * one would state a wrong figure or a negative that the planner refuses.
         */
        fun minTopUpMicros(rate: Rate, minorDigits: Int): Long? {
            if (!rate.pricesMoney()) return null
            val micros = BigDecimal(MIN_TOP_UP_USD_MICROS).multiply(BigDecimal.valueOf(rate.fx))
            val unit = BigDecimal.TEN.pow(MICRO_DIGITS - minorDigits.coerceIn(0, MICRO_DIGITS))
            return micros.divide(unit, 0, RoundingMode.CEILING).multiply(unit).longOrNull()
        }

        private const val MICRO_DIGITS = 6

        /** [this] as a Long, or null when it is past signed 64 bits: never a wrapped value. */
        private fun BigDecimal.longOrNull(): Long? =
            try {
                longValueExact()
            } catch (_: ArithmeticException) {
                null
            }

        /**
         * A rate can price money only when it makes the exact fraction every other conversion here
         * uses ([Rational.fromRate]): finite, above zero, and inside signed 128 bits, as the spec's
         * "Inputs and range" has it. [Rate.isUsable] only rules out the ignore sentinel, so NaN,
         * infinity, zero and negatives pass it.
         */
        private fun Rate.pricesMoney(): Boolean = Rational.fromRate(fx) != null
    }
}
