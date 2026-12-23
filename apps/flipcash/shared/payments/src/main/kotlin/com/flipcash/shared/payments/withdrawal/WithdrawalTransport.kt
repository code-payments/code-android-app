package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.PAY_PATH_DEADLINE
import com.flipcash.shared.payments.request.bounded
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.extensions.fractionDigits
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
import com.getcode.opencode.model.financial.sellFeeBpsOrHouseRate
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapMetadata
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.transactions.VerifiedSwapMetadata
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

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
)

/** A sell of exactly [quarks], priced from a verified rate and reserve. */
data class PricedSell(
    val amount: VerifiedFiat,
    val quarks: Long,
    /** Its value in the display currency before the sell fee: what the server's minimum applies to. */
    val nativeMicros: Long,
    /** The Dollars it delivers after the sell fee. */
    val netUsdMicros: Long,
    val market: SellMarket,
)

/** A withdrawal priced to send: [amount] is debited from Dollars, [fee] comes out of it. */
data class PricedWithdrawal(
    val amount: VerifiedFiat,
    val fee: LocalFiat,
) {
    /** The Dollars it debits, in USD micros. */
    val usdMicros: Long get() = amount.localFiat.underlyingTokenAmount.quarks
}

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
}

/** What one account response says an account holds, in quarks. A mint the server left out isn't held. */
data class WithdrawalHoldings(val quarks: Map<Mint, Long>) {
    /** Dollars, in USD micros. */
    val dollarsUsdMicros: Long get() = heldQuarks(Mint.usdf)

    fun heldQuarks(mint: Mint): Long = quarks[mint] ?: 0L
}

/**
 * The server and wallet calls a withdrawal makes. Every call is bounded: one that never answers fails
 * with a [java.util.concurrent.TimeoutException], an outcome the executor treats as unknown. A call that
 * moves money checks [activeAccount] again right before the request, and fails with
 * [WithdrawalTransportError.AccountChanged] without sending it when that isn't the owner's.
 */
interface WithdrawalTransport {
    /** The [withdrawalAccount] signed in now, or null when nobody is. */
    fun activeAccount(): String?

    /**
     * The rate in the unexpired proof held for [currency], fetching one when there is none. Null when
     * that fails. Never a placeholder, and never the display rate, which outlives its proof.
     */
    suspend fun rate(currency: CurrencyCode): Rate?

    /** The flat withdrawal fee in force now, in USD micros. Null when the server hasn't said. */
    fun feeUsdMicros(): Long?

    /**
     * Reloads [owner]'s balances from the server and returns that answer, never a cached balance. Fails
     * when the reload does, when it runs out of time, or when the answer isn't one to spend from.
     */
    suspend fun holdings(owner: AccountCluster): Result<WithdrawalHoldings>

    /**
     * Prices a sell of exactly [quarks] of [from], never capped to the balance. Fails with
     * [ComputeVerifiedFiatError.StaleRate] when the rate or the reserve can't be verified, or the proof
     * that would be signed isn't for [rate].
     */
    suspend fun priceSell(from: Mint, quarks: Long, rate: Rate): Result<PricedSell>

    /** Submits a sell of [amount] of [from] into Dollars, under the given ids. */
    suspend fun sell(
        owner: AccountCluster,
        from: Mint,
        amount: VerifiedFiat,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
    ): Result<Unit>

    /**
     * A withdrawal of exactly [grossUsdMicros] with [feeUsdMicros] out of it. Fails with
     * [ComputeVerifiedFiatError.StaleRate] when the rate can't be verified, or the proof that would be
     * signed isn't for [rate].
     */
    suspend fun priceWithdrawal(grossUsdMicros: Long, feeUsdMicros: Long, rate: Rate): Result<PricedWithdrawal>

    /** Submits the Dollars to USDC withdrawal of [priced] to [destinationOwner], under the given ids. */
    suspend fun withdraw(
        owner: AccountCluster,
        priced: PricedWithdrawal,
        destination: PublicKey,
        destinationOwner: PublicKey,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
    ): Result<Unit>

    /** GetSwap. Fails with [com.getcode.opencode.model.core.errors.GetSwapError.NotFound] when the server never saw it. */
    suspend fun swap(owner: AccountCluster, swapId: SwapId): Result<SwapView>

    /** GetPendingSwaps; none is an empty list. */
    suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>>

    /**
     * Pays [amount] of [from] into a swap the server holds CREATED, under the funding id it recorded.
     * Never starts a swap. An intent the server already has counts as funded.
     */
    suspend fun fund(owner: AccountCluster, from: Mint, amount: VerifiedFiat, fundingIntentId: List<Byte>): Result<Unit>

