package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.TimeoutException
import kotlin.math.roundToLong

/**
 * A server and wallet in memory. Balances are USD micros by mint; the display rate converts them.
 * Each submit takes the next [Submit] script for its kind (default [Submit.Accept]), and each swap it
 * creates settles by its [Await] when the executor waits on it.
 */
class FakeWithdrawalTransport : WithdrawalTransport {

    enum class Await { Finalize, Fail, Hang }

    sealed interface Submit {
        /** The server takes the swap, funded, and answers. */
        data class Accept(val await: Await = Await.Finalize) : Submit

        /** No answer reaches the client. [landed] says whether the server took the swap. */
        data class Unanswered(val landed: Boolean, val await: Await = Await.Finalize) : Submit

        /** The server refuses before starting the swap. */
        data class Refuse(val error: Throwable) : Submit

        /** The server started the swap but its funding failed, leaving it CREATED. */
        data class LeftCreated(val error: Throwable, val await: Await = Await.Finalize) : Submit
    }

    data class FakeSwap(
        val id: SwapId,
        var state: SwapState,
        val from: Mint,
        val usdMicros: Long,
        val withdrawalTo: PublicKey?,
        var await: Await,
    )

    var rate: Rate? = Rate(1.0, CurrencyCode.USD)
    var refreshSucceeds = true

    /** USD micros held, by mint. */
    val balances = linkedMapOf<Mint, Long>()

    /** Sell fee by mint, for the planner; 0 keeps the arithmetic exact. */
    val sellFeeBps = mutableMapOf<Mint, Int>()

    /** Converted Dollars that show only after this many more balance reloads. */
    var dollarsLagRefreshes = 0
    private var pendingDollars = 0L

    val sellScripts = ArrayDeque<Submit>()
    val withdrawScripts = ArrayDeque<Submit>()

    /** Fails the next pricing of a sell from this mint. */
    val priceSellErrors = mutableMapOf<Mint, Throwable>()

    /** Prices a sell from this mint at this native amount, ignoring the leg. */
    val priceSellOverrides = mutableMapOf<Mint, Long>()
    var priceWithdrawalError: Throwable? = null
    var swapLookupError: Throwable? = null
    var pendingLookupError: Throwable? = null

    val swaps = linkedMapOf<SwapId, FakeSwap>()

    /** Swaps on the server this client never recorded. */
    val foreignPending = mutableListOf<SwapView>()

    /** What happened, in order: price, sell, final, fail, refresh, withdraw, fund. */
    val events = mutableListOf<String>()

    /** Holds [withdraw] until completed, to overlap a second swipe with the first. */
    var withdrawGate: CompletableDeferred<Unit>? = null

    /**
     * Holds [sell]'s answer after the server has the swap. Awaited inside runCatching, as the
     * controllers wrap their calls, so a cancelled swipe sees a failed Result, not a throw.
     */
    var sellGate: CompletableDeferred<Unit>? = null

    val sells = mutableListOf<SellCall>()
    val withdrawals = mutableListOf<WithdrawCall>()
    val funded = mutableListOf<SwapId>()
    var priceSellCalls = 0

    data class SellCall(val from: Mint, val usdMicros: Long, val nativeMicros: Long, val swapId: SwapId, val fundingIntentId: List<Byte>)
    data class WithdrawCall(
        val usdMicros: Long,
        val nativeMicros: Long,
        val currency: CurrencyCode,
        val feeUsdMicros: Long,
        val destinationOwner: PublicKey,
        val swapId: SwapId,
        val fundingIntentId: List<Byte>,
    )

    var dollars: Long
        get() = balances[Mint.usdf] ?: 0L
        set(value) {
            balances[Mint.usdf] = value
        }

    override fun rate(currency: CurrencyCode): Rate? = rate?.takeIf { it.currency == currency }

