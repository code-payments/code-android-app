package com.flipcash.shared.payments.request

import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.tokens.CollectionFundingPlan
import com.flipcash.app.tokens.FundingBalance
import com.flipcash.app.tokens.FundingLeg
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.shared.payments.request.CollectionFundingPlanner.Companion.minimumTransferMicros
import com.flipcash.shared.payments.request.CollectionFundingPlanner.Companion.transferable
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapMetadata
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.opencode.utils.generate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Funds a collection payment by converting other balances into the paying currency, with no
 * top-up. Each leg is one of the swaps the Swap screen runs: into Dollars a sell, Dollars into a
 * community currency a buy with no fee, community into community a swap whose pool fee is taken
 * on-chain. Each leg is waited on until it finalises; the payment itself is the caller's.
 *
 * A leg's swap id and funding intent id are kept by payment request id before it is submitted, so
 * a retry after an unknown outcome asks the server about that swap first instead of converting
 * twice: it waits on a swap in flight, starts one the server never saw again under both kept ids,
 * funds one still CREATED under the funding id the server recorded for it rather than starting it
 * again, and mints fresh ids only once the server says the swap FAILED or was CANCELLED. A swap
 * funded on retry that still hasn't settled stops funding with
 * [CollectionFundingError.ConversionPending].
 *
 * The legs of one plan run once per tap. After they land, the balances are re-read only to check
 * that the payment prices whole; nothing is planned or converted again. A conversion's result can
 * show before the price it moved: a buy's quarks reach the balance while GetMints still reports the
 * supply from before it, which values them low. Planning again from that read started a sub-cent
 * leg the server refused.
 */
