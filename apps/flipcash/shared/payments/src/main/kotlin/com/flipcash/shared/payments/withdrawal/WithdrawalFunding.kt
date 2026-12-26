package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.currency.PreferredCurrencyController
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.sellFeeBpsOrHouseRate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import java.math.BigDecimal
import java.math.MathContext
import javax.inject.Inject

/**
 * Everything [WithdrawalPricing] needs: the held [balances] in quarks with what each sells at, the flat
 * withdrawal fee, how many fraction digits the display currency's smallest unit has, and the exact
 * [usdRate] (display units per USD) between that currency and the USDC the send pays out.
 * [flatFeeUsdMicros] is the fee as it is signed. There is no default rate: a missing one is no inputs at
 * all. [unpriced] are the held balances left out because they couldn't be priced, so a shortfall may be
 * theirs.
 */
data class WithdrawalFundingInputs(
    val currency: CurrencyCode,
    val minorDigits: Int,
    val flatFeeMicros: Long,
    val balances: List<WithdrawalHolding>,
    val usdRate: Rational,
    val flatFeeUsdMicros: Long = WithdrawalPricing.usdMicros(flatFeeMicros, usdRate),
    val unpriced: List<String> = emptyList(),
    /**
     * Whether an attempt with sales was kept when these balances were read, noted before the first balance was.
     * A sale open then may not show in them, so a withdrawal planned from them after that attempt has ended could
     * sell it again. See [WithdrawalAuthorization.readOverAttempt].
     */
    val readOverAttempt: Boolean = false,
) {
    val dollarsId: String get() = WithdrawalFunding.DOLLARS_ID

    private val ceilingUsdMicros: Long by lazy { WithdrawalPricing.ceilingUsdMicros(balances, minorDigits, usdRate) }

    /**
     * These inputs with only the balances a new withdrawal may draw on, to size an amount and draw a card from.
     * The payment's own checks read every balance and never this.
     */
    fun spendable(availability: WithdrawalAvailability): WithdrawalFundingInputs = when (availability) {
        WithdrawalAvailability.All -> this
        WithdrawalAvailability.DollarsOnly ->
            copy(balances = balances.filter { it.id == dollarsId }, unpriced = emptyList())
    }

    /** [fiatMicros] of the display currency as whole USDC cents at [usdRate], half up. Null past 64 bits. */
    fun usdcCents(fiatMicros: Long): Long? = WithdrawalUsdc.cents(fiatMicros, usdRate)

    /** [usdRate] as the rate the send is signed with. */
    val rate: Rate
        get() = Rate(
            fx = BigDecimal(usdRate.numerator).divide(BigDecimal(usdRate.denominator), MathContext(40)).toDouble(),
            currency = currency,
        )

    /** The amount entered as USDF quarks, half up in one rounding: what the rows take. */
    fun signedGrossUsdMicros(amountMicros: Long): Long = WithdrawalPricing.usdMicros(amountMicros, usdRate)

    /** What [plan] signs to send, less the flat fee: what the person receives, in USDF quarks. Zero unless the plan is ok. */
    fun signedNetUsdMicros(plan: ExecutableWithdrawalPlan): Long = plan.signed?.signedNetUsdMicros ?: 0L

    /** [signedNetUsdMicros] as the cards show it: whole USDC cents, half up. Q45 compares this figure. */
    fun signedNetCents(plan: ExecutableWithdrawalPlan): Long = WithdrawalUsdc.centsOfUsd(signedNetUsdMicros(plan))

    /** [WithdrawalPricing.hintMinorUnits] of these balances: the whole minor units the keypad can reach. */
    fun hintMinorUnits(): Long = WithdrawalPricing.hintMinorUnits(ceilingUsdMicros, minorDigits, usdRate)

    /** Where the amount screen's "Minimum withdrawal" reads, or null when no amount reaches it. */
    fun minAmountMicros(): Long? =
        WithdrawalPricing.minAmountMicros(minorDigits, flatFeeMicros, flatFeeUsdMicros, balances, usdRate)

    /**
     * The most that can be entered: Dollars plus what each other balance is worth before its sell fee.
     * Balances the server would refuse to swap are left out. [plan] refuses every amount over it.
     */
    fun ceilingMicros(): Long = WithdrawalPricing.largestAmountMicros(ceilingUsdMicros, usdRate)

    /** What [amountMicros] sells and costs over the balances the apps can send, in the quarks it signs. */
    fun plan(amountMicros: Long): ExecutableWithdrawalPlan = WithdrawalPricing.plan(
        amountMicros = amountMicros,
        minorDigits = minorDigits,
        flatFeeMicros = flatFeeMicros,
        flatFeeUsdMicros = flatFeeUsdMicros,
        holdings = balances,
        usdRate = usdRate,
    )

    /**
     * The legs of [plan] as a screen writes them: each figure is its USDF quarks at [usdRate], rounded half up
     * once to a minor unit, which is how [ApprovedSell] compares them. The quarks to sign are unchanged.
     *
     * The rows the Breakdown adds up are not rounded one by one, which can leave them a minor unit over the amount
     * above them. Each row is the running total of what the legs take, rounded once, less the rows above it, and
     * the last row takes what is left of the amount, so the rows always add up to the amount. That holds for an
     * amount of whole minor units, which is what a person types; any other amount keeps each row rounded once.
     */
    fun shownLegs(plan: ExecutableWithdrawalPlan): List<WithdrawalLeg> {
        val rows = shownRows(plan)
        return plan.legs.mapIndexed { n, leg ->
            val quarks = leg.quarks ?: return@mapIndexed leg
            leg.copy(
                soldMicros = rows?.get(n) ?: shown(quarks.soldUsdMicros),
                feeMicros = shown(quarks.feeUsdMicros),
                deliveredMicros = shown(quarks.deliveredUsdMicros),
                balanceMicros = shown(quarks.balanceUsdMicros),
            )
        }
    }

    /**
     * The conversion fee of the whole [plan] as a screen writes it: the amount less what is sent, each rounded
     * once, so the fee and the send add up to the amount. Without a signed send, or for an amount that is not whole
     * minor units, it is the legs' fees added up and rounded once.
     */
    fun shownConversionFeeMicros(plan: ExecutableWithdrawalPlan): Long {
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        val send = plan.signed?.sendUsdMicros
        if (send == null || plan.amountMicros % unit != 0L) return shown(plan.legs.sumOf { it.quarks?.feeUsdMicros ?: 0L })
        return (WithdrawalPricing.minorUnits(plan.amountMicros, minorDigits) -
            WithdrawalPricing.minorUnits(send, usdRate, minorDigits)) * unit
    }

    /**
     * The rows of [plan] in micros of the display currency, or null when the amount is not whole minor units or a leg
     * has no quarks to run a total of.
     */
    private fun shownRows(plan: ExecutableWithdrawalPlan): List<Long>? {
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        if (plan.signed == null || plan.amountMicros % unit != 0L) return null
        if (plan.legs.isEmpty() || plan.legs.any { it.quarks == null }) return null
        val amountMinor = WithdrawalPricing.minorUnits(plan.amountMicros, minorDigits)
        var taken = 0L
        var above = 0L
        return plan.legs.mapIndexed { n, leg ->
            taken += leg.quarks!!.takenUsdMicros
            val upTo = if (n == plan.legs.lastIndex) amountMinor else WithdrawalPricing.minorUnits(taken, usdRate, minorDigits)
            (upTo - above).also { above = upTo } * unit
        }
    }

    private fun shown(usdMicros: Long): Long = WithdrawalPricing.shownMicros(usdMicros, usdRate, minorDigits)
}