    /**
     * Waits for [swapId] to finalise on chain. Fails with
     * [com.getcode.opencode.model.core.errors.SwapError.Terminal] when the server failed or
     * cancelled it, and with a timeout while it is still in flight.
     */
    suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView>
}

/**
 * [holdings] valued at [rate], with the flat fee, for a review and for the check before it is signed.
 * Each currency is worth what selling exactly those quarks is priced at, at its pool's current sell fee,
 * so the rows on the card and the quantities signed come from the same figures. Dust too small to price is
 * left out; anything else that can't be priced is listed as [WithdrawalFundingInputs.unpriced]. Null when
 * [rate] can't value Dollars.
 */
internal suspend fun WithdrawalTransport.valued(
    holdings: WithdrawalHoldings,
    rate: Rate,
    flatFeeUsdMicros: Long,
): WithdrawalFundingInputs? = coroutineScope {
    val usdRate = Rational.fromRate(rate.fx) ?: return@coroutineScope null
    val fee = fiatMicrosFromUsd(flatFeeUsdMicros, usdRate) ?: return@coroutineScope null
    val dollars = fiatMicrosFromUsd(holdings.dollarsUsdMicros, usdRate) ?: return@coroutineScope null
    val priced = holdings.quarks
        .filter { (mint, quarks) -> mint != Mint.usdf && quarks > 0L }
        .map { (mint, quarks) -> mint.base58() to async { priceSell(mint, quarks, rate) } }
        .map { (id, price) -> id to price.await() }
        .sortedBy { (id, _) -> id }
    WithdrawalFundingInputs(
        currency = rate.currency,
        minorDigits = rate.currency.fractionDigits,
        flatFeeMicros = fee,
        balances = buildList {
            if (dollars > 0L) add(WithdrawalBalance(WithdrawalFunding.DOLLARS_ID, dollars, poolSellFeeBps = null))
            for ((id, price) in priced) {
                price.onSuccess { add(WithdrawalBalance(id, it.nativeMicros, it.market.feeBps)) }
            }
        },
        usdRate = usdRate,
        flatFeeUsdMicros = flatFeeUsdMicros,
        unpriced = priced.mapNotNull { (id, price) ->
            id.takeIf { price.isFailure && price.exceptionOrNull() !is ComputeVerifiedFiatError.AmountBelowMinimum }
        },
    )
}

