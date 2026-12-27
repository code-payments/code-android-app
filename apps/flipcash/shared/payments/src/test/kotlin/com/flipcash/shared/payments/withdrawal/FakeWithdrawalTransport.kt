package com.flipcash.shared.payments.withdrawal

import com.flipcash.libs.currency.math.CurveTestInitializer
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.HolderMetrics
import com.getcode.opencode.model.financial.LaunchpadMetadata
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

private val curves by lazy { CurveTestInitializer.initialize() }

private val key = PublicKey.fromBase58("11111111111111111111111111111111")

/** 5,000,050 tokens. */
internal const val SUPPLY = 50_000_500_000_000_000L

internal const val DECIMALS = 10

internal fun launchpadToken(mint: Mint, supply: Long = SUPPLY, feeBps: Int = 0): Token = MintMetadata(
    address = mint,
    decimals = DECIMALS,
    name = "TestCoin",
    symbol = "TEST",
    createdAt = null,
    description = "",
    imageUrl = "",
    vmMetadata = VmMetadata(vm = key, authority = key, lockDurationInDays = 21),
    launchpadMetadata = LaunchpadMetadata(
        currencyConfig = key,
        liquidityPool = key,
        seed = key,
        authority = key,
        mintVault = key,
        coreMintVault = key,
        currentCirculatingSupplyQuarks = supply,
        sellFeeBps = feeBps,
        price = Fiat(fiat = 0.01),
        marketCap = Fiat(fiat = 10000.0),
    ),
    billCustomizations = null,
    socialLinks = emptyList(),
    holderMetrics = HolderMetrics.None,
)

/**
 * A server in memory. It holds token quarks and Dollars, and its account list can trail a sale's
 * Dollars, though its vaults never do: they are tracked and locked unless [vaultError] says otherwise. A call
 * that moves money keeps the transport's contract on the signed-in account. Sells price on the real curve: a
 * token is worth nothing like its quark count, which is what the first version of this fake hid.
 */
class FakeWithdrawalTransport(var account: String?) : WithdrawalTransport {

    /** How a started swap ends when it is waited on. */
    enum class Await { Finalize, Fail, Hang }

    /** How the server answers one start. */
    sealed interface Submit {
        data class Accept(val await: Await = Await.Finalize) : Submit

        /** The start timed out; [landed] says whether the server has it. */
        data class Unanswered(val landed: Boolean, val await: Await = Await.Finalize) : Submit

        data class Refuse(val error: Throwable) : Submit

        /** StartSwap succeeded and its funding, once signed, didn't. */
        data class LeftCreated(val error: Throwable, val await: Await = Await.Finalize) : Submit

        /** StartSwap reached the server and its answer didn't come back, so its funding was never signed. */
        data object StartUnanswered : Submit

        /** The start timed out for its caller and is still on its way: [arrives] is it reaching the server. */
        data object Late : Submit
    }

    class FakeSwap(var view: SwapView, val netUsdMicros: Long, var await: Await)

    class Pool(val mint: Mint, var supply: Long, var feeBps: Int) {
        val token: Token get() = launchpadToken(mint, supply, feeBps)
        val market: SellMarket get() = SellMarket(supply, DECIMALS, feeBps)
    }

    data class Sold(
        val account: String,
        val from: Mint,
        val quarks: Long,
        val swapId: SwapId,
        val fundingIntentId: List<Byte>,
    )

    data class Withdrawn(
        val account: String,
        val grossUsdMicros: Long,
        val feeUsdMicros: Long,
        val destination: PublicKey,
        val destinationOwner: PublicKey,
        val swapId: SwapId,
        val fundingIntentId: List<Byte>,
    )

    /** What is left of a [Submit.Late]: the server takes the start, and its funding is signed if that is allowed. */
    var arrives: suspend () -> Result<Unit> = { error("nothing is on its way") }

    var verifiedRate: Rate? = Rate(1.0, CurrencyCode.USD)
    /** Null while the server's flags haven't loaded. */
    var fee: Long? = 500_000L
    var refreshSucceeds = true

    val pools = linkedMapOf<Mint, Pool>()
    val serverTokens = linkedMapOf<Mint, Long>()
    var serverDollars = 0L

    /** What the account list shows, which follows [serverDollars] unless a sale [lag]s. */
    var shownDollars = 0L

    /** Mints the server leaves out of its account list. */
    val omitted = mutableSetOf<Mint>()

    /** How many reads after a sale settles still show the Dollars from before it. */
    var lagAfterSale = 0
    var lag = 0

