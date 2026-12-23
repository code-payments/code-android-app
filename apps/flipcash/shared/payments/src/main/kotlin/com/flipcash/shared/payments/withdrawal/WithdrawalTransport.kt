package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.PAY_PATH_DEADLINE
import com.flipcash.shared.payments.request.bounded
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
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

    /** The wallet holds only a value for a source, not its quarks, so it can't be drained. */
    class Unsettled(source: String) : WithdrawalTransportError("quarks of $source not known yet")
}

/**
 * The server and wallet calls a withdrawal makes. The wallet it reads is the signed-in account's, so a
 * caller checks [activeAccount] before trusting a balance. Every call is bounded: one that never answers
 * fails with a [java.util.concurrent.TimeoutException], an outcome the executor treats as unknown.
 */
interface WithdrawalTransport {
    /** The [withdrawalAccount] signed in now, or null when nobody is. */
    fun activeAccount(): String?

    /** The verified rate for [currency], or null when there is none. Never a placeholder. */
    fun rate(currency: CurrencyCode): Rate?

    /** The flat withdrawal fee in force now, in USD micros. */
    fun feeUsdMicros(): Long

    /** Reloads balances, and Dollars by themselves, from the server. False when either failed or ran out of time. */
    suspend fun refreshBalances(): Boolean

    /** The balances, valued in [rate]'s currency, and the flat fee there. Null when [rate] isn't the verified one. */
    fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs?

    /** Dollars held now, in USD micros. */
    fun dollarsUsdMicros(): Long

    /** The quarks of [mint] held now, or null when the wallet doesn't know them. */
    suspend fun heldQuarks(mint: Mint): Long?

    /**
     * Prices a sell of exactly [quarks] of [from], never capped to the balance. Fails with
     * [ComputeVerifiedFiatError.StaleRate] when the rate or the reserve can't be verified.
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
     * [ComputeVerifiedFiatError.StaleRate] when the rate can't be verified.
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

/** [WithdrawalTransport] over the opencode controllers and the wallet. */
internal class OpenCodeWithdrawalTransport @Inject constructor(
    private val transactions: TransactionOperations,
    private val swaps: SwapRepository,
    private val tokenCoordinator: TokenCoordinator,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val exchange: Exchange,
    private val funding: WithdrawalFunding,
    private val userFlags: UserFlagsCoordinator,
    private val userManager: UserManager,
) : WithdrawalTransport {

    override fun activeAccount(): String? = userManager.accountCluster?.withdrawalAccount

    override fun rate(currency: CurrencyCode): Rate? = exchange.rateFor(currency)

    override fun feeUsdMicros(): Long = userFlags.resolvedFlags.value.withdrawalFeeAmount.effectiveValue.quarks

    override suspend fun refreshBalances(): Boolean =
        withTimeoutOrNull(PAY_PATH_DEADLINE) { tokenCoordinator.refresh() } == true &&
            bounded("reading Dollars") {
                // The wallet refresh keeps an old balance for an account it had no answer for.
                try {
                    Result.success(tokenCoordinator.refreshTokenAccountOrThrow(Mint.usdf))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }.isSuccess

    override fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs? =
        funding.inputs(rate, flatFeeUsdMicros)

    override fun dollarsUsdMicros(): Long = tokenCoordinator.currentBalance(Mint.usdf).quarks

    override suspend fun heldQuarks(mint: Mint): Long? = tokenCoordinator.heldQuarksForToken(mint).first()

    override suspend fun priceSell(from: Mint, quarks: Long, rate: Rate): Result<PricedSell> {
        val token = tokenCoordinator.cachedToken(from)
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(from.base58()))
        val amount = bounded("pricing a sell") { verifiedFiatCalculator.computeForQuarks(quarks, token, rate) }
            .getOrElse { return Result.failure(it) }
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
        return bounded("submitting a sell") {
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
        if (amount.verifiedState == null) return Result.failure(ComputeVerifiedFiatError.StaleRate())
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
    ): Result<Unit> = bounded("submitting the withdrawal") {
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
        return bounded("funding a recorded swap") { transactions.fundSwap(owner, token, amount, fundingIntentId) }
            .map { }
            .recoverCatching { error ->
                if ((error as? SubmitIntentError.StaleState)?.isIntentAlreadyExists != true) throw error
            }
    }

    override suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView> =
        bounded("polling a swap", POLL_BUDGET + PAY_PATH_DEADLINE) {
            transactions.pollSwapForState(swapId, owner, SwapState.FINALIZED)
        }.map { it.view() }

    private companion object {
        /** [TransactionOperations.pollSwapForState]'s default attempts times its interval. */
        val POLL_BUDGET = 90.seconds
    }
}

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