/** [WithdrawalTransport] over the opencode controllers and the wallet. */
internal class OpenCodeWithdrawalTransport @Inject constructor(
    private val transactions: TransactionOperations,
    private val swaps: SwapRepository,
    private val tokenCoordinator: TokenCoordinator,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val tokenController: TokenController,
    private val userFlags: UserFlagsCoordinator,
    private val userManager: UserManager,
) : WithdrawalTransport {

    override fun activeAccount(): String? = userManager.accountCluster?.withdrawalAccount

    override suspend fun rate(currency: CurrencyCode): Rate? = bounded("reading the rate") {
        Result.success(verifiedFiatCalculator.resolveVerifiedState(currency, Mint.usdf))
    }.getOrNull()
        ?.takeIf { CurrencyCode.tryValueOf(it.currencyCode) == currency }
        ?.let { Rate(it.exchangeRate, currency) }

    override fun feeUsdMicros(): Long? = userFlags.withdrawalFee.value?.quarks

    override suspend fun holdings(owner: AccountCluster): Result<WithdrawalHoldings> {
        // The wallet's own reload keeps the token metadata, and with it the sell fees, current. Its
        // balances aren't read: it keeps the old one for an account the server left out.
        if (withTimeoutOrNull(PAY_PATH_DEADLINE) { tokenCoordinator.refresh() } != true) {
            return Result.failure(WithdrawalTransportError.UnusableAccounts("the wallet didn't reload"))
        }
        return bounded("reading balances") { tokenController.fetchPrimaryAccounts(owner) }
            .mapCatching { it.withdrawalHoldings(owner) }
    }

    override suspend fun priceSell(from: Mint, quarks: Long, rate: Rate): Result<PricedSell> {
        val token = tokenCoordinator.cachedToken(from)
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(from.base58()))
        val amount = bounded("pricing a sell") { verifiedFiatCalculator.computeForQuarks(quarks, token, rate) }
            .getOrElse { return Result.failure(it) }
        if (!amount.provenAt(rate)) return Result.failure(ComputeVerifiedFiatError.StaleRate())
        // Without a verified reserve the calculator falls back to the cached supply.
        val supply = amount.verifiedState?.reserveSupplyFromBonding
            ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val market = SellMarket(supply, token.decimals, token.launchpadMetadata.sellFeeBpsOrHouseRate)
        val net = WithdrawalSellSizing.netUsdMicros(quarks, market)
            ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        return Result.success(PricedSell(amount, quarks, amount.localFiat.nativeAmount.quarks, net, market))
    }

    override suspend fun sell(
        owner: AccountCluster,
        from: Mint,
        amount: VerifiedFiat,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
    ): Result<Unit> {
        val token = tokenCoordinator.cachedToken(from)
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(from.base58()))
        return dispatched("submitting a sell", owner) {
            transactions.sell(
                owner = owner,
                amount = amount,
                of = token,
                swapId = swapId,
                source = SwapFundingSource.SubmitIntent(fundingIntentId),
            )
        }.map { }
    }

    override suspend fun priceWithdrawal(grossUsdMicros: Long, feeUsdMicros: Long, rate: Rate): Result<PricedWithdrawal> {
        val amount = bounded("pricing the withdrawal") {
            verifiedFiatCalculator.computeForQuarks(grossUsdMicros, Token.usdf, rate)
        }.getOrElse { return Result.failure(it) }
        // The send needs a verified state; without one the controller refuses after the swipe.
        if (!amount.provenAt(rate)) return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val fee = LocalFiat.fromUsd(Fiat(feeUsdMicros, CurrencyCode.USD), rate, Mint.usdf)
        return Result.success(PricedWithdrawal(amount, fee))
    }

    override suspend fun withdraw(
        owner: AccountCluster,
        priced: PricedWithdrawal,
        destination: PublicKey,
        destinationOwner: PublicKey,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
    ): Result<Unit> = dispatched("submitting the withdrawal", owner) {
        transactions.withdrawUsdf(
            amount = priced.amount,
            owner = owner,
            destination = destination,
            destinationOwner = destinationOwner,
            fee = priced.fee,
            swapId = swapId,
            source = SwapFundingSource.SubmitIntent(fundingIntentId),
        )
    }.map { }

    override suspend fun swap(owner: AccountCluster, swapId: SwapId): Result<SwapView> =
        bounded("getSwap") { swaps.getSwap(swapId, owner.authority.keyPair) }.map { it.view() }

    override suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>> =
        bounded("getPendingSwaps") { swaps.getPendingSwaps(owner.authority.keyPair) }
            .map { list -> list.map { it.view() } }
            .recoverCatching { error -> if (error is GetPendingSwapsError.NotFound) emptyList() else throw error }

    override suspend fun fund(
        owner: AccountCluster,
        from: Mint,
        amount: VerifiedFiat,
        fundingIntentId: List<Byte>,
    ): Result<Unit> {
        val token = if (from == Mint.usdf) Token.usdf else tokenCoordinator.cachedToken(from)
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(from.base58()))
        return dispatched("funding a recorded swap", owner) { transactions.fundSwap(owner, token, amount, fundingIntentId) }
            .map { }
            .recoverCatching { error ->
                if ((error as? SubmitIntentError.StaleState)?.isIntentAlreadyExists != true) throw error
            }
    }

    override suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView> =
        bounded("polling a swap", POLL_BUDGET + PAY_PATH_DEADLINE) {
            transactions.pollSwapForState(swapId, owner, SwapState.FINALIZED)
        }.map { it.view() }

    /** Runs [call], which moves [owner]'s money, unless this run was cancelled or [owner] is signed out by now. */
    private suspend fun <T> dispatched(what: String, owner: AccountCluster, call: suspend () -> Result<T>): Result<T> =
        bounded(what) {
            currentCoroutineContext().ensureActive()
            if (activeAccount() == owner.withdrawalAccount) call()
            else Result.failure(WithdrawalTransportError.AccountChanged())
        }

    /** Whether the proof signed with this amount is for [rate], the one it was valued at. */
    private fun VerifiedFiat.provenAt(rate: Rate): Boolean = verifiedState?.let {
        CurrencyCode.tryValueOf(it.currencyCode) == rate.currency && it.exchangeRate == rate.fx
    } ?: false

    private companion object {
        /** [TransactionOperations.pollSwapForState]'s default attempts times its interval. */
        val POLL_BUDGET = 90.seconds
    }
}

/**
 * What [owner] holds, from one response to a request only [owner] could sign. Throws when an entry can't
 * be spent from or trusted: another key's, a balance with no source, or a mint listed twice.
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
        if (quarks.put(account.mint, account.balance) != null) {
            throw WithdrawalTransportError.UnusableAccounts("$mint is listed twice")
        }
    }
    return WithdrawalHoldings(quarks)
}

/** The server may leave a key out, which reaches here as one with no bytes. */
private fun PublicKey?.isProvided(): Boolean = this != null && bytes.isNotEmpty()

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
    )
}
