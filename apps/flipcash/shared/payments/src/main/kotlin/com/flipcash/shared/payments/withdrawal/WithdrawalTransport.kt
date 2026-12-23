package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.TokenCoordinator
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
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapMetadata
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.transactions.VerifiedSwapMetadata
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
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
)

/** A withdrawal priced to send: [amount] is debited from Dollars, [fee] comes out of it. */
data class PricedWithdrawal(
    val amount: VerifiedFiat,
    val fee: LocalFiat,
) {
    /** The Dollars it debits, in USD micros. */
    val usdMicros: Long get() = amount.localFiat.underlyingTokenAmount.quarks
}

/** Why a withdrawal couldn't be priced or converted, apart from the server's own errors. */
sealed class WithdrawalTransportError(message: String) : Exception(message) {
    /** The wallet has no token for a planned source. */
    class UnknownCurrency(source: String) : WithdrawalTransportError("no token for $source")

    /** The wallet holds only a value for a source, not its quarks, so it can't be drained. */
    class Unsettled(source: String) : WithdrawalTransportError("quarks of $source not known yet")
}

/**
 * The server and wallet calls a withdrawal makes. Every call is bounded: one that never answers
 * fails with a [java.util.concurrent.TimeoutException], an outcome the executor treats as unknown.
 */
interface WithdrawalTransport {
    /** The current rate for [currency], or null when there is none. */
    fun rate(currency: CurrencyCode): Rate?

    /** Reloads balances from the server. False when the reload failed or ran out of time. */
    suspend fun refreshBalances(): Boolean

    /** The balances, valued in [rate]'s currency, and the flat fee there. */
    fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs?

    /** Dollars held now, in USD micros. */
    fun dollarsUsdMicros(): Long

    /**
     * What [leg] sells, priced at [rate]. A leg that isn't partial sells every quark held, so the
     * source leaves no dust.
     */
    suspend fun priceSell(leg: WithdrawalLeg, rate: Rate): Result<VerifiedFiat>

    /** Submits a sell of [amount] of [from] into Dollars, under the given ids. */
    suspend fun sell(
        owner: AccountCluster,
        from: Mint,
        amount: VerifiedFiat,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
    ): Result<Unit>