    /**
     * How many vault reads after a sale settles still show the Dollars from before it. Unlike [lagAfterSale], which
     * only delays the account list, this delays the read the executor proves and re-checks a sale by. Every
     * [vaults] call counts, including the one that proves the sale.
     */
    var vaultLagAfterSale = 0
    private var vaultLag = 0
    private var vaultDollars = 0L

    /** How many times the vaults were read. */
    var vaultReads = 0
        private set

    /** The vaults catch up: the next read shows the server's Dollars. */
    fun settleVaults() {
        vaultLag = 0
    }

    /** The next [reads] vault reads show [usdMicros] in Dollars, whatever the server holds. */
    fun staleVaults(usdMicros: Long, reads: Int) {
        vaultDollars = usdMicros
        vaultLag = reads
    }

    /** What a sale pays above or below its quote. */
    var proceedsDelta = 0L

    val sellScripts = ArrayDeque<Submit>()
    val withdrawScripts = ArrayDeque<Submit>()
    /** Why the server's vaults can't be used, when they can't. */
    var vaultError: Throwable? = null
    val priceSellErrors = mutableMapOf<Mint, Throwable>()
    var priceWithdrawalError: Throwable? = null
    var fundError: Throwable? = null

    /** The replica behind each lookup hasn't seen the swap yet. */
    var getSwapMissing = false
    var pendingMissing = false
    var swapLookupError: Throwable? = null
    var pendingLookupError: Throwable? = null
    /** Pending swaps the server lists to every asker, whichever account asks. */
    val foreignPending = mutableListOf<SwapView>()

    /** Pending swaps the server lists only to the account in the key, as the signed request scopes them. */
    val pendingByAccount = mutableMapOf<String, MutableList<SwapView>>()

    /** The account each pending-swaps read was signed for, in call order. */
    val pendingReaders = mutableListOf<String>()

    val swaps = linkedMapOf<SwapId, FakeSwap>()
    val sells = mutableListOf<Sold>()
    val withdrawals = mutableListOf<Withdrawn>()
    val funded = mutableListOf<List<Byte>>()
    val events = mutableListOf<String>()
    private val started = mutableSetOf<SwapId>()

    /** Runs in a sell, send or funding just before its approved terms and the signed-in account are checked. */
    var onDispatch: suspend () -> Unit = {}
    var onSell: suspend () -> Unit = {}
    var onWithdraw: suspend () -> Unit = {}
    var onRefresh: suspend () -> Unit = {}
    var onPriceSell: suspend () -> Unit = {}
    var onAwait: suspend () -> Unit = {}

    /** Runs as a pending-swaps read goes out, before the server answers it. */
    var onPending: suspend () -> Unit = {}

    /** Runs as a status read of one swap goes out, before the server answers it. */
    var onSwapRead: suspend () -> Unit = {}

    /** Runs as a vault request goes out, before the server reads anything for it. */
    var onVaults: suspend () -> Unit = {}

    init {
        curves
    }

    /** Gives the server the fewest quarks of [mint] worth at least [usdMicros] before the sell fee. */
    fun hold(mint: Mint, usdMicros: Long, feeBps: Int = 0, supply: Long = SUPPLY): Long {
        val token = launchpadToken(mint, supply, feeBps)
        var low = 1L
        var high = supply
        while (low < high) {
            val mid = low + (high - low) / 2
            if (Fiat.tokenBalance(mid, token, supply).quarks >= usdMicros) high = mid else low = mid + 1
        }
        pools[mint] = Pool(mint, supply, feeBps)
        serverTokens[mint] = low
        return low
    }

    override fun activeAccount(): String? = account

    override fun isSignedIn(owner: AccountCluster): Boolean = account == owner.withdrawalAccount

    override suspend fun rate(currency: CurrencyCode): Rate? = verifiedRate?.takeIf { it.currency == currency }

    override suspend fun feeUsdMicros(): Long? = fee

    override suspend fun holdings(owner: AccountCluster): Result<WithdrawalHoldings> {
        onRefresh()
        events += "refresh"
        if (!refreshSucceeds) return Result.failure(WithdrawalTransportError.UnusableAccounts("scripted"))
        if (lag > 0) {
            if (lag != Int.MAX_VALUE) lag--
        } else {
            shownDollars = serverDollars
        }
        return Result.success(WithdrawalHoldings(serverTokens + (Mint.usdf to shownDollars) - omitted))
    }

