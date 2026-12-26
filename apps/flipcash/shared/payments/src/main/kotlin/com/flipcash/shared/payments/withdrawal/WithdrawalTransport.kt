package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.core.time.TimeProvider
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.PAY_PATH_DEADLINE
import com.flipcash.shared.payments.request.bounded
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.opencode.model.accounts.AccountType
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapMetadata
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.transactions.VerifiedSwapMetadata
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal
import java.math.MathContext
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A swap as [WithdrawalExecutor] needs to see it. */
data class SwapView(
    val id: SwapId,
    val state: SwapState,
    /** For a Dollars to USDC withdrawal, the owner it pays; null for any other swap. */
    val withdrawalTo: PublicKey? = null,
    val from: Mint? = null,
    val to: Mint? = null,
    /** The intent that funds it. Null when it is funded some other way. */
    val fundingIntentId: List<Byte>? = null,
    /** What it swaps, in [from]'s quarks, without [feeQuarks]. */
    val swapQuarks: Long = 0L,
    val feeQuarks: Long = 0L,
    /** Whether the server described it as a trade against a currency's reserve, which every sell is. */
    val reserve: Boolean = false,
)

/** A sell of exactly [quarks], priced from a verified rate and reserve. */
data class PricedSell(
    val amount: VerifiedFiat,
    val quarks: Long,
    /** What it is worth before the sell fee, in USD micros. The minimum and the figures shown are read from this. */
    val soldUsdMicros: Long,
    /** The Dollars it delivers after the sell fee. */
    val netUsdMicros: Long,
    val market: SellMarket,
) {
    /** The conversion fee it takes, in USD micros. */
    val feeUsdMicros: Long get() = soldUsdMicros - netUsdMicros
}

/** A withdrawal priced to send: [amount] is debited from Dollars, [fee] comes out of it. */
data class PricedWithdrawal(
    val amount: VerifiedFiat,
    val fee: LocalFiat,
) {
    /** The Dollars it debits, in USD micros. */
    val usdMicros: Long get() = amount.localFiat.underlyingTokenAmount.quarks
}

/**
 * What a debit was approved at. [WithdrawalTransport] prices it again from this as it goes out, so what is
 * signed can't be an amount whose fee, rate or reserve has moved since.
 */
sealed interface ApprovedDebit {
    /** The rate it was last checked at. */
    val rate: Rate

    /** The flat withdrawal fee the review showed. */
    val feeUsdMicros: Long
}

/**
 * [sell], signed at whatever it is worth now while that stays inside the review: at no higher a pool fee,
 * delivering no less than its own share, worth at least one minor unit before the fee, and with no figure the
 * review showed going up. Those figures are what the sale is worth, its fee, and the conversion fee over every
 * sale. Each is rounded as the review rounded it, to the display currency's minor units.
 *
 * What the sale brings in past its share stays in Dollars. It never makes up for another sale.
 *
 * @property after the sales the review still has to run after this one. They are priced again with it, so a
 *   later sale that no longer holds stops this one too.
 * @property reviewedFeesUsdMicros the conversion fee the review showed, over every sale.
 * @property chargedFeesUsdMicros the most the sales that already ran may have been charged in fees.
 * @property priorFeeUsdMicros the most [sell] may already have been charged by an earlier funding under the same
 *   ids, or 0 when there was none. The conversion fee counts this or today's fee, whichever is higher. It is
 *   never what is signed.
 */