    /**
     * [amountMicros] of [rate]'s currency as Dollars, converted at [rate] with no cap, and the flat
     * fee. Fails with [ComputeVerifiedFiatError.StaleRate] when the rate can't be verified.
     */
    suspend fun priceWithdrawal(amountMicros: Long, rate: Rate, flatFeeUsdMicros: Long): Result<PricedWithdrawal>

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
     * Funds [swapId], which the server holds CREATED, under the funding id and amount it recorded,
     * paid from [from]. Never starts the swap again. False when the pending list no longer has it
     * CREATED. An intent the server already has counts as funded.
     */
    suspend fun fundCreated(owner: AccountCluster, swapId: SwapId, from: Mint, rate: Rate): Result<Boolean>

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
) : WithdrawalTransport {

    override fun rate(currency: CurrencyCode): Rate? = exchange.rateFor(currency)

    override suspend fun refreshBalances(): Boolean =
        withTimeoutOrNull(PAY_PATH_DEADLINE) { tokenCoordinator.refresh() } ?: false

    override fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs? =
        funding.inputs(rate, flatFeeUsdMicros)

    override fun dollarsUsdMicros(): Long = tokenCoordinator.currentBalance(Mint.usdf).quarks

    override suspend fun priceSell(leg: WithdrawalLeg, rate: Rate): Result<VerifiedFiat> {
        val from = tokenCoordinator.cachedToken(Mint(leg.source))
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(leg.source))
        if (!leg.partial) {
            val held = bounded("reading held quarks") {
                Result.success(tokenCoordinator.heldQuarksForToken(from.address).first())
            }.getOrElse { return Result.failure(it) }
                ?: return Result.failure(WithdrawalTransportError.Unsettled(leg.source))
            return bounded("pricing a sell") { verifiedFiatCalculator.computeForQuarks(held, from, rate) }
        }
        return bounded("pricing a sell") {
            verifiedFiatCalculator.compute(
                amount = Fiat(leg.soldMicros, rate.currency),
                token = from,
                balance = tokenCoordinator.balanceForToken(from),
                rate = rate,
                trace = false,
            )
        }
    }

    override suspend fun sell(
        owner: AccountCluster,
        from: Mint,
        amount: VerifiedFiat,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
    ): Result<Unit> {
        val token = tokenCoordinator.cachedToken(from)
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(from.toString()))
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

    override suspend fun priceWithdrawal(amountMicros: Long, rate: Rate, flatFeeUsdMicros: Long): Result<PricedWithdrawal> {
        // No balance cap: a capped price would send less than the user reviewed without saying so.
        // The executor checks the result against the Dollars held instead.
        val amount = bounded("pricing the withdrawal") {
            verifiedFiatCalculator.compute(
                amount = Fiat(amountMicros, rate.currency),
                token = Token.usdf,
                balance = null,
                rate = rate,
                trace = false,
            )
        }.getOrElse { return Result.failure(it) }
        // The send needs a verified state; without one the controller refuses after the swipe.
        if (amount.verifiedState == null) return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val fee = LocalFiat.fromUsd(Fiat(flatFeeUsdMicros, CurrencyCode.USD), rate, Mint.usdf)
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
        bounded("getSwap") { swaps.getSwap(swapId, owner.authority.keyPair) }.map(::view)

    override suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>> =
        pending(owner).map { list -> list.map(::view) }

    override suspend fun fundCreated(owner: AccountCluster, swapId: SwapId, from: Mint, rate: Rate): Result<Boolean> {
        val recorded = pending(owner).getOrElse { return Result.failure(it) }
            .firstOrNull { it.swapId == swapId && it.state == SwapState.CREATED }
            ?.verifiedMetadata
        val fundingId = (recorded?.fundingSource as? SwapFundingSource.SubmitIntent)?.id
        if (recorded == null || fundingId == null) return Result.success(false)
        val token = if (from == Mint.usdf) Token.usdf else tokenCoordinator.cachedToken(from)
            ?: return Result.failure(WithdrawalTransportError.UnknownCurrency(from.toString()))
        val quarks = recorded.swapAmount.quarks + (recorded.feeAmount?.quarks ?: 0L)
        val amount = bounded("pricing a recorded swap") { verifiedFiatCalculator.computeForQuarks(quarks, token, rate) }
            .getOrElse { return Result.failure(it) }
        return bounded("funding a recorded swap") { transactions.fundSwap(owner, token, amount, fundingId) }
            .map { true }
            .recoverCatching { error ->
                if ((error as? SubmitIntentError.StaleState)?.isIntentAlreadyExists == true) true else throw error
            }
    }

    override suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView> =
        bounded("polling a swap", POLL_BUDGET + PAY_PATH_DEADLINE) {
            transactions.pollSwapForState(swapId, owner, SwapState.FINALIZED)
        }.map(::view)

    private suspend fun pending(owner: AccountCluster): Result<List<SwapMetadata>> =
        bounded("getPendingSwaps") { swaps.getPendingSwaps(owner.authority.keyPair) }
            .recoverCatching { error -> if (error is GetPendingSwapsError.NotFound) emptyList() else throw error }

    private fun view(swap: SwapMetadata): SwapView {
        val stable = swap.verifiedMetadata as? VerifiedSwapMetadata.StableCoin
        val withdrawal = stable?.takeIf { it.fromMint == Mint.usdf && it.toMint == Mint.usdc }
        return SwapView(id = swap.swapId, state = swap.state, withdrawalTo = withdrawal?.destinationOwner)
    }

    private companion object {
        /** [TransactionOperations.pollSwapForState]'s default attempts times its interval. */
        val POLL_BUDGET = 90.seconds
    }
}