    /** Always the server's own figures: it credits a sale before it calls it finalised. */
    override suspend fun vaults(
        owner: AccountCluster,
        mints: Set<Mint>,
        readOnly: Boolean,
    ): Result<Map<Mint, Long>> {
        onVaults()
        events += "vaults"
        vaultError?.let { return Result.failure(it) }
        vaultReads++
        if (vaultLag > 0) {
            if (vaultLag != Int.MAX_VALUE) vaultLag--
        } else {
            vaultDollars = serverDollars
        }
        val held = serverTokens + (Mint.usdf to vaultDollars) - omitted
        (mints - held.keys).firstOrNull()?.let {
            return Result.failure(WithdrawalTransportError.UnusableAccounts("$it isn't listed"))
        }
        return Result.success(held.filterKeys { it in mints })
    }

    override suspend fun priceSell(from: Mint, quarks: Long, rate: Rate): Result<PricedSell> {
        events += "price"
        onPriceSell()
        return priced(from, quarks, rate)
    }

    private fun priced(from: Mint, quarks: Long, rate: Rate): Result<PricedSell> {
        priceSellErrors[from]?.let { return Result.failure(it) }
        if (rate != verifiedRate) return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val pool = pools.getValue(from)
        val native = Fiat.tokenBalance(quarks, pool.token, pool.supply).convertingTo(rate)
        if (!native.hasDisplayableValue) return Result.failure(ComputeVerifiedFiatError.AmountBelowMinimum())
        val net = WithdrawalSellSizing.netUsdMicros(quarks, pool.market)
            ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val amount = LocalFiat(
            underlyingTokenAmount = Fiat(quarks, CurrencyCode.USD),
            nativeAmount = native,
            mint = from,
            rate = rate,
        )
        val sold = pool.market.soldUsdMicros(quarks) ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        return Result.success(PricedSell(VerifiedFiat(amount), quarks, sold, net, pool.market))
    }