data class ApprovedSell(
    val sell: AuthorizedSell,
    val after: List<AuthorizedSell>,
    val reviewedFeesUsdMicros: Long,
    val chargedFeesUsdMicros: Long,
    val priorFeeUsdMicros: Long,
    override val rate: Rate,
    override val feeUsdMicros: Long,
) : ApprovedDebit {
    val from: Mint get() = sell.from
    val quarks: Long get() = sell.quarks

    /** What has to be priced to check this: the quarks of [sell] and of each sale [after] it. */
    val unsold: Map<Mint, Long> get() = (after + sell).associate { it.from to it.quarks }

    /**
     * Why the sale [sell], or one [after] it, can't be signed at [prices]. Whether the sales as a whole still hold, and what they deliver, is
     * [WithdrawalApproval]'s to say: this only refuses a sale that is no longer the one approved (another quantity,
     * a higher pool fee, under a minor unit before the fee) or one that would be signed as another amount.
     */
    fun mismatch(prices: Map<Mint, PricedSell>): WithdrawalError? =
        (listOf(sell) + after).firstNotNullOfOrNull { it.mismatch(prices.getValue(it.from)) }

    private fun AuthorizedSell.mismatch(priced: PricedSell): WithdrawalError? {
        val changed = WithdrawalError.SellChanged(
            from = from,
            reviewedUsdMicros = proceedsUsdMicros,
            currentUsdMicros = priced.netUsdMicros,
            reviewedFeeBps = sellFeeBps,
            currentFeeBps = priced.market.feeBps,
        )
        val usdRate = Rational.fromRate(rate.fx) ?: return changed
        val digits = rate.currency.fractionDigits
        if (!WithdrawalPricing.isSellable(priced.soldUsdMicros, digits, usdRate)) {
            return WithdrawalError.SellBelowMinimum(from, priced.soldUsdMicros, digits)
        }
        // Null on a record that lost it, which nothing satisfies.
        if (sellFeeBps == null || priced.quarks != quarks) return changed
        if (priced.market.feeBps > sellFeeBps || priced.feeUsdMicros < 0) return changed

        // What is signed holds six decimals, and rounding to those can carry the figure over a half unit.
        val checked = WithdrawalPricing.minorUnits(priced.soldUsdMicros, usdRate, digits)
        val signedMicros = WithdrawalPricing.displayMicros(priced.soldUsdMicros, usdRate)
        val signed = WithdrawalPricing.minorUnits(signedMicros, digits)
        return if (signed == checked) null else WithdrawalError.SellMisstated(from, checked, signed)
    }

    companion object {
        /**
         * The approval for the first of [sells], the whole review's in order, that hasn't run yet. [charged] is
         * the most each one before it may have been charged in fees, and [priorFeeUsdMicros] the most this one may
         * have been. Null when they have all run.
         */
        fun next(
            sells: List<AuthorizedSell>,
            charged: List<Long> = emptyList(),
            priorFeeUsdMicros: Long = 0L,
            rate: Rate,
            feeUsdMicros: Long,
        ): ApprovedSell? {
            val unsold = sells.drop(charged.size)
            return ApprovedSell(
                sell = unsold.firstOrNull() ?: return null,
                after = unsold.drop(1),
                reviewedFeesUsdMicros = sells.fold(0L) { sum, sell -> Math.addExact(sum, sell.feeUsdMicros ?: 0L) },
                chargedFeesUsdMicros = charged.fold(0L, Math::addExact),
                priorFeeUsdMicros = priorFeeUsdMicros,
                rate = rate,
                feeUsdMicros = feeUsdMicros,
            )
        }
    }
}

/**
 * Whether [to] USD micros shows as more than [from] does at this rate. A rate that can't be read, or a figure too
 * big to show, can't show that it doesn't.
 */
internal fun Rate.showsMore(from: Long, to: Long): Boolean {
    val usdRate = Rational.fromRate(fx) ?: return true
    val digits = currency.fractionDigits
    return try {
        WithdrawalPricing.minorUnits(to, usdRate, digits) > WithdrawalPricing.minorUnits(from, usdRate, digits)
    } catch (_: ArithmeticException) {
        true
    }
}

/** A figure on the review that a sale may not push up. */
enum class ReviewFigure { Sold, SellFee, ConversionFee }

/**
 * A send of exactly [grossUsdMicros] of Dollars, with [feeUsdMicros] out of it. [amountMicros] is what that is
 * in [rate]'s currency, and is signed as given.
 */
data class ApprovedSend(
    val grossUsdMicros: Long,
    val amountMicros: Long,
    override val feeUsdMicros: Long,
    override val rate: Rate,
) : ApprovedDebit

/**
 * Why a withdrawal couldn't be priced or converted, apart from the server's own errors. All of them are
 * raised before anything is submitted.
 */
sealed class WithdrawalTransportError(message: String) : Exception(message) {
    /** The wallet has no token for a planned source. */
    class UnknownCurrency(source: String) : WithdrawalTransportError("no token for $source")

    /** The server's account list can't be used: [reason]. */
    class UnusableAccounts(reason: String) : WithdrawalTransportError("accounts unusable: $reason")

    /** Another account was signed in by the time the request was to go out, so it wasn't sent. */
    class AccountChanged : WithdrawalTransportError("signed in as another account at dispatch")

    /** The price a sale was about to be signed at couldn't be written down, so it wasn't sent. */
    class NotKept : WithdrawalTransportError("the final price could not be kept")

    /** The last check before a request stopped it, for [cause], so it wasn't sent. */
    class NotDispatched(override val cause: Throwable) : WithdrawalTransportError("stopped at dispatch: $cause")

    /** The server listed a pending swap that can't be told from a withdrawal, or from a swap that isn't one: [reason]. */
    class UnreadablePendingSwap(reason: String) : WithdrawalTransportError("pending swap unreadable: $reason")
}

/** What one account response says an account holds, in quarks. A mint the server left out isn't held. */
data class WithdrawalHoldings(val quarks: Map<Mint, Long>) {
    /** Dollars, in USD micros. */
    val dollarsUsdMicros: Long get() = heldQuarks(Mint.usdf)

    fun heldQuarks(mint: Mint): Long = quarks[mint] ?: 0L
}