/** What the wallet holds that a new withdrawal may draw on, before any rate or fee is known. */
enum class EligibleHoldings {
    /** Every balance [WithdrawalAvailability] lets a withdrawal use is known to be zero. */
    None,

    /** Something that may be withdrawn is held, with quarks to send. */
    Some,

    /** A balance a withdrawal may use has a value and no quarks yet, as one restored from disk does until the wallet syncs. */
    Unknown,
}

/**
 * Turns the wallet and the `withdrawal_fee_amount` flag into [WithdrawalFundingInputs]. Every held
 * token is priced on its cached supply and pool fee, the way a review prices it on fresh ones. Trimming to
 * what the server will swap happens in [WithdrawalPricing].
 */
class WithdrawalFunding @Inject constructor(
    private val tokenCoordinator: TokenCoordinator,
    private val exchange: Exchange,
    private val userFlags: UserFlagsCoordinator,
    private val preferredCurrency: PreferredCurrencyController,
) {
    /**
     * Re-emits when the wallet, a rate, the chosen currency or the fee flag changes. Null when the
     * wallet can't be valued in the currency the user chose: the exchange falls back to USD while it has
     * no rate for that currency, and a withdrawal in USD isn't what they asked for. Null too while the
     * fee isn't known. [availability] is read on each change, as [inputs] takes it.
     */
    fun observe(
        availability: () -> WithdrawalAvailability = { WithdrawalAvailability.All },
    ): Flow<WithdrawalFundingInputs?> = combine(
        tokenCoordinator.tokenBalances,
        exchange.observePreferredRate(),
        exchange.observeRates(),
        chosenCurrency(),
        userFlags.withdrawalFee,
    ) { _, rate, _, chosen, fee ->
        if (fee != null && rate.currency == chosen) inputs(rate, fee.quarks, availability()) else null
    }

    /**
     * What a new withdrawal may draw on, which is known without a rate or the fee. Money reads it when
     * [observe] has nothing to say, so a wallet that holds nothing is told apart from one that can't be
     * priced yet.
     */
    fun observeEligibleHoldings(
        availability: () -> WithdrawalAvailability = { WithdrawalAvailability.All },
    ): Flow<EligibleHoldings> = tokenCoordinator.tokenBalances.map { eligibleHoldings(availability()) }

    /**
     * What the wallet holds that [availability] lets a withdrawal use. A balance of another currency is not
     * looked at while only Dollars are available: it can neither be spent nor hold Dollars back.
     */
    fun eligibleHoldings(availability: WithdrawalAvailability): EligibleHoldings {
        val quarks = tokenCoordinator.currentFundingHoldings().associate { it.mint to it.quarks.toLong() }
        var unknown = false
        var some = false
        for (token in tokenCoordinator.cachedTokens()) {
            if (tokenCoordinator.currentBalance(token.address).quarks <= 0L) continue
            if (token.address == Mint.usdf) return EligibleHoldings.Some
            if (availability == WithdrawalAvailability.DollarsOnly) continue
            if (quarks[token.address.base58()]?.takeIf { it > 0L } != null) some = true else unknown = true
        }
        return when {
            some -> EligibleHoldings.Some
            unknown -> EligibleHoldings.Unknown
            else -> EligibleHoldings.None
        }
    }

    private fun chosenCurrency(): Flow<CurrencyCode?> = flow { emitAll(preferredCurrency.observePreferredCurrency()) }
        .map<String, CurrencyCode?> { CurrencyCode.tryValueOf(it) ?: CurrencyCode.USD }
        .onStart { emit(null) }
        .distinctUntilChanged()

    /**
     * The wallet as cached, for entering an amount. A review is built from the server's own answer
     * instead ([WithdrawalAuthorizer.review]). [flatFeeUsdMicros] is the flat fee in USD micros. Null when
     * [rate] can't value the wallet: an unusable fraction, or a rate other than the verified one the
     * exchange holds for its currency. That rules out the 1:1 placeholder for a currency with no rate,
     * which would price local money as dollars, and keeps a currency that is verified at par. Null too
     * while a balance has a value but no quarks yet, as one restored from disk does until the wallet syncs:
     * leaving it out would understate what can be entered. While [availability] is
     * [WithdrawalAvailability.DollarsOnly] a balance of another currency is not read at all, so one that has not
     * synced yet cannot hold Dollars back. The default reads every balance, as the payment's own checks do.
     */
    fun inputs(
        rate: Rate,
        flatFeeUsdMicros: Long,
        availability: WithdrawalAvailability = WithdrawalAvailability.All,
    ): WithdrawalFundingInputs? {
        if (exchange.rateFor(rate.currency)?.fx != rate.fx) return null
        val usdRate = Rational.fromRate(rate.fx) ?: return null
        val quarks = tokenCoordinator.currentFundingHoldings().associate { it.mint to it.quarks.toLong() }
        val balances = ArrayList<WithdrawalHolding>()
        val unpriced = ArrayList<String>()
        for (token in tokenCoordinator.cachedTokens()) {
            val usd = tokenCoordinator.currentBalance(token.address)
            if (usd.quarks <= 0L) continue
            val id = token.address.base58()
            if (token.address == Mint.usdf) {
                balances += WithdrawalHolding.dollars(usd.quarks)
                continue
            }
            if (availability == WithdrawalAvailability.DollarsOnly) continue
            val held = quarks[id]?.takeIf { it > 0L } ?: return null
            val holding = token.launchpadMetadata?.let { pool ->
                val market = SellMarket(pool.currentCirculatingSupplyQuarks, token.decimals, pool.sellFeeBpsOrHouseRate)
                WithdrawalHolding.token(id, held, market)
            }
            if (holding != null) balances += holding else unpriced += id
        }
        val fee = fiatMicrosFromUsd(flatFeeUsdMicros, usdRate) ?: return null
        return WithdrawalFundingInputs(
            currency = rate.currency,
            minorDigits = rate.currency.fractionDigits,
            flatFeeMicros = fee,
            balances = balances,
            usdRate = usdRate,
            flatFeeUsdMicros = flatFeeUsdMicros,
            unpriced = unpriced,
        )
    }

    companion object {
        val DOLLARS_ID: String = Mint.usdf.base58()
    }
}