    override suspend fun refreshBalances(): Boolean {
        events += "refresh"
        if (!refreshSucceeds) return false
        if (dollarsLagRefreshes > 0) {
            dollarsLagRefreshes--
        } else if (pendingDollars > 0) {
            dollars += pendingDollars
            pendingDollars = 0
        }
        return true
    }

    override fun inputs(rate: Rate, flatFeeUsdMicros: Long): WithdrawalFundingInputs? = WithdrawalFundingInputs(
        currency = rate.currency,
        minorDigits = 2,
        flatFeeMicros = local(flatFeeUsdMicros, rate),
        balances = balances.filterValues { it > 0 }.map { (mint, usd) ->
            WithdrawalBalance(mint.base58(), local(usd, rate), if (mint == Mint.usdf) null else sellFeeBps[mint] ?: 0)
        },
    )

    override fun dollarsUsdMicros(): Long = dollars

    override suspend fun priceSell(leg: WithdrawalLeg, rate: Rate): Result<VerifiedFiat> {
        priceSellCalls++
        events += "price"
        val mint = Mint(leg.source)
        priceSellErrors.remove(mint)?.let { return Result.failure(it) }
        val native = priceSellOverrides[mint] ?: if (leg.partial) leg.soldMicros else null
        if (native == null) {
            // A whole balance is priced from its held quarks, as the production adapter does.
            val held = balances[mint] ?: 0L
            return Result.success(VerifiedFiat(localFiat(held, local(held, rate), rate, mint)))
        }
        return Result.success(VerifiedFiat(localFiat(usd(native, rate), native, rate, mint)))
    }

    override suspend fun sell(owner: AccountCluster, from: Mint, amount: VerifiedFiat, swapId: SwapId, fundingIntentId: List<Byte>): Result<Unit> {
        val usd = amount.localFiat.underlyingTokenAmount.quarks
        events += "sell"
        sells += SellCall(from, usd, amount.localFiat.nativeAmount.quarks, swapId, fundingIntentId)
        val result = submit(sellScripts, swapId, from, usd, null)
        sellGate?.let { gate -> runCatching { gate.await() }.onFailure { return Result.failure(it) } }
        return result
    }

    override suspend fun priceWithdrawal(amountMicros: Long, rate: Rate, flatFeeUsdMicros: Long): Result<PricedWithdrawal> {
        priceWithdrawalError?.let { return Result.failure(it) }
        val amount = VerifiedFiat(localFiat(usd(amountMicros, rate), amountMicros, rate, Mint.usdf))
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
    ): Result<Unit> {
        withdrawGate?.await()
        events += "withdraw"
        withdrawals += WithdrawCall(
            usdMicros = priced.usdMicros,
            nativeMicros = priced.amount.localFiat.nativeAmount.quarks,
            currency = priced.amount.localFiat.nativeAmount.currencyCode,
            feeUsdMicros = priced.fee.underlyingTokenAmount.quarks,
            destinationOwner = destinationOwner,
            swapId = swapId,
            fundingIntentId = fundingIntentId,
        )
        return submit(withdrawScripts, swapId, Mint.usdf, priced.usdMicros, destinationOwner)
    }

    private fun submit(scripts: ArrayDeque<Submit>, swapId: SwapId, from: Mint, usd: Long, to: PublicKey?): Result<Unit> {
        // A swap the server already holds under this id is not started twice.
        if (swaps.containsKey(swapId)) return Result.success(Unit)
        return when (val script = scripts.removeFirstOrNull() ?: Submit.Accept()) {
            is Submit.Accept -> {
                swaps[swapId] = FakeSwap(swapId, SwapState.FUNDED, from, usd, to, script.await)
                Result.success(Unit)
            }
            is Submit.Unanswered -> {
                if (script.landed) swaps[swapId] = FakeSwap(swapId, SwapState.FUNDED, from, usd, to, script.await)
                Result.failure(TimeoutException("no answer"))
            }
            is Submit.Refuse -> Result.failure(script.error)
            is Submit.LeftCreated -> {
                swaps[swapId] = FakeSwap(swapId, SwapState.CREATED, from, usd, to, script.await)
                Result.failure(script.error)
            }
        }
    }