@Singleton
class CollectionFunder @Inject constructor(
    private val transactions: TransactionOperations,
    private val swaps: SwapRepository,
    private val tokenCoordinator: TokenCoordinator,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val exchange: Exchange,
    private val planner: CollectionFundingPlanner,
    private val store: CollectionFundingStore,
) {
    private val mutex = Mutex()

    /** How long to wait between balance fetches for a landed conversion to show; tests shorten it. */
    @androidx.annotation.VisibleForTesting
    internal var settleInterval: Duration = 1.seconds

    /** Where each plan and payability check is logged. Tests swap it to read the lines. */
    @androidx.annotation.VisibleForTesting
    internal var log: (message: String, type: TraceType) -> Unit = { message, type ->
        trace(tag = "PaymentRequest", message = message, type = type)
    }

    /**
     * Whether [log] gets every balance and amount, or counts and verdicts only. A release build's
     * trace reaches crash reports, so only a debug build logs the detail. Tests set it to check
     * each build type's lines.
     */
    @androidx.annotation.VisibleForTesting
    internal var detailedTrace: Boolean = DETAILED_FUNDING_TRACE

    /** Sees each trace [log] is given a line for; tests read its values whatever the build type. */
    @androidx.annotation.VisibleForTesting
    internal var traced: (FundingTrace) -> Unit = {}

    private fun logTrace(trace: FundingTrace, line: String = trace.line(detailedTrace)) {
        traced(trace)
        log(line, TraceType.Log)
    }

    /**
     * Makes [owner]'s [paying] balance cover [amount] (in the request's currency). Fails with
     * [CollectionFundingError.Short] when it would take adding money, and runs no leg then.
     *
     * Plans from the balances as fetched and runs one plan's legs, each once. The plan leaves out
     * any balance under the server's minimum transfer (one unit of [amount]'s currency) except the
     * paying one, as the sheet's plan does. A leg under that minimum is sent as [legSends] decides:
     * skipped when the payment doesn't need it, else raised to the minimum. A plan with no
     * conversion returns at once.
     *
     * Before any leg is kept or submitted, [preflight] prices every leg the way the server will
     * check it. A source none of whose legs can clear is excluded and the plan made again without
     * it, until every leg clears or the plan is short. So a leg the server would refuse fails
     * funding with [CollectionFundingError.Short] before any money moves, never after the legs
     * before it ran. The sources excluded are kept for [plan], so the sheet shows the payment
     * short too. A pricing failure other than one under the minimum stops funding before any leg.
     *
     * After the legs, [awaitPayable] checks that [amount] prices whole in [paying], as the payment
     * will price it, re-reading the balances until it does. It never plans or starts another leg;
     * when the balances don't catch up in time, funding fails with
     * [CollectionFundingError.ConversionPending] and the next tap plans afresh.
     */
    suspend fun fund(requestId: ID, amount: Fiat, paying: Token, owner: AccountCluster): Result<Unit> =
        mutex.withLock { fundLocked(requestId, amount, paying, owner) }

    private suspend fun fundLocked(requestId: ID, amount: Fiat, paying: Token, owner: AccountCluster): Result<Unit> {
        val created = settleStarted(requestId, owner).getOrElse { return Result.failure(it) }
        refreshBalances()
        val rate = exchange.rateFor(amount.currencyCode)
            ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val minimum = minimumTransferMicros(amount.currencyCode)
        // A rate that can't value the wallet is a stale rate here, not an empty wallet: no plan, no leg.
        val held = planner.heldBalancesOrNull(rate)
            ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
        val transferable = transferable(held, minimum, paying.address.base58())
        val excluded = mutableListOf<FundingBalance>()
        // Each leg is priced once per amount: a plan made again sends the other legs unchanged.
        val checked = mutableMapOf<Pair<String, Long>, LegSend?>()
        // Each pass excludes a source or returns, so there are at most as many passes as sources.
        while (true) {
            val balances = transferable.filter { balance -> excluded.none { it.id == balance.id } }
            val plan = planner.plan(amount, paying.address, balances, rate)
                ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
            val sends = legSends(plan, amount.quarks, balances, minimum)
            logTrace(planTrace("pay", amount, paying.address.base58(), minimum, held, excluded.toList(), plan, sends))
            // A short plan's legs describe the payment after a top-up, so none of them runs.
            if (!plan.payableWithoutTopUp) {
                remember(requestId, amount, paying.address, excluded)
                return Result.failure(CollectionFundingError.Short(plan))
            }
            // Anything still kept (never seen, or CREATED) is left for paying to clear: a swap
            // whose funding may yet land must not lose its ids to a later retry.
            if (plan.legs.none { it.conversion }) {
                remember(requestId, amount, paying.address, excluded)
                return Result.success(Unit)
            }
            // A needed leg whose source holds under the minimum can't run, so its source goes.
            sends.belowMinimum.firstOrNull()?.let { leg ->
                excluded += balances.first { it.id == leg.source }
                continue
            }
            val ready = mutableListOf<LegSend>()
            var failed: FundingBalance? = null
            for (leg in sends.send) {
                val source = balances.first { it.id == leg.source }
                val key = leg.source to leg.soldMicros
                val send = if (key in checked) {
                    checked[key]
                } else {
                    preflight(leg, source, rate, minimum).getOrElse { return Result.failure(it) }
                        .also { checked[key] = it }
                }
                if (send == null) {
                    failed = source
                    break
                }
                ready += send
            }
            if (failed != null) {
                excluded += failed
                continue
            }
            remember(requestId, amount, paying.address, excluded)
            for (send in ready) {
                runLeg(requestId, send, paying, rate, minimum, owner, created)
                    .onFailure { return Result.failure(it) }
            }
            return awaitPayable(amount, paying, minimum)
        }
    }

    /** A leg as [preflight] found it clears: [leg] as it is sent, selling every quark held when it [drains]. */
    private class LegSend(val leg: FundingLeg, val drains: Boolean)

    /**
     * Prices [leg] as the server will check it: its signed value must reach [minimum] with a
     * hundredth of it to spare ([preflightFloor]), and its quarks must not exceed those held.
     * Returns how to send it, or null when no form of it clears, so its [source] is excluded:
     * - A leg selling all of [source] drains it, selling every quark held.
     * - A leg priced at more quarks than are held (a balance read ahead of the chain) drains
     *   instead, when what is held is worth the leg to within half of [minimum].
     * - A leg whose signed value lands under the floor (a curve can sign a micro under what was
     *   asked) is raised once, by the shortfall's share plus a hundredth of [minimum], its fee
     *   scaled with it. Dollars legs are raised too: their signed value is checked the same way.
     *
     * Only pricing that comes back under the minimum is a null; any other failure is returned.
     * A drain whose held quarks can't be read fails with [CollectionFundingError.Unsettled].
     */
    private suspend fun preflight(leg: FundingLeg, source: FundingBalance, rate: Rate, minimum: Long): Result<LegSend?> {
        val from = tokenCoordinator.cachedToken(Mint(leg.source))
            ?: return Result.failure(CollectionFundingError.UnknownCurrency())
        val floor = preflightFloor(minimum)
        var candidate = leg
        repeat(PREFLIGHT_ATTEMPTS) { attempt ->
            if (candidate.soldMicros >= source.fiatMicros) return drain(candidate, from, rate, minimum, standIn = false)
            val priced = bounded("pricing a conversion") {
                verifiedFiatCalculator.compute(
                    amount = Fiat(candidate.soldMicros, rate.currency),
                    token = from,
                    balance = tokenCoordinator.balanceForToken(from),
                    rate = rate,
                    // Keeps the calculator's exchange line, which carries this holding's balance, out
                    // of release breadcrumbs.
                    trace = false,
                )
            }.getOrElse { error ->
                if (error is ComputeVerifiedFiatError.AmountBelowMinimum) return Result.success(null)
                return Result.failure(error)
            }
            // Unknown while the wallet holds only a value for it (restored, not yet fetched):
            // the server then checks the quarks alone.
            val held = heldQuarks(from).getOrElse { return Result.failure(it) }
            if (held != null && priced.localFiat.underlyingTokenAmount.quarks > held) {
                return drain(candidate, from, rate, minimum, standIn = true)
            }
            val native = priced.localFiat.nativeAmount.quarks
            if (native >= floor) return Result.success(LegSend(candidate, drains = false))
            if (attempt == PREFLIGHT_ATTEMPTS - 1 || native <= 0L) return Result.success(null)
            val sold = ceilDiv(candidate.soldMicros * floor, native) + minimum / 100
            val fee = candidate.feeMicros * sold / candidate.soldMicros
            candidate = candidate.copy(soldMicros = sold, feeMicros = fee, deliveredMicros = sold - fee)
        }
        return Result.success(null)
    }

    /**
     * [leg] sold as every quark of [from] held, or null when that signs under [preflightFloor]. A
     * [standIn] drain replaces a leg priced at more quarks than are held, so it must also be worth
     * the leg to within half of [minimum], or the plan would count on value that isn't there.
     */
    private suspend fun drain(leg: FundingLeg, from: Token, rate: Rate, minimum: Long, standIn: Boolean): Result<LegSend?> {
        val priced = priceDrain(leg, from, rate).getOrElse { error ->
            if (error is ComputeVerifiedFiatError.AmountBelowMinimum) return Result.success(null)
            return Result.failure(error)
        }
        val native = priced.localFiat.nativeAmount.quarks
        val clears = native >= preflightFloor(minimum) && (!standIn || native >= leg.soldMicros - minimum / 2)
        return Result.success(if (clears) LegSend(leg, drains = true) else null)
    }

    /**
     * Every quark of [from] held, priced as the server signs it. Dollars' quarks are its micros,
     * so a Dollars [leg] is priced as it is, capped at the balance.
     */
    private suspend fun priceDrain(leg: FundingLeg, from: Token, rate: Rate): Result<VerifiedFiat> {
        if (from.address == Mint.usdf) return price(leg, from, drains = false, rate)
        val quarks = heldQuarks(from).getOrElse { return Result.failure(it) }
            ?: return Result.failure(CollectionFundingError.Unsettled())
        return bounded("pricing a conversion") { verifiedFiatCalculator.computeForQuarks(quarks, from, rate) }
    }

    /**
     * The quarks of [from] on chain, or null while the wallet holds only a value for it. Dollars'
     * quarks are its micros, so its balance is what it holds.
     */
    private suspend fun heldQuarks(from: Token): Result<Long?> {
        if (from.address == Mint.usdf) return Result.success(tokenCoordinator.balanceForToken(from).quarks)
        return bounded("reading held quarks") { Result.success(tokenCoordinator.heldQuarksForToken(from.address).first()) }
    }

    /** The sources [fund] last excluded for a request, for [plan] to leave out as well. */
    private class Excluded(
        val requestId: ID,
        val amount: Fiat,
        val paying: Mint,
        /** Each excluded source's fiatMicros when it was excluded, by id. */
        val sources: Map<String, Long>,
    )

    @Volatile
    private var excludedSources: Excluded? = null

    /** Keeps [excluded] for [plan], replacing what an earlier attempt kept; none clears it. */
    private fun remember(requestId: ID, amount: Fiat, paying: Mint, excluded: List<FundingBalance>) {
        excludedSources = if (excluded.isEmpty()) null else {
            Excluded(requestId, amount, paying, excluded.associate { it.id to it.fiatMicros })
        }
    }

    /**
     * The sources [plan] leaves out for [amount] in [paying]: those funding excluded for it, while
     * each holds no more than it did then. A source that has grown is planned again.
     */
    private fun excludedFor(amount: Fiat, paying: Mint, balances: List<FundingBalance>): List<FundingBalance> {
        val kept = excludedSources?.takeIf { it.amount == amount && it.paying == paying } ?: return emptyList()
        return balances.filter { balance -> kept.sources[balance.id]?.let { balance.fiatMicros <= it } == true }
    }

    /** [plan]'s conversions as [legSends] sends them. */
    private class LegSends(
        /** What the paying balance and the legs of at least the minimum leave of the amount. */
        val uncoveredMicros: Long,
        /** The legs to run, in plan order, each moving at least the minimum. */
        val send: List<FundingLeg>,
        /** Legs under the minimum left out, as planned: the payment doesn't need them. */
        val skipped: List<FundingLeg>,
        /** Legs under the minimum raised to it, as planned. */
        val raised: List<FundingLeg>,
        /** Legs under the minimum the payment needs whose source holds less: none can run. */
        val belowMinimum: List<FundingLeg>,
    )

    /**
     * [plan]'s conversions as they can be sent, as iOS sends them (CollectionFundingExecutor's
     * `legSwaps`). The server refuses to move less than [minimum], so:
     * - Legs under it are left out when the paying balance and the legs of at least [minimum]
     *   leave [amountMicros] short by under half of [minimum]: the payment covers to within the
     *   half unit the server allows.
     * - Otherwise a leg under it is raised to [minimum] when its source holds that much, its fee
     *   scaled with it, and is below the minimum when its source holds less.
     */
    private fun legSends(
        plan: CollectionFundingPlan,
        amountMicros: Long,
        balances: List<FundingBalance>,
        minimum: Long,
    ): LegSends {
        val conversions = plan.legs.filter { it.conversion && it.soldMicros > 0 }
        // A Dollars leg's share of a top-up isn't held yet, so it doesn't cover anything.
        val paying = plan.legs.firstOrNull { !it.conversion && it.source == plan.payingCurrency }
            ?.let { it.deliveredMicros - (it.dollarsSplit?.fromTopUpMicros ?: 0L) } ?: 0L
        val covered = paying + conversions.filter { it.soldMicros >= minimum }.sumOf { it.deliveredMicros }
        val uncovered = amountMicros - covered
        val needsSmall = 2 * uncovered >= minimum

        val send = mutableListOf<FundingLeg>()
        val skipped = mutableListOf<FundingLeg>()
        val raised = mutableListOf<FundingLeg>()
        val belowMinimum = mutableListOf<FundingLeg>()
        for (leg in conversions) {
            when {
                leg.soldMicros >= minimum -> send += leg
                !needsSmall -> skipped += leg
                (balances.firstOrNull { it.id == leg.source }?.fiatMicros ?: 0L) < minimum -> belowMinimum += leg
                else -> {
                    raised += leg
                    val fee = leg.feeMicros * minimum / leg.soldMicros
                    send += leg.copy(soldMicros = minimum, feeMicros = fee, deliveredMicros = minimum - fee)
                }
            }
        }
        return LegSends(uncovered, send, skipped, raised, belowMinimum)
    }

    /**
     * A plan for the `PaymentRequest` trace. Its currencies are named by symbol, looked up only
     * when a debug build formats the line.
     */
    private fun planTrace(
        where: String,
        amount: Fiat,
        paying: String,
        minimum: Long,
        held: List<FundingBalance>,
        excluded: List<FundingBalance>,
        plan: CollectionFundingPlan,
        sends: LegSends,
    ): PlanTrace {
        val symbols by lazy {
            tokenCoordinator.cachedTokens().associate { token ->
                token.address.base58() to token.symbol.ifBlank { token.name }.ifBlank { "?" }
            }
        }
        return PlanTrace(
            where = where,
            amount = amount,
            paying = paying,
            minimum = minimum,
            held = held,
            excluded = excluded,
            plan = plan,
            uncoveredMicros = sends.uncoveredMicros,
            skipped = sends.skipped,
            raised = sends.raised,
            belowMinimum = sends.belowMinimum,
            symbolOf = { id -> symbols[id] ?: "?" },
        )
    }

    /**
     * Waits until [amount] prices whole in [paying], pricing it as the payment will: capped at
     * the balance as valued from GetMints, converted at the signed reserve state's supply. Whole
     * means the quarks it prices to are held, and its value falls short of [amount] by less than
     * the server's tolerance of half of [minimum]. Each check re-reads the balances first, at most
     * [GATE_CHECKS] of them [settleInterval] apart, and none starts a leg: a price read before
     * the supply caught up would size one from a stale value.
     *
     * Fails with [CollectionFundingError.ConversionPending] when the checks run out, or when a
     * refresh or the pricing gets no answer in time, since waiting longer shows nothing new.
     */
    private suspend fun awaitPayable(amount: Fiat, paying: Token, minimum: Long): Result<Unit> {
        repeat(GATE_CHECKS) { check ->
            if (check > 0) delay(settleInterval)
            val refreshed = refreshBalances()
            val rate = exchange.rateFor(amount.currencyCode)
                ?: return Result.failure(ComputeVerifiedFiatError.StaleRate())
            val priced = bounded("pricing the payment") {
                verifiedFiatCalculator.compute(
                    amount = amount,
                    token = paying,
                    balance = tokenCoordinator.balanceForToken(paying),
                    rate = rate,
                    // The calculator's exchange line carries the balance, and release sends it to
                    // Bugsnag; the GateTrace below logs what this check read.
                    trace = false,
                )
            }
            val error = priced.exceptionOrNull()
            if (error is TimeoutException) return Result.failure(CollectionFundingError.ConversionPending())
            // Dollars' quarks are its micros, so its balance is what it holds.
            val held = if (paying.address == Mint.usdf) {
                tokenCoordinator.balanceForToken(paying).quarks
            } else {
                tokenCoordinator.heldQuarksForToken(paying.address).first()
            }
            val local = priced.getOrNull()?.localFiat
            val quarks = local?.underlyingTokenAmount?.quarks
            val native = local?.nativeAmount?.quarks
            val payable = held != null && quarks != null && native != null &&
                quarks <= held && amount.quarks - native < minimum / 2
            val state = priced.getOrNull()?.verifiedState
            // [paying] is the token as the sheet read it; the refresh updates the cached one.
            val getMints = (tokenCoordinator.cachedToken(paying.address) ?: paying).launchpadMetadata
            logTrace(
                GateTrace(
                    check = check + 1,
                    checks = GATE_CHECKS,
                    amount = amount,
                    heldQuarks = held,
                    getMintsSupply = getMints?.currentCirculatingSupplyQuarks,
                    signedSupply = state?.reserveSupplyFromBonding,
                    signedAt = state?.reserveSignedAt,
                    pricedQuarks = quarks,
                    pricedNative = native,
                    failure = error?.let { it::class.simpleName },
                    payable = payable,
                )
            )
            if (payable) return Result.success(Unit)
            if (!refreshed) return Result.failure(CollectionFundingError.ConversionPending())
        }
        return Result.failure(CollectionFundingError.ConversionPending())
    }

    /**
     * Settles every swap an earlier attempt kept for [requestId], before a retry sizes a top-up:
     * a top-up sized while a kept swap's Dollars are still on their way charges for them twice.
     * Nothing kept returns false at once, touching neither the server nor the balances.
     *
     * Each kept swap goes by the server's state of it, as [settleStarted] has it, except that a
     * CREATED one is funded now under the funding id the server recorded (prices in [currency]),
     * whatever the plan. A swap that finalises here is settled once its `to` balance rises above
     * what it was before the wait. One already FINALIZED, FAILED or CANCELLED, or that ends while
     * waited on, is settled with nothing to wait on. One the server never saw stays kept: nothing
     * is on its way for it.
     *
     * True when any kept swap settled, so the plan must be read again. A swap still in flight, or a
     * balance that never rises, fails with [CollectionFundingError.ConversionPending] and keeps its
     * record: nothing should be ordered while it may still land.
     */
    suspend fun settle(requestId: ID, currency: CurrencyCode, owner: AccountCluster): Result<Boolean> =
        mutex.withLock {
            val kept = store.legs(requestId)
            if (kept.isEmpty()) return@withLock Result.success(false)
            refreshBalances()
            val before = kept.map { it.to }.distinct().associateWith { tokenCoordinator.currentBalance(it) }
            val landed = mutableListOf<FundingLegRecord>()
            var settled = false
            for (record in kept) {
                val found = bounded("getSwap") { swaps.getSwap(record.swapId, owner.authority.keyPair) }
                val swap = found.getOrNull()
                if (swap == null) {
                    val error = found.exceptionOrNull()
                    if (error is GetSwapError.NotFound) continue
                    return@withLock Result.failure(error ?: IllegalStateException("getSwap returned nothing"))
                }
                val outcome = when (swap.state) {
                    SwapState.FINALIZED, SwapState.FAILED, SwapState.CANCELLED -> Result.success(SettleOutcome.Ended)
                    SwapState.CANCELLING -> awaitSettled(record, owner, SwapState.CANCELLED)
                    SwapState.CREATED -> {
                        val from = tokenCoordinator.cachedToken(record.from)
                            ?: return@withLock Result.failure(CollectionFundingError.UnknownCurrency())
                        val rate = exchange.rateFor(currency)
                            ?: return@withLock Result.failure(ComputeVerifiedFiatError.StaleRate())
                        when (fundRecorded(record, from, rate, owner).getOrElse { return@withLock Result.failure(it) }) {
                            // Nothing moved for it and it never will, so there is nothing to wait on.
                            Recorded.Dropped -> Result.success(SettleOutcome.Ended)
                            Recorded.Funded, Recorded.NotCreated -> awaitSettled(record, owner, SwapState.FINALIZED)
                        }
                    }
                    else -> awaitSettled(record, owner, SwapState.FINALIZED)
                }.getOrElse { return@withLock Result.failure(it) }
                settled = true
                // A finalised swap's record stays until its Dollars show, so a retry still asks about it.
                if (outcome == SettleOutcome.Landed) landed += record else store.remove(requestId, record.swapId)
            }
            if (landed.isEmpty()) {
                if (settled) refreshBalances()
                return@withLock Result.success(settled)
            }
            for (mint in landed.map { it.to }.distinct()) {
                awaitBalanceAbove(mint, before.getValue(mint))
                    .onFailure { return@withLock Result.failure(CollectionFundingError.ConversionPending()) }
            }
            landed.forEach { store.remove(requestId, it.swapId) }
            Result.success(true)
        }

    /** The collection was paid in [paying]: its kept legs go, and [paying] is the next default. */
    suspend fun paid(requestId: ID, paying: Token) {
        forgetExcluded(requestId)
        store.clear(requestId)
        store.setLastPaid(paying.address)
    }

    /** Nothing is left to pay into [requestId], so nothing kept for it can be needed. */
    suspend fun forget(requestId: ID) {
        forgetExcluded(requestId)
        store.clear(requestId)
    }

    private fun forgetExcluded(requestId: ID) {
        if (excludedSources?.requestId == requestId) excludedSources = null
    }

    /** The last plan line the sheet logged: it plans again on every balance update. */
    @Volatile
    private var lastSheetLine: String? = null

    /**
     * How [amount] would be paid in [paying] from the balances as they stand; null when it can't be
     * planned (see [CollectionFundingPlanner.plan]). Each plan that differs from the last one is
     * logged.
     *
     * The sheet doesn't price legs, so it leaves out the sources [fund] last excluded for the same
     * amount and currency, while each holds no more than it did then: after a funding attempt
     * found the payment short, the sheet shows it short as well.
     */
    fun plan(amount: Fiat, paying: Mint): CollectionFundingPlan? {
        val rate = exchange.rateFor(amount.currencyCode) ?: return null
        val minimum = minimumTransferMicros(amount.currencyCode)
        val held = planner.heldBalancesOrNull(rate) ?: return null
        val transferable = transferable(held, minimum, paying.base58())
        val excluded = excludedFor(amount, paying, transferable)
        val balances = transferable - excluded.toSet()
        val plan = planner.plan(amount, paying, balances, rate) ?: return null
        val sends = legSends(plan, amount.quarks, balances, minimum)
        val trace = planTrace("sheet", amount, paying.base58(), minimum, held, excluded, plan, sends)
        val line = trace.line(detailedTrace)
        if (line != lastSheetLine) {
            lastSheetLine = line
            logTrace(trace, line)
        }
        return plan
    }

    /**
     * The USDC deposit that would let the balances as they stand pay [amount]; see
     * [CollectionFundingPlanner.depositSuggestion]. Like [plan], it leaves out the sources [fund]
     * last excluded for the same amount and currency.
     */
    fun depositSuggestion(amount: Fiat, paying: Mint): DepositUsdcPurpose.Request? =
        planner.depositSuggestion(amount, paying, ::excludedFor)

    /**
     * What a deposit can do for [amount]: suggested, not needed, or not suggestible; see
     * [CollectionFundingPlanner.depositOffer]. Like [plan], it leaves out the sources [fund] last
     * excluded for the same amount and currency: once funding found the payment short, the offer
     * isn't [DepositOffer.Covered] by a source that can't be sold.
     */
    fun depositOffer(amount: Fiat, paying: Mint): DepositOffer =
        planner.depositOffer(amount, paying, ::excludedFor)

    /**
     * [request] made again at the app's rate when the deposit address is copied; see
     * [CollectionFundingPlanner.refreshed]. Like [depositOffer], it leaves out the sources [fund]
     * last excluded for the request's amount and currency, so Copy doesn't ask for less than the
     * offer did.
     */
    fun refreshed(request: DepositUsdcPurpose.Request): DepositUsdcPurpose.Request =
        planner.refreshed(request, ::excludedFor)

    /** What to order for [plan]'s top-up of [amount], in USD cents; null with no top-up or no rate. */
    fun topUpUsdCents(plan: CollectionFundingPlan, amount: Fiat): Long? {
        val rate = exchange.rateFor(amount.currencyCode) ?: return null
        return planner.topUpUsdCents(plan, rate)
    }

    /** The currency a collection was last paid in on this account, or null before the first. */
    fun lastPaid(): Flow<Mint?> = store.lastPaid()

    /**
     * Settles every leg a previous attempt kept, by the server's state of its swap:
     * - FINALIZED, FAILED or CANCELLED: the outcome is known, so the record goes. A failed pair
     *   gets fresh ids if the plan still needs it.
     * - Never seen: kept, so the next leg for the same pair starts it again under both ids.
     * - CREATED (started, funding never landed): kept and returned, so the next leg for the same
     *   pair funds it instead of starting it again.
     * - CANCELLING: waited on until the server cancels it. In flight (FUNDING, FUNDED, SUBMITTING):
     *   waited on until it finalises.
     * A wait that ends without an outcome stops funding with
     * [CollectionFundingError.ConversionPending] and keeps the record: no new id is minted while
     * the old swap may still settle.
     */
    private suspend fun settleStarted(requestId: ID, owner: AccountCluster): Result<Set<SwapId>> {
        val created = mutableSetOf<SwapId>()
        for (record in store.legs(requestId)) {
            val found = bounded("getSwap") { swaps.getSwap(record.swapId, owner.authority.keyPair) }
            val swap = found.getOrNull()
            if (swap == null) {
                val error = found.exceptionOrNull()
                if (error is GetSwapError.NotFound) continue
                return Result.failure(error ?: IllegalStateException("getSwap returned nothing"))
            }
            when (swap.state) {
                SwapState.FINALIZED, SwapState.FAILED, SwapState.CANCELLED -> Unit
                SwapState.CREATED -> {
                    created += record.swapId
                    continue
                }
                SwapState.CANCELLING -> awaitOutcome(record, owner, SwapState.CANCELLED)
                    .onFailure { return Result.failure(it) }
                else -> awaitOutcome(record, owner, SwapState.FINALIZED)
                    .onFailure { return Result.failure(it) }
            }
            store.remove(requestId, record.swapId)
        }
        return Result.success(created)
    }

    /**
     * Polls [record]'s swap for [target]. Reaching it, or the server failing or cancelling the
     * swap, is an outcome; anything else is [CollectionFundingError.ConversionPending]. True when
     * the swap reached [target], false when the server failed or cancelled it first.
     */
    private suspend fun awaitOutcome(record: FundingLegRecord, owner: AccountCluster, target: SwapState): Result<Boolean> {
        val polled = pollSwap(record, owner, target)
        val error = polled.exceptionOrNull() ?: return Result.success(true)
        return if (error.endedSwap) Result.success(false) else Result.failure(CollectionFundingError.ConversionPending())
    }

    /** How a kept swap [settle] waited on came out. */
    private enum class SettleOutcome {
        /** It finalised, so its Dollars are on their way to its `to` balance. */
        Landed,

        /** It failed or was cancelled, or had finalised before: nothing more will arrive. */
        Ended,
    }

    /**
     * Polls [record]'s swap for [target], as [awaitOutcome] does, telling a finalised swap apart
     * from one that ended without delivering.
     */
    private suspend fun awaitSettled(record: FundingLegRecord, owner: AccountCluster, target: SwapState): Result<SettleOutcome> =
        awaitOutcome(record, owner, target).map { reached ->
            if (reached && target == SwapState.FINALIZED) SettleOutcome.Landed else SettleOutcome.Ended
        }

    /**
     * Runs [send]'s leg once. A kept swap still CREATED is funded as the server recorded it.
     * Otherwise the leg is priced again first, so its verified state is fresh when submitted, and
     * kept only once that price clears [minimum]: a leg that prices under it fails with
     * [ComputeVerifiedFiatError.AmountBelowMinimum] and leaves nothing kept.
     */
    private suspend fun runLeg(
        requestId: ID,
        send: LegSend,
        paying: Token,
        rate: Rate,
        minimum: Long,
        owner: AccountCluster,
        created: Set<SwapId>,
    ): Result<Unit> {
        val leg = send.leg
        val from = tokenCoordinator.cachedToken(Mint(leg.source))
            ?: return Result.failure(CollectionFundingError.UnknownCurrency())
        var kept = store.legs(requestId).firstOrNull { it.from == from.address && it.to == paying.address }
        if (kept != null && kept.swapId in created) {
            when (fundRecorded(kept, from, rate, owner).getOrElse { return Result.failure(it) }) {
                Recorded.Funded, Recorded.NotCreated -> return awaitLeg(requestId, kept, owner, retried = true)
                // Too small for the server to fund: its record goes, and this leg starts afresh.
                Recorded.Dropped -> {
                    store.remove(requestId, kept.swapId)
                    kept = null
                }
            }
        }
        val amount = price(leg, from, send.drains, rate).getOrElse { return Result.failure(it) }
        if (amount.localFiat.nativeAmount.quarks < minimum) {
            return Result.failure(ComputeVerifiedFiatError.AmountBelowMinimum())
        }
        val record = kept
            ?: FundingLegRecord(
                from = from.address,
                to = paying.address,
                swapId = SwapId.generate(),
                fundingIntentId = PublicKey.generate().bytes,
            ).also { store.put(requestId, it) }
        val source = SwapFundingSource.SubmitIntent(record.fundingIntentId)
        val submitted = bounded("submitting a conversion") {
            when {
                paying.address == Mint.usdf -> transactions.sell(
                    owner = owner, amount = amount, of = from, swapId = record.swapId, source = source,
                )
                from.address == Mint.usdf -> transactions.buy(
                    owner = owner, amount = amount, feeAmount = null, swapId = record.swapId, of = paying, source = source,
                )
                else -> transactions.swap(
                    owner = owner, amount = amount, feeAmount = null, from = from, to = paying,
                    swapId = record.swapId, source = source,
                )
            }
        }
        // An unknown outcome, a submission with no answer in time included, keeps the record, so
        // the retry asks the server about this swap first.
        submitted.onFailure { return Result.failure(it) }
        return awaitLeg(requestId, record, owner, retried = kept != null)
    }

    /** What [fundRecorded] did with a kept swap. */
    private enum class Recorded {
        /** Funded under the funding id the server recorded; it is waited on. */
        Funded,

        /** Its recorded amount is under the server's minimum transfer, so it was never funded. */
        Dropped,

        /** The server no longer lists it CREATED: it has moved on, so it is waited on. */
        NotCreated,
    }

    /**
     * Funds [record]'s CREATED swap under the funding id and amount the server recorded for it,
     * never starting it again: a second start isn't deduped, and funding under another intent id
     * could pay the swap twice. The server's funding id wins over the kept one.
     *
     * A recorded amount that prices under the server's minimum transfer in [rate]'s currency is
     * [Recorded.Dropped] instead: the server refuses to fund it on every retry, no money has moved
     * for it, and there is no call to cancel it. Only a swap the pending list still has CREATED is
     * dropped. An unknown outcome keeps the record: the retry finds the swap CREATED or in flight
     * again.
     */
    private suspend fun fundRecorded(record: FundingLegRecord, from: Token, rate: Rate, owner: AccountCluster): Result<Recorded> {
        val pending = bounded("getPendingSwaps") { swaps.getPendingSwaps(owner.authority.keyPair) }.getOrElse { error ->
            if (error is GetPendingSwapsError.NotFound) emptyList() else return Result.failure(error)
        }
        val recorded = pending
            .firstOrNull { it.swapId == record.swapId && it.state == SwapState.CREATED }
            ?.verifiedMetadata
        val fundingId = (recorded?.fundingSource as? SwapFundingSource.SubmitIntent)?.id
        if (recorded == null || fundingId == null) return Result.success(Recorded.NotCreated)
        val quarks = recorded.swapAmount.quarks + (recorded.feeAmount?.quarks ?: 0L)
        val amount = bounded("pricing a conversion") { verifiedFiatCalculator.computeForQuarks(quarks, from, rate) }
            .getOrElse { error ->
                // Too small to show a value is under the minimum too.
                if (error is ComputeVerifiedFiatError.AmountBelowMinimum) return Result.success(Recorded.Dropped)
                return Result.failure(error)
            }
        if (amount.localFiat.nativeAmount.quarks < minimumTransferMicros(rate.currency)) {
            return Result.success(Recorded.Dropped)
        }
        return bounded("funding a conversion") { transactions.fundSwap(owner, from, amount, fundingId) }
            .map { Recorded.Funded }
    }

    /**
     * Waits on [record]'s swap to finalise. A swap the server failed or cancelled drops its record,
     * so a retry may mint anew. One that hasn't settled keeps it; when [retried], a later retry
     * must wait on it, so funding stops on [CollectionFundingError.ConversionPending].
     */
    private suspend fun awaitLeg(requestId: ID, record: FundingLegRecord, owner: AccountCluster, retried: Boolean): Result<Unit> {
        pollSwap(record, owner, SwapState.FINALIZED).onFailure { error ->
            if (error.endedSwap) {
                store.remove(requestId, record.swapId)
                return Result.failure(error)
            }
            return Result.failure(if (retried) CollectionFundingError.ConversionPending() else error)
        }
        store.remove(requestId, record.swapId)
        return Result.success(Unit)
    }

    /** The poll ended because the server failed or cancelled the swap, so it can no longer settle. */
    private val Throwable.endedSwap: Boolean
        get() = this is SwapError.Terminal

    /**
     * The amount [leg] sells, in [from]. A leg that [drains] sells every quark held, priced as
     * those quarks, rather than the quarks its fiat value prices to, which can land a few quarks
     * short and leave dust.
     */
    private suspend fun price(leg: FundingLeg, from: Token, drains: Boolean, rate: Rate): Result<VerifiedFiat> {
        if (drains) return priceDrain(leg, from, rate)
        return bounded("pricing a conversion") {
            verifiedFiatCalculator.compute(
                amount = Fiat(leg.soldMicros, rate.currency),
                token = from,
                balance = tokenCoordinator.balanceForToken(from),
                rate = rate,
                // Keeps the calculator's exchange line, which carries this holding's balance, out
                // of release breadcrumbs.
                trace = false,
            )
        }
    }

    /**
     * Waits for [mint]'s balance to rise above [before]. A refresh with no answer in time ends the
     * wait as unsettled: the balance can't be read, so waiting longer shows nothing.
     */
    private suspend fun awaitBalanceAbove(mint: Mint, before: Fiat): Result<Unit> {
        repeat(SETTLE_CHECKS) { check ->
            if (check > 0) delay(settleInterval)
            if (!refreshBalances()) return Result.failure(CollectionFundingError.Unsettled())
            if (tokenCoordinator.currentBalance(mint).quarks > before.quarks) return Result.success(Unit)
        }
        return Result.failure(CollectionFundingError.Unsettled())
    }

    /**
     * Reloads the wallet's balances, for at most [PAY_PATH_DEADLINE]: every wait here runs with
     * the pay sheet locked (spec, pay step 4). False when it ran out, leaving them as they were.
     */
    private suspend fun refreshBalances(): Boolean = boundedOrSkip { tokenCoordinator.update() }

    /**
     * Polls [record]'s swap for [target]. The poll's own budget counts attempts, not time, and
     * one GetSwap that never answers would hold it, so the whole poll is bounded by that budget
     * plus one call's deadline. Running out fails like an exhausted poll: the outcome is unknown.
     */
    private suspend fun pollSwap(record: FundingLegRecord, owner: AccountCluster, target: SwapState): Result<SwapMetadata> =
        bounded("polling a conversion", POLL_BUDGET + PAY_PATH_DEADLINE) {
            transactions.pollSwapForState(record.swapId, owner, target)
        }

    private companion object {
        const val SETTLE_CHECKS = 5

        /** How many times [awaitPayable] checks the payment prices whole, [settleInterval] apart. */
        const val GATE_CHECKS = 20

        /** [TransactionOperations.pollSwapForState]'s default attempts times its interval. */
        val POLL_BUDGET = 90.seconds

        /** How many prices [preflight] tries for a leg: as planned, then raised once. */
        const val PREFLIGHT_ATTEMPTS = 2

        fun ceilDiv(a: Long, b: Long): Long = -Math.floorDiv(-a, b)

        /**
         * What [preflight] needs a leg to sign for: [minimum] plus a hundredth of it. [runLeg] prices
         * the leg again and refuses it under [minimum], by when earlier legs may have run; the
         * hundredth lets that second price fall by a curve's rounding or a small supply move and
         * still clear.
         */
        fun preflightFloor(minimum: Long): Long = minimum + minimum / 100
    }
}

/** Why [CollectionFunder.fund] stopped before the payment. */
sealed class CollectionFundingError(message: String) : Exception(message) {
    /** Conversions can't cover the payment; it takes adding money first. */
    class Short(val plan: CollectionFundingPlan) : CollectionFundingError("conversions can't cover the payment")

    /**
     * A drained leg's held quarks couldn't be read, so its sell amount is unknown and it isn't
     * sent.
     */
    class Unsettled : CollectionFundingError("a conversion's result hasn't reached the balance")

    /**
     * A conversion hasn't settled in time: one kept from an earlier attempt, after waiting on it
     * or funding it on retry; a settled one's Dollars haven't reached the balance; or this tap's
     * legs landed but the payment doesn't price whole before the checks run out. Nothing more is
     * converted in the same tap; the next one plans afresh.
     */
    class ConversionPending : CollectionFundingError("a conversion is still pending")

    /** The plan named a currency the wallet no longer knows. */
    class UnknownCurrency : CollectionFundingError("a funding currency is no longer known")
}