/**
 * The server and wallet calls a withdrawal makes. Every call is bounded: one that never answers fails
 * with a [java.util.concurrent.TimeoutException], an outcome the executor treats as unknown.
 *
 * A call that moves money first fetches the flat fee and, for a sell, the pool fees of every sale still to
 * run, then prices its [ApprovedDebit] on the latest unexpired proofs. A sell's `willSign` is then given the
 * price about to be signed, to write down; when it answers false the call fails with
 * [WithdrawalTransportError.NotKept]. The proof's age, [isSignedIn] and the caller are checked after that,
 * with nothing left to wait for before the request. It fails with [WithdrawalTransportError.NotDispatched]
 * when the terms no longer hold or the caller gave up, and with [WithdrawalTransportError.AccountChanged]
 * when the owner's session is over. None of these sends anything.
 *
 * Its `mayFund` is asked after the server holds the swap and before anything pays for it, even when that comes
 * after the call has run out of time. Unless it answers true, nothing is signed and the call fails with
 * [SubmitIntentError.Withheld], the swap left CREATED.
 */
interface WithdrawalTransport {
    /** The [withdrawalAccount] signed in now, or null when nobody is. */
    fun activeAccount(): String?

    /**
     * Whether the session [owner] came from is still the one signed in. False for good once it has ended, even
     * with the same account signed in again.
     */
    fun isSignedIn(owner: AccountCluster): Boolean

    /**
     * The rate in the unexpired proof held for [currency], fetching one when there is none. Null when
     * that fails. Never a placeholder, and never the display rate, which outlives its proof.
     */
    suspend fun rate(currency: CurrencyCode): Rate?

    /** The flat withdrawal fee, in USD micros, asked of the server now. Null when it doesn't answer. */
    suspend fun feeUsdMicros(): Long?

    /**
     * Reloads [owner]'s balances from the server and returns that answer, never a cached balance. Fails
     * when the reload does, when it runs out of time, or when the answer isn't one to spend from. Asks for
     * nothing once the session [owner] came from is over.
     */
    suspend fun holdings(owner: AccountCluster): Result<WithdrawalHoldings>

    /**
     * What [owner]'s own vaults for [mints] hold, in quarks, from a request that starts during this call.
     * Stricter than [holdings]: the server has to list each one once, at the address [owner]'s key derives, under
     * [owner]'s key, locked, and with the balance it tracks itself. Only such a balance is updated together
     * with a sale's record. Fails with [WithdrawalTransportError.UnusableAccounts] otherwise.
     *
     * Asks for nothing more once [owner]'s session is over. With [readOnly] it is only looking something up, and
     * [owner] may be the cluster of an earlier session of the account signed in.
     */
    suspend fun vaults(
        owner: AccountCluster,
        mints: Set<Mint>,
        readOnly: Boolean = false,
    ): Result<Map<Mint, Long>>

    /**
     * Prices a sell of exactly [quarks] of [from], never capped to the balance, at the sell fee the server
     * gives for its pool now. Fails with [ComputeVerifiedFiatError.StaleRate] when the rate or the reserve
     * can't be verified, or the proof that would be signed isn't for [rate], and with
     * [WithdrawalTransportError.UnknownCurrency] when the server doesn't describe the pool.
     */
    suspend fun priceSell(from: Mint, quarks: Long, rate: Rate): Result<PricedSell>

    /** [priceSell] for several currencies at once. */
    suspend fun priceSells(quarks: Map<Mint, Long>, rate: Rate): Map<Mint, Result<PricedSell>> = coroutineScope {
        quarks.map { (mint, amount) -> async { mint to priceSell(mint, amount, rate) } }.awaitAll().toMap()
    }