    override suspend fun sell(
        owner: AccountCluster,
        sell: ApprovedSell,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit> {
        refusal(owner, sell, willSign)?.let { return Result.failure(it) }
        val from = sell.from
        val quarks = sell.quarks
        events += "sell"
        check(started.add(swapId)) { "swap started twice" }
        check(quarks <= (serverTokens[from] ?: 0L)) { "oversold" }
        sells += Sold(owner.withdrawalAccount, from, quarks, swapId, fundingIntentId)
        onSell()
        val net = WithdrawalSellSizing.netUsdMicros(quarks, pools.getValue(from).market)!!
        val view = SwapView(swapId, SwapState.FUNDED, null, from, Mint.usdf, fundingIntentId, quarks, 0, reserve = true)
        return answer(sellScripts.removeFirstOrNull() ?: Submit.Accept(), view, net, mayFund)
    }

    override suspend fun priceWithdrawal(send: ApprovedSend): Result<PricedWithdrawal> {
        priceWithdrawalError?.let { return Result.failure(it) }
        if (send.rate != verifiedRate) return Result.failure(ComputeVerifiedFiatError.StaleRate())
        fun dollars(micros: Long) = LocalFiat.fromUsd(Fiat(micros, CurrencyCode.USD), send.rate, Mint.usdf)
        val gross = dollars(send.grossUsdMicros).copy(nativeAmount = Fiat(send.amountMicros, send.rate.currency))
        return Result.success(PricedWithdrawal(VerifiedFiat(gross), dollars(send.feeUsdMicros)))
    }

    override suspend fun withdraw(
        owner: AccountCluster,
        send: ApprovedSend,
        destination: PublicKey,
        destinationOwner: PublicKey,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
    ): Result<Unit> {
        refusal(owner, send)?.let { return Result.failure(it) }
        val gross = send.grossUsdMicros
        val fee = send.feeUsdMicros
        events += "withdraw"
        check(started.add(swapId)) { "swap started twice" }
        check(gross <= serverDollars) { "sent more Dollars than held" }
        withdrawals += Withdrawn(
            owner.withdrawalAccount, gross, fee, destination, destinationOwner, swapId, fundingIntentId,
        )
        onWithdraw()
        val view = SwapView(
            swapId, SwapState.FUNDED, destinationOwner, Mint.usdf, Mint.usdc, fundingIntentId, gross - fee, fee,
        )
        return answer(withdrawScripts.removeFirstOrNull() ?: Submit.Accept(), view, gross, mayFund)
    }

    /** Why [debit] isn't sent: what [WithdrawalTransport] promises to check as a request goes out. */
    private suspend fun refusal(
        owner: AccountCluster,
        debit: ApprovedDebit,
        willSign: suspend (PricedSell) -> Boolean = { true },
    ): WithdrawalTransportError? {
        stopped(owner, changed(debit))?.let { return it }
        if (debit !is ApprovedSell) return null
        val sale = priced(debit.from, debit.quarks, debit.rate).getOrThrow()
        if (!willSign(sale)) return WithdrawalTransportError.NotKept()
        return stopped(owner, null)
    }

    private suspend fun changed(debit: ApprovedDebit): Throwable? = try {
        onDispatch()
        val current = fee
        when {
            current == null -> WithdrawalError.FeeUnavailable()
            current != debit.feeUsdMicros -> WithdrawalError.FeeChanged(debit.feeUsdMicros, current)
            debit is ApprovedSell -> {
                val prices = debit.unsold.mapValues { (mint, quarks) -> priced(mint, quarks, debit.rate) }
                prices.values.firstNotNullOfOrNull { it.exceptionOrNull() }
                    ?: debit.mismatch(prices.mapValues { it.value.getOrThrow() })
            }
            debit is ApprovedSend -> priceWithdrawal(debit).exceptionOrNull()
            else -> null
        }
    } catch (cancelled: CancellationException) {
        cancelled
    }

    private suspend fun stopped(owner: AccountCluster, changed: Throwable?): WithdrawalTransportError? = when {
        changed != null -> WithdrawalTransportError.NotDispatched(changed)
        !currentCoroutineContext().isActive ->
            WithdrawalTransportError.NotDispatched(CancellationException("cancelled at dispatch"))
        account != owner.withdrawalAccount -> WithdrawalTransportError.AccountChanged()
        else -> null
    }

    private suspend fun answer(script: Submit, view: SwapView, net: Long, mayFund: suspend () -> Boolean): Result<Unit> {
        /** The server takes the start. Its funding is signed only once [mayFund] has said so. */
        suspend fun start(await: Await, funded: Boolean = true): Result<Unit> {
            val swap = FakeSwap(view.copy(state = SwapState.CREATED), net, await)
            swaps[view.id] = swap
            if (!mayFund()) return Result.failure(SubmitIntentError.Withheld())
            if (funded) swap.view = view
            return Result.success(Unit)
        }
        return when (script) {
            is Submit.Accept -> start(script.await)
            is Submit.Unanswered -> {
                if (script.landed) start(script.await).onFailure { return Result.failure(it) }
                Result.failure(SwapError.Timeout())
            }

            is Submit.Refuse -> Result.failure(script.error)
            is Submit.LeftCreated -> start(script.await, funded = false).mapCatching { throw script.error }
            Submit.StartUnanswered -> {
                swaps[view.id] = FakeSwap(view.copy(state = SwapState.CREATED), net, Await.Finalize)
                Result.failure(SwapError.Timeout())
            }

            Submit.Late -> {
                arrives = { start(Await.Finalize) }
                Result.failure(SwapError.Timeout())
            }
        }
    }

    override suspend fun swap(owner: AccountCluster, swapId: SwapId): Result<SwapView> {
        events += "swap"
        onSwapRead()
        swapLookupError?.let { return Result.failure(it) }
        val found = swaps[swapId]?.view?.takeUnless { getSwapMissing }
        return found?.let { Result.success(it) } ?: Result.failure(GetSwapError.NotFound())
    }

    override suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>> {
        events += "pending"
        pendingReaders += owner.withdrawalAccount
        onPending()
        pendingLookupError?.let { return Result.failure(it) }
        val own = if (pendingMissing) emptyList() else swaps.values.map { it.view }.filter { it.state !in TERMINAL }
        return Result.success(own + foreignPending + pendingByAccount[owner.withdrawalAccount].orEmpty())
    }

    override suspend fun fund(
        owner: AccountCluster,
        debit: ApprovedDebit,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit> {
        refusal(owner, debit, willSign)?.let { return Result.failure(it) }
        events += "fund"
        if (!mayFund()) return Result.failure(SubmitIntentError.Withheld())
        fundError?.let { return Result.failure(it) }
        val swap = swaps.values.single { it.view.fundingIntentId == fundingIntentId }
        check(swap.view.state == SwapState.CREATED) { "funded a ${swap.view.state} swap" }
        swap.view = swap.view.copy(state = SwapState.FUNDED)
        funded += fundingIntentId
        return Result.success(Unit)
    }

    override suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView> {
        events += "await"
        onAwait()
        val swap = swaps[swapId] ?: return Result.failure(SwapError.Timeout())
        when (swap.view.state) {
            SwapState.FAILED, SwapState.CANCELLED -> return Result.failure(SwapError.Terminal(swap.view.state))
            SwapState.FINALIZED -> return Result.success(swap.view)
            SwapState.CREATED -> return Result.failure(SwapError.Timeout())
            else -> Unit
        }
        return when (swap.await) {
            Await.Hang -> Result.failure(SwapError.Timeout())
            Await.Fail -> {
                fail(swapId)
                Result.failure(SwapError.Terminal(SwapState.FAILED))
            }

            Await.Finalize -> {
                finalize(swapId)
                Result.success(swap.view)
            }
        }
    }

    /** Settles [id] on the server. */
    fun finalize(id: SwapId) {
        val swap = swaps.getValue(id)
        if (swap.view.state == SwapState.FINALIZED) return
        val from = swap.view.from!!
        if (from == Mint.usdf) {
            serverDollars -= swap.view.swapQuarks + swap.view.feeQuarks
        } else {
            serverTokens[from] = serverTokens.getValue(from) - swap.view.swapQuarks
            if (vaultLagAfterSale > 0) {
                // What the vaults show until the lag runs out: the Dollars from before this sale.
                vaultDollars = serverDollars
                vaultLag = vaultLagAfterSale
            }
            serverDollars += swap.netUsdMicros + proceedsDelta
            lag = lagAfterSale
        }
        swap.view = swap.view.copy(state = SwapState.FINALIZED)
    }

    fun fail(id: SwapId) {
        val swap = swaps.getValue(id)
        swap.view = swap.view.copy(state = SwapState.FAILED)
    }

    private companion object {
        val TERMINAL = setOf(SwapState.FINALIZED, SwapState.FAILED, SwapState.CANCELLED)
    }
}

/** The store's contract without a file. */
class InMemoryWithdrawalStore : WithdrawalStore {
    val attempts = mutableMapOf<String, WithdrawalAttempt>()
    val results = mutableMapOf<String, List<WithdrawalResult>>()
    var unreadable: Throwable? = null
    var failWrites = false
    var lagSales: List<WithdrawalLagSale> = emptyList()

    /** Runs before a write of the attempt, and [afterReplace] once it is kept. */
    var onReplace: suspend (WithdrawalAttempt) -> Unit = {}
    var afterReplace: suspend (WithdrawalAttempt) -> Unit = {}

    /** Runs once a result is kept, before whoever finished it hears so. */
    var afterFinish: suspend (WithdrawalResult) -> Unit = {}

    override suspend fun read(account: String): StoredWithdrawal =
        unreadable?.let { StoredWithdrawal.Unreadable(it) }
            ?: StoredWithdrawal.Available(attempts[account], results[account].orEmpty(), lagSales)

    override suspend fun replace(
        account: String,
        expected: WithdrawalAttempt?,
        next: WithdrawalAttempt,
        lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale>,
    ): Boolean {
        onReplace(next)
        if (failWrites || unreadable != null || next.authorization.account != account) return false
        attempts[account] = StoredWithdrawal.Available(attempts[account], emptyList()).replacing(expected, next) ?: return false
        lagSales = lag(lagSales)
        afterReplace(next)
        return true
    }

    override suspend fun allowFunding(account: String, attempt: WithdrawalAttempt): Boolean =
        change(account) { it.allowingFunding(attempt) } != null

    override suspend fun letGo(account: String, attempt: WithdrawalAttempt): WithdrawalAttempt? =
        change(account) { it.lettingGo(attempt) }

    private fun change(account: String, next: (StoredWithdrawal.Available) -> WithdrawalAttempt?): WithdrawalAttempt? {
        if (failWrites || unreadable != null) return null
        return next(StoredWithdrawal.Available(attempts[account], emptyList()))?.also { attempts[account] = it }
    }

    override suspend fun replaceLag(
        account: String,
        expected: List<WithdrawalLagSale>,
        next: List<WithdrawalLagSale>,
    ): Boolean {
        if (failWrites || unreadable != null || lagSales != expected) return false
        lagSales = next
        return true
    }

    override suspend fun finish(
        account: String,
        expected: WithdrawalAttempt?,
        result: WithdrawalResult,
        lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale>,
    ): Boolean {
        if (failWrites || unreadable != null || result.authorization.account != account) return false
        val kept = results[account].orEmpty()
        if (!StoredWithdrawal.Available(attempts[account], kept).accepts(expected, result)) return false
        attempts -= account
        results[account] = kept + result
        lagSales = lag(lagSales)
        afterFinish(result)
        return true
    }

    override suspend fun mark(
        account: String,
        authorizationId: String,
        startedAtMillis: Long,
        delivery: WithdrawalDelivery,
    ): Boolean {
        if (failWrites || unreadable != null) return false
        val kept = results[account].orEmpty()
        val index = kept.indexOfFirst { it.answers(authorizationId, startedAtMillis) && !it.reached(delivery) }
        if (index < 0) return false
        results[account] = kept.toMutableList().also { it[index] = it[index].marked(delivery) }
        return true
    }
}