    override suspend fun swap(owner: AccountCluster, swapId: SwapId): Result<SwapView> {
        swapLookupError?.let { return Result.failure(it) }
        val swap = swaps[swapId] ?: return Result.failure(GetSwapError.NotFound())
        return Result.success(swap.view())
    }

    override suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>> {
        pendingLookupError?.let { return Result.failure(it) }
        val ours = swaps.values.filter { it.state !in ENDED }.map { it.view() }
        return Result.success(ours + foreignPending)
    }

    override suspend fun fundCreated(owner: AccountCluster, swapId: SwapId, from: Mint, rate: Rate): Result<Boolean> {
        val swap = swaps[swapId] ?: return Result.success(false)
        if (swap.state != SwapState.CREATED) return Result.success(false)
        funded += swapId
        events += "fund"
        swap.state = SwapState.FUNDED
        return Result.success(true)
    }

    override suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView> {
        val swap = swaps[swapId] ?: return Result.failure(SwapError.Timeout())
        if (swap.state == SwapState.CREATED) return Result.failure(SwapError.Timeout())
        when (swap.state) {
            SwapState.FINALIZED -> return Result.success(swap.view())
            SwapState.FAILED, SwapState.CANCELLED -> return Result.failure(SwapError.Terminal(swap.state))
            else -> Unit
        }
        return when (swap.await) {
            Await.Finalize -> {
                settle(swap)
                Result.success(swap.view())
            }
            Await.Fail -> {
                events += "fail"
                swap.state = SwapState.FAILED
                Result.failure(SwapError.Terminal(SwapState.FAILED))
            }
            Await.Hang -> Result.failure(SwapError.Timeout())
        }
    }

    /** Finalises [swapId] on the server, as if it landed while the app was away. */
    fun finalize(swapId: SwapId) = settle(swaps.getValue(swapId))

    fun fail(swapId: SwapId) {
        swaps.getValue(swapId).state = SwapState.FAILED
    }

    private fun settle(swap: FakeSwap) {
        if (swap.state == SwapState.FINALIZED) return
        events += "final"
        swap.state = SwapState.FINALIZED
        if (swap.withdrawalTo != null) {
            dollars -= swap.usdMicros
        } else {
            balances[swap.from] = (balances[swap.from] ?: 0L) - swap.usdMicros
            if (dollarsLagRefreshes > 0) pendingDollars += swap.usdMicros else dollars += swap.usdMicros
        }
    }

    private fun FakeSwap.view() = SwapView(id, state, withdrawalTo)

    companion object {
        private val ENDED = setOf(SwapState.FINALIZED, SwapState.FAILED, SwapState.CANCELLED)

        fun local(usdMicros: Long, rate: Rate): Long = (usdMicros * rate.fx).roundToLong()

        fun usd(localMicros: Long, rate: Rate): Long = (localMicros / rate.fx).roundToLong()

        fun localFiat(usd: Long, native: Long, rate: Rate, mint: Mint) = LocalFiat(
            underlyingTokenAmount = Fiat(usd, CurrencyCode.USD),
            nativeAmount = Fiat(native, rate.currency),
            rate = rate,
            mint = mint,
        )
    }
}

class InMemoryWithdrawalStore : WithdrawalStore {
    var current: WithdrawalAttempt? = null
    var putSucceeds = true
    val history = mutableListOf<WithdrawalAttempt>()

    override suspend fun attempt(): WithdrawalAttempt? = current

    override suspend fun put(attempt: WithdrawalAttempt): Boolean {
        if (!putSucceeds) return false
        current = attempt
        history += attempt
        return true
    }

    override suspend fun finish(startedAtMillis: Long): Boolean {
        if (current?.startedAtMillis != startedAtMillis) return false
        current = null
        return true
    }
}