    /** Submits [sell] into Dollars, under the given ids. */
    suspend fun sell(
        owner: AccountCluster,
        sell: ApprovedSell,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit>

    /**
     * The amounts [send] signs. Fails with [ComputeVerifiedFiatError.StaleRate] when the rate can't be
     * verified, or the proof that would be signed isn't for the send's rate.
     */
    suspend fun priceWithdrawal(send: ApprovedSend): Result<PricedWithdrawal>

    /** Submits the Dollars to USDC withdrawal of [send] to [destinationOwner], under the given ids. */
    suspend fun withdraw(
        owner: AccountCluster,
        send: ApprovedSend,
        destination: PublicKey,
        destinationOwner: PublicKey,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
    ): Result<Unit>

    /** GetSwap. Fails with [com.getcode.opencode.model.core.errors.GetSwapError.NotFound] when the server never saw it. */
    suspend fun swap(owner: AccountCluster, swapId: SwapId): Result<SwapView>

    /** GetPendingSwaps; none is an empty list. */
    suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>>

    /**
     * Pays [debit] into a swap the server holds CREATED, under the funding id it recorded. Never starts a
     * swap. An intent the server already has counts as funded, though maybe at the price of an earlier try.
     * [willSign] is asked only for a sell.
     */
    suspend fun fund(
        owner: AccountCluster,
        debit: ApprovedDebit,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit>

    /**
     * Waits for [swapId] to finalise on chain. Fails with
     * [com.getcode.opencode.model.core.errors.SwapError.Terminal] when the server failed or
     * cancelled it, and with a timeout while it is still in flight.
     */
    suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView>
}

/**
 * [holdings] valued at [rate], with the flat fee, for a review and for the check before it is signed.
 * Each currency is held in quarks with the supply and sell fee its sells are signed against, so the rows on
 * the card and the quantities signed come from the same figures. Dust too small to price is
 * left out; anything else that can't be priced is listed as [WithdrawalFundingInputs.unpriced]. Null when
 * [rate] can't value Dollars.
 */
internal suspend fun WithdrawalTransport.valued(
    holdings: WithdrawalHoldings,
    rate: Rate,
    flatFeeUsdMicros: Long,
): WithdrawalFundingInputs? {
    val usdRate = Rational.fromRate(rate.fx) ?: return null
    val fee = fiatMicrosFromUsd(flatFeeUsdMicros, usdRate) ?: return null
    val held = holdings.quarks.filter { (mint, quarks) -> mint != Mint.usdf && quarks > 0L }
    val priced = priceSells(held, rate)
        .map { (mint, price) -> mint.base58() to price }
        .sortedBy { (id, _) -> id }
    val valued = priced.mapNotNull { (id, price) ->
        price.fold(
            onSuccess = { id to WithdrawalHolding.token(id, it.quarks, it.market) },
            onFailure = { if (it is ComputeVerifiedFiatError.AmountBelowMinimum) null else id to null },
        )
    }
    return WithdrawalFundingInputs(
        currency = rate.currency,
        minorDigits = rate.currency.fractionDigits,
        flatFeeMicros = fee,
        balances = buildList {
            if (holdings.dollarsUsdMicros > 0L) add(WithdrawalHolding.dollars(holdings.dollarsUsdMicros))
            for ((_, holding) in valued) if (holding != null) add(holding)
        },
        usdRate = usdRate,
        flatFeeUsdMicros = flatFeeUsdMicros,
        unpriced = valued.mapNotNull { (id, holding) -> id.takeIf { holding == null } },
    )
}

/** [WithdrawalTransport] over the opencode controllers and the wallet. */
internal class OpenCodeWithdrawalTransport @Inject constructor(
    private val transactions: TransactionOperations,
    private val swaps: SwapRepository,
    private val tokenCoordinator: TokenCoordinator,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val tokenController: TokenController,
    private val accounts: AccountController,
    private val userFlags: UserFlagsCoordinator,
    private val userManager: UserManager,
    private val time: TimeProvider,
) : WithdrawalTransport {

    override fun activeAccount(): String? = userManager.accountCluster?.withdrawalAccount

    /**
     * By instance, not by account. [UserManager] keeps one cluster for as long as a session lasts, however often it
     * is established again, and makes another only after it was cleared.
     */
    override fun isSignedIn(owner: AccountCluster): Boolean = userManager.accountCluster === owner

    override suspend fun rate(currency: CurrencyCode): Rate? = bounded("reading the rate") {
        Result.success(verifiedFiatCalculator.resolveVerifiedState(currency, Mint.usdf))
    }.getOrNull()
        ?.takeIf { CurrencyCode.tryValueOf(it.currencyCode) == currency && it.isFresh() }
        ?.let { Rate(it.exchangeRate, currency) }

    override suspend fun feeUsdMicros(): Long? {
        val account = activeAccount() ?: return null
        val flags = bounded("reading the withdrawal fee") { accounts.getUserFlags() }.getOrNull() ?: return null
        // The flags are whoever's was signed in when they were asked for.
        if (activeAccount() != account) return null
        return userFlags.withdrawalFeeFor(flags)?.quarks
    }

    override suspend fun holdings(owner: AccountCluster): Result<WithdrawalHoldings> {
        if (!isSignedIn(owner)) return Result.failure(WithdrawalTransportError.AccountChanged())
        // The wallet reloads too, so the screens show what was checked. Its balances aren't read: it keeps
        // the old one for an account the server left out.
        if (withTimeoutOrNull(PAY_PATH_DEADLINE) { tokenCoordinator.refresh() } != true) {
            return Result.failure(WithdrawalTransportError.UnusableAccounts("the wallet didn't reload"))
        }
        if (!isSignedIn(owner)) return Result.failure(WithdrawalTransportError.AccountChanged())
        return bounded("reading balances") { tokenController.fetchPrimaryAccounts(owner) }
            .mapCatching { it.withdrawalHoldings(owner) }
    }

    override suspend fun vaults(
        owner: AccountCluster,
        mints: Set<Mint>,
        readOnly: Boolean,
    ): Result<Map<Mint, Long>> {
        val tokens = (mints - Mint.usdf).let { others ->
            if (others.isEmpty()) emptyMap() else currentTokens(others).getOrElse { return Result.failure(it) }
        }
        val addresses = mints.associateWith { mint ->
            val token = if (mint == Mint.usdf) Token.usdf else tokens.pool(mint).getOrElse { return Result.failure(it) }
            owner.withTimelockForToken(token).vaultPublicKey
        }
        if (!readOnly && !isSignedIn(owner)) return Result.failure(WithdrawalTransportError.AccountChanged())
        // Last, so the balances are no older than anything read before this call.
        return bounded("reading vaults") { tokenController.fetchPrimaryAccounts(owner) }
            .mapCatching { it.trackedVaults(owner, addresses) }
    }

    override suspend fun priceSell(from: Mint, quarks: Long, rate: Rate): Result<PricedSell> =
        priceSells(mapOf(from to quarks), rate).getValue(from)

    override suspend fun priceSells(quarks: Map<Mint, Long>, rate: Rate): Map<Mint, Result<PricedSell>> {
        if (quarks.isEmpty()) return emptyMap()
        val tokens = currentTokens(quarks.keys).getOrElse { error -> return quarks.mapValues { Result.failure(error) } }
        return quarks.mapValues { (mint, amount) -> tokens.pool(mint).mapCatching { it.price(amount, rate).getOrThrow() } }
    }

    /** The server's own metadata for [mints], asked for now: the wallet's copy can hold an old sell fee. */
    private suspend fun currentTokens(mints: Set<Mint>): Result<Map<Mint, Token>> =
        bounded("reading sell fees") { tokenController.getTokenMetadata(mints.toList()) }
            .map { tokens -> tokens.associateBy { it.address } }

    /** [mint]'s token, when the server described its pool. A pool it left out has no known sell fee. */
    private fun Map<Mint, Token>.pool(mint: Mint): Result<Token> =
        this[mint]?.takeIf { it.launchpadMetadata != null }?.let { Result.success(it) }
            ?: Result.failure(WithdrawalTransportError.UnknownCurrency(mint.base58()))

    private suspend fun Token.price(quarks: Long, rate: Rate): Result<PricedSell> {
        val feeBps = launchpadMetadata?.sellFeeBps
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(address.base58()))
        val amount = bounded("pricing a sell") { verifiedFiatCalculator.computeForQuarks(quarks, this, rate) }
            .getOrElse { return Result.failure(it) }
        if (!amount.provenAt(rate)) return Result.failure(ComputeVerifiedFiatError.StaleRate())
        // Without a verified reserve the calculator falls back to the cached supply.
        val supply = amount.verifiedState?.takeIf { amount.reserveProven() }?.reserveSupplyFromBonding
            ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val market = SellMarket(supply, decimals, feeBps)
        val net = WithdrawalSellSizing.netUsdMicros(quarks, market)
            ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val sold = market.soldUsdMicros(quarks) ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val worth = amount.worth(sold, quarks, market, rate) ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        return Result.success(PricedSell(worth, quarks, sold, net, market))
    }

    /**
     * This amount at [soldUsdMicros], the worth the review is held to. The calculator cuts its own off at a micro,
     * which can sign one less than was checked. The rate it carries is per token, so that follows the worth.
     */
    private fun VerifiedFiat.worth(soldUsdMicros: Long, quarks: Long, market: SellMarket, rate: Rate): VerifiedFiat? {
        val fx = Rational.fromRate(rate.fx) ?: return null
        val native = Fiat(quarks = WithdrawalPricing.displayMicros(soldUsdMicros, fx), currencyCode = rate.currency)
        val perToken = BigDecimal.valueOf(native.quarks, USD_DECIMALS)
            .divide(BigDecimal.valueOf(quarks, market.decimals), MathContext.DECIMAL128)
        return copy(localFiat = localFiat.copy(nativeAmount = native, rate = Rate(perToken.toDouble(), rate.currency)))
    }

    override suspend fun sell(
        owner: AccountCluster,
        sell: ApprovedSell,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit> = dispatched("submitting a sell", owner, ready = { sell.ready(owner) }, willSign) { signing ->
        transactions.sell(
            owner = owner,
            amount = signing.amount,
            of = signing.token,
            swapId = swapId,
            source = SwapFundingSource.SubmitIntent(fundingIntentId),
            mayFund = { signs(owner, mayFund) },
        )
    }.map { }

    override suspend fun priceWithdrawal(send: ApprovedSend): Result<PricedWithdrawal> {
        val fx = Rational.fromRate(send.rate.fx) ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val amount = bounded("pricing the withdrawal") {
            verifiedFiatCalculator.computeForQuarks(send.grossUsdMicros, Token.usdf, send.rate)
        }.getOrElse { return Result.failure(it) }
        // The send needs a verified state; without one the controller refuses after the swipe.
        if (!amount.provenAt(send.rate)) return Result.failure(ComputeVerifiedFiatError.StaleRate())
        // Both conversions cut off at a micro, so $2.01 would be signed as 2.009999.
        val fee = LocalFiat.fromUsd(Fiat(send.feeUsdMicros, CurrencyCode.USD), send.rate, Mint.usdf)
        return Result.success(
            PricedWithdrawal(
                amount = amount.copy(localFiat = amount.localFiat.showing(send.amountMicros, send.rate)),
                fee = fee.showing(WithdrawalPricing.displayMicros(send.feeUsdMicros, fx), send.rate),
            ),
        )
    }

    private fun LocalFiat.showing(micros: Long, rate: Rate): LocalFiat =
        copy(nativeAmount = Fiat(quarks = micros, currencyCode = rate.currency))

    override suspend fun withdraw(
        owner: AccountCluster,
        send: ApprovedSend,
        destination: PublicKey,
        destinationOwner: PublicKey,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
    ): Result<Unit> = dispatched("submitting the withdrawal", owner, ready = { send.ready(owner) }) { signing ->
        transactions.withdrawUsdf(
            amount = signing.amount,
            owner = owner,
            destination = destination,
            destinationOwner = destinationOwner,
            fee = checkNotNull(signing.fee),
            swapId = swapId,
            source = SwapFundingSource.SubmitIntent(fundingIntentId),
            mayFund = { signs(owner, mayFund) },
        )
    }.map { }

    override suspend fun swap(owner: AccountCluster, swapId: SwapId): Result<SwapView> =
        bounded("getSwap") { swaps.getSwap(swapId, owner.authority.keyPair) }.map { it.view() }

    /**
     * What the server lists for [owner], for the check that another withdrawal to the same owner blocks this one.
     * An entry that can't be told from a withdrawal fails the whole read, and so does one the mapper throws on,
     * since each would otherwise be listed as someone else's swap, or not at all, and let a send go out. So does
     * an entry the service couldn't decode at all ([SwapRepository.getEveryPendingSwap]), which the usual read
     * leaves out of the list.
     */
    override suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>> = try {
        bounded("getPendingSwaps") { swaps.getEveryPendingSwap(owner.authority.keyPair) }
            .mapCatching { list -> list.map { it.pendingView() } }
            .recoverCatching { error -> if (error is GetPendingSwapsError.NotFound) emptyList() else throw error }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (unreadable: Exception) {
        // The shipped mapper throws on an id that isn't 32 bytes, from inside the call's own result handling.
        Result.failure(unreadable)
    }

    override suspend fun fund(
        owner: AccountCluster,
        debit: ApprovedDebit,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit> = dispatched("funding a recorded swap", owner, ready = { debit.ready(owner) }, willSign) { signing ->
        transactions.fundSwap(owner, signing.token, signing.amount, fundingIntentId, mayFund = { signs(owner, mayFund) })
    }.recoverCatching { error ->
        if ((error as? SubmitIntentError.StaleState)?.isIntentAlreadyExists != true) throw error
    }.map { }

    /**
     * Whether [owner]'s funding may be signed now. The controller asks from its own scope on the IO dispatcher, which
     * outlives the call that started it, and can't suspend for the answer, so this blocks that thread and never the
     * main one. An answer that is late or fails is a no. The session comes first, so that a funding it refuses leaves
     * no trace in the record, and again after, since keeping the answer takes time.
     */
    private fun signs(owner: AccountCluster, mayFund: suspend () -> Boolean): Boolean {
        if (!isSignedIn(owner)) return false
        val allowed = runCatching { runBlocking { withTimeoutOrNull(GATE_DEADLINE) { mayFund() } } }.getOrNull()
        return allowed == true && isSignedIn(owner)
    }

    override suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView> =
        bounded("polling a swap", POLL_BUDGET + PAY_PATH_DEADLINE) {
            whileSignedIn(owner) { transactions.pollSwapForState(swapId, owner, SwapState.FINALIZED) }
        }.map { it.view() }

    /**
     * The answer to [call], which is dropped once the session [owner] came from is over. This looks at who is signed
     * in rather than listening: [UserManager.state] skips a state equal to its last one, as the same account signing
     * back in makes.
     */
    private suspend fun <T> whileSignedIn(owner: AccountCluster, call: suspend () -> Result<T>): Result<T> =
        coroutineScope {
            val answer = async(start = CoroutineStart.LAZY) { call() }
            while (isSignedIn(owner)) {
                withTimeoutOrNull(SESSION_CHECK) { answer.join() } ?: continue
                return@coroutineScope answer.await()
            }
            answer.cancel()
            Result.failure(WithdrawalTransportError.AccountChanged())
        }

    /** What is about to be signed: a [sale] and its [amount], or the Dollars send with its [fee]. */
    private class Signing(
        val token: Token,
        val amount: VerifiedFiat,
        val sale: PricedSell? = null,
        val fee: LocalFiat? = null,
    )

    /**
     * Runs [call], which moves [owner]'s money, on what [ready] checked, once [willSign] has kept the price of a
     * sale. Both are outside the call's own deadline: running out of time there means nothing was sent, not that
     * the answer is unknown. After them nothing suspends before [call].
     */
    private suspend fun <T> dispatched(
        what: String,
        owner: AccountCluster,
        ready: suspend () -> Result<Signing>,
        willSign: suspend (PricedSell) -> Boolean = { true },
        call: suspend (Signing) -> Result<T>,
    ): Result<T> {
        val guard = try {
            ready()
        } catch (cancelled: CancellationException) {
            Result.failure(cancelled)
        }
        stopped(what, owner, guard)?.let { return Result.failure(it) }
        val signing = guard.getOrThrow()
        if (signing.sale != null) {
            val kept = try {
                Result.success(willSign(signing.sale))
            } catch (cancelled: CancellationException) {
                Result.failure(cancelled)
            }
            if (kept.getOrNull() == false) return Result.failure(WithdrawalTransportError.NotKept())
            // Keeping it takes time, in which the proof can expire or someone else sign in.
            stopped(what, owner, kept.map { signing })?.let { return Result.failure(it) }
        }
        return bounded(what) { call(signing) }
    }

    /** Why [signing] can't go out for [owner] now, or null when it can. Doesn't suspend. */
    private suspend fun stopped(what: String, owner: AccountCluster, signing: Result<Signing>): WithdrawalTransportError? {
        // Ahead of the guard's own failure, which a switch can cause: the fee asked for was another account's.
        if (!isSignedIn(owner)) return WithdrawalTransportError.AccountChanged()
        val checked = signing.getOrElse { return WithdrawalTransportError.NotDispatched(it) }
        if (!currentCoroutineContext().isActive) {
            return WithdrawalTransportError.NotDispatched(CancellationException("$what was cancelled"))
        }
        val proven = checked.amount.verifiedState?.isFresh() == true &&
            (checked.sale == null || checked.amount.reserveProven())
        return if (proven) null else WithdrawalTransportError.NotDispatched(ComputeVerifiedFiatError.StaleRate())
    }

    /** What [owner] is to sign for this debit, or why it is no longer the one approved. */
    private suspend fun ApprovedDebit.ready(owner: AccountCluster): Result<Signing> {
        flatFeeChange()?.let { return Result.failure(it) }
        if (!isSignedIn(owner)) return Result.failure(WithdrawalTransportError.AccountChanged())
        return when (this) {
            is ApprovedSell -> signing(owner)
            is ApprovedSend -> priceWithdrawal(this).map { Signing(Token.usdf, it.amount, fee = it.fee) }
        }
    }

    /** Prices this sale with every one after it, all at the terms the server gives now. */
    private suspend fun ApprovedSell.signing(owner: AccountCluster): Result<Signing> {
        val tokens = currentTokens(unsold.keys).getOrElse { return Result.failure(it) }
        // After every read, with this sale last: its proof is the one that gets signed.
        val prices = unsold.mapValues { (mint, quarks) ->
            if (!isSignedIn(owner)) return Result.failure(WithdrawalTransportError.AccountChanged())
            tokens.pool(mint).getOrElse { return Result.failure(it) }
                .price(quarks, rate).getOrElse { return Result.failure(it) }
        }
        mismatch(prices)?.let { return Result.failure(it) }
        val sale = prices.getValue(from)
        return Result.success(Signing(tokens.getValue(from), sale.amount, sale))
    }

    private suspend fun ApprovedDebit.flatFeeChange(): WithdrawalError? {
        val current = feeUsdMicros() ?: return WithdrawalError.FeeUnavailable()
        return if (current == feeUsdMicros) null else WithdrawalError.FeeChanged(feeUsdMicros, current)
    }

    /** Whether the proof signed with this amount is for [rate], the one it was valued at, and still accepted. */
    private fun VerifiedFiat.provenAt(rate: Rate): Boolean = verifiedState?.let {
        CurrencyCode.tryValueOf(it.currencyCode) == rate.currency && it.exchangeRate == rate.fx && it.isFresh()
    } ?: false

    /** Whether the reserve signed with this amount is still accepted. */
    private fun VerifiedFiat.reserveProven(): Boolean = verifiedState?.reserveSignedAt.isFresh()

    /** Whether the server still accepts the signed exchange rate. */
    private fun VerifiedState.isFresh(): Boolean =
        rateProto.exchangeRate.timestamp.let { Instant.fromEpochSeconds(it.seconds, it.nanos) }.isFresh()

    private fun Instant?.isFresh(): Boolean = this != null && time.now() - this <= MAX_PROOF_AGE

    private companion object {
        /**
         * The server refuses a sell or a send whose signed rate or reserve is older than this. The proof cache
         * keeps them for longer, so a proof it still serves can be one the server won't take.
         */
        val MAX_PROOF_AGE = 10.minutes
        const val USD_DECIMALS = 6

        /** [TransactionOperations.pollSwapForState]'s default attempts times its interval. */
        val POLL_BUDGET = 90.seconds

        /** How long a poll can outlive its session. Shorter than the poll's own interval. */
        val SESSION_CHECK = 100.milliseconds

        /** Longest wait for the record to say that a funding may be signed. */
        val GATE_DEADLINE = 5.seconds
    }
}

/**
 * What [owner] holds, from one response to a request only [owner] could sign. Throws when an entry can't
 * be spent from or trusted: another key's, a balance with no source or a cached one the server doesn't
 * guarantee, or a mint listed twice.
 */
internal fun List<AccountInfo>.withdrawalHoldings(owner: AccountCluster): WithdrawalHoldings {
    val quarks = LinkedHashMap<Mint, Long>()
    for (account in this) {
        if (account.accountType != AccountType.Primary) continue
        val mint = account.mint.base58()
        if (listOf(account.authority, account.owner).any { it.isProvided() && it != owner.authorityPublicKey }) {
            throw WithdrawalTransportError.UnusableAccounts("$mint belongs to another key")
        }
        if (account.balanceSource == AccountInfo.BalanceSource.Unknown || account.balance < 0L) {
            throw WithdrawalTransportError.UnusableAccounts("$mint has no usable balance")
        }
        // The server vouches for its cached balance only while it holds the account's lock.
        if (account.balanceSource == AccountInfo.BalanceSource.Cache &&
            account.managementState != AccountInfo.ManagementState.Locked
        ) {
            throw WithdrawalTransportError.UnusableAccounts("$mint is ${account.managementState} on a cached balance")
        }
        if (quarks.put(account.mint, account.balance) != null) {
            throw WithdrawalTransportError.UnusableAccounts("$mint is listed twice")
        }
    }
    return WithdrawalHoldings(quarks)
}

/**
 * The balances of [owner]'s vaults at [addresses], as [WithdrawalTransport.vaults] promises them. Unlike
 * [withdrawalHoldings] a key the server left out isn't given the benefit of the doubt.
 */
internal fun List<AccountInfo>.trackedVaults(owner: AccountCluster, addresses: Map<Mint, PublicKey>): Map<Mint, Long> {
    fun unusable(why: String): Nothing = throw WithdrawalTransportError.UnusableAccounts(why)
    val rows = filter { it.accountType == AccountType.Primary }.groupBy { it.mint }
    rows.forEach { (mint, listed) -> if (listed.size > 1) unusable("${mint.base58()} is listed twice") }
    return addresses.mapValues { (mint, address) ->
        val name = mint.base58()
        val vault = rows[mint]?.single() ?: unusable("$name isn't listed")
        when {
            listOf(vault.owner, vault.authority).any { !it.isProvided() || it != owner.authorityPublicKey } ->
                unusable("$name isn't shown to be the owner's")
            vault.address != address -> unusable("$name is at another address")
            vault.balanceSource != AccountInfo.BalanceSource.Cache -> unusable("$name isn't tracked by the server")
            vault.managementState != AccountInfo.ManagementState.Locked -> unusable("$name is ${vault.managementState}")
            vault.balance < 0L -> unusable("$name has no usable balance")
        }
        vault.balance
    }
}

/** The server may leave a key out, which reaches here as one with no bytes. */
private fun PublicKey?.isProvided(): Boolean = this != null && bytes.isNotEmpty()

/**
 * [view] for the pending list. The mapper doesn't check key lengths, so a stablecoin entry whose mints aren't 32
 * bytes could be a withdrawal that reads as something else, and a USDF to USDC one whose destination owner isn't 32
 * bytes would match no destination. Either fails the read, so the block fails closed. Reserve entries and the other
 * direction keep reading as before: they can't be withdrawals.
 */
private fun SwapMetadata.pendingView(): SwapView {
    val stable = verifiedMetadata as? VerifiedSwapMetadata.StableCoin
    if (stable != null) {
        if (stable.fromMint.bytes.size != KEY_BYTES) {
            throw WithdrawalTransportError.UnreadablePendingSwap("from mint is ${stable.fromMint.bytes.size} bytes")
        }
        if (stable.toMint.bytes.size != KEY_BYTES) {
            throw WithdrawalTransportError.UnreadablePendingSwap("to mint is ${stable.toMint.bytes.size} bytes")
        }
        if (stable.fromMint == Mint.usdf && stable.toMint == Mint.usdc &&
            stable.destinationOwner.bytes.size != KEY_BYTES
        ) {
            throw WithdrawalTransportError.UnreadablePendingSwap(
                "destination owner is ${stable.destinationOwner.bytes.size} bytes",
            )
        }
    }
    return view()
}

private const val KEY_BYTES = 32

internal fun SwapMetadata.view(): SwapView {
    val stable = verifiedMetadata as? VerifiedSwapMetadata.StableCoin
    val withdrawal = stable?.takeIf { it.fromMint == Mint.usdf && it.toMint == Mint.usdc }
    return SwapView(
        id = swapId,
        state = state,
        withdrawalTo = withdrawal?.destinationOwner,
        from = Mint(verifiedMetadata.fromMint.bytes),
        to = Mint(verifiedMetadata.toMint.bytes),
        fundingIntentId = (verifiedMetadata.fundingSource as? SwapFundingSource.SubmitIntent)?.id,
        swapQuarks = verifiedMetadata.swapAmount.quarks,
        feeQuarks = verifiedMetadata.feeAmount?.quarks ?: 0L,
        reserve = verifiedMetadata is VerifiedSwapMetadata.Reserve,
    )
}
