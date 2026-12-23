package com.flipcash.app.e2e.withdraw

import com.codeinc.opencode.gen.common.v1.Model.Signature
import com.codeinc.opencode.gen.common.v1.Model.SolanaAccountId
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.flipcash.app.e2e.ScriptedRefusal
import com.flipcash.app.e2e.ScriptedViolation
import com.flipcash.app.e2e.hexBytes
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.solana.extensions.newInstance
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.solana.keys.TimelockDerivedAccounts
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

private val json = Json { ignoreUnknownKeys = true }

/** One money step of the scenario: a sale into USDF, or the send. */
internal class Step(
    val token: Token,
    val swapQuarks: Long,
    val feeQuarks: Long,
    /** USDF the sale pays out; null for the send. */
    val deliveredQuarks: Long?,
) {
    val isSale get() = deliveredQuarks != null
    val fundedQuarks get() = swapQuarks + feeQuarks
}

/** A swap the server accepted, with the parts of it the client reads back. */
internal class RecordedSwap(
    val id: ByteString,
    val step: Int,
    val metadata: ByteString,
    val proof: ByteString,
    val fundingId: String,
    var isFunded: Boolean = false,
)

/**
 * What the server knows during one withdrawal scenario: balances, prices, fees, and the swaps it
 * accepted. Every read and change runs under the responder's lock.
 *
 * The seed fixes the only money steps this accepts, in order: each sale, then the send. A step's
 * swap opens once every earlier step is funded. A failed send keeps its debit, since no scenario
 * reads the balance after one.
 *
 * USDF uses the shipping [Token.usdf] accounts, not the seed's `vmAuthority`. The app derives its
 * USDF vault from the shipping constant, so no other authority can match what it signs. The seed's
 * launchpad tokens reach the app through `GetMints` and use the seed's values.
 */
@OptIn(InternalOpenCodeApi::class)
internal class WithdrawLedger(private val scenarioId: String, seedJson: JsonObject) {
    val seed: WithdrawSeed = json.decodeFromJsonElement(seedJson)
    val usdf: Token = Token.usdf
    val tokens: Map<String, Token> = seed.tokens.associate { it.id to it.model() }
    val steps: List<Step> = seed.sales.map { sale ->
        Step(tokens.getValue(sale.source), sale.tokenQuarks, 0, sale.deliveredUsdfQuarks)
    } + listOfNotNull(seed.send?.let { Step(usdf, it.usdfQuarks - it.feeUsdfQuarks, it.feeUsdfQuarks, null) })

    private val balances = linkedMapOf<Mint, Long>(usdf.address to seed.dollarsUsdfQuarks).apply {
        seed.tokens.forEach { put(tokens.getValue(it.id).address, it.tokenQuarks) }
    }

    /** Each currency's circulating supply. A funded sale burns what it sold. */
    private val supplies = seed.tokens.associateTo(linkedMapOf()) { tokens.getValue(it.id).address to it.supplyQuarks }
    private val swaps = linkedMapOf<ByteString, RecordedSwap>()
    private val servedRates = mutableListOf<Currency.VerifiedCoreMintFiatExchangeRate>()
    private val servedReserves = mutableListOf<Currency.VerifiedLaunchpadCurrencyReserveState>()

    private var fxRate = seed.fxRate
    private var sendState = "submitting"
    private val poolFees = mutableMapOf<String, Int>()
    private var openStream: Any? = null
    private var isSealed = false
    private var isReleased = false

    var flatFeeQuarks = seed.withdrawalFeeUsdfQuarks
        private set

    /** After the release of `withdraw-flat-fee-unavailable`, `GetUserFlags` answers DENIED. */
    var flagsDenied = false
        private set

    /** True in the process after a restart, which may only read. */
    var isResumed = false
        private set

    init {
        moment("launch")?.let(::apply)
    }

    // Money

    /** One money stream at a time, so two calls cannot both pass the checks for one step. */
    fun claim(stream: Any): Boolean {
        if (openStream != null && openStream !== stream) return false
        openStream = stream
        return true
    }

    fun drop(stream: Any) {
        if (openStream === stream) openStream = null
    }

    fun refuseIfReadOnly() {
        if (isResumed) throw ScriptedRefusal("a restarted run may only read")
        if (isSealed) throw ScriptedRefusal("the run is sealed for its restart")
    }

    /** The step whose swap may open now, or a refusal. */
    fun nextStep(): IndexedValue<Step> {
        val index = steps.indices.firstOrNull { swapFor(it)?.isFunded != true }
            ?: throw ScriptedRefusal("every money step is done")
        if (swapFor(index) != null) throw ScriptedRefusal("this step already has a swap")
        return IndexedValue(index, steps[index])
    }

    fun swap(id: ByteString): RecordedSwap? = swaps[id]

    fun swapFundedBy(fundingId: String): RecordedSwap? = swaps.values.find { it.fundingId == fundingId }

    fun allSwaps(): List<RecordedSwap> = swaps.values.toList()

    private fun swapFor(step: Int) = swaps.values.find { it.step == step }

    fun balance(mint: Mint): Long = balances[mint] ?: 0

    fun supply(mint: Mint): Long = supplies.getValue(mint)

    fun record(swap: RecordedSwap) {
        check(swaps.put(swap.id, swap) == null)
    }

    fun fund(swap: RecordedSwap) {
        val step = steps[swap.step]
        balances[step.token.address] = balance(step.token.address) - step.fundedQuarks
        step.deliveredQuarks?.let {
            balances[usdf.address] = balance(usdf.address) + it
            burn(step)
        }
        swap.isFunded = true
    }

    private fun burn(sale: Step) {
        supplies[sale.token.address] = supply(sale.token.address) - sale.swapQuarks
    }

    /** The lifecycle state [swap] reads as: a funded sale is final, a funded send follows the timeline. */
    fun stateOf(swap: RecordedSwap): String = when {
        !swap.isFunded -> "created"
        steps[swap.step].isSale -> "finalized"
        else -> sendState
    }

    private fun sendIsFunded() = steps.indices.lastOrNull()?.let { swapFor(it)?.isFunded } == true

    // Reads

    /** The rate every payment has to be priced at now. */
    val currentRate: Rate
        get() = Rate(
            fx = fxRate.toDouble(),
            currency = CurrencyCode.tryValueOf(seed.currency) ?: throw ScriptedViolation("unknown currency ${seed.currency}"),
        )

    /** True while the scenario still has to change its rate, so nothing may be paid at the old one. */
    val awaitsNewRate: Boolean get() = !isReleased && moment("release")?.fxRate != null

    fun vault(owner: ByteString, token: Token): PublicKey =
        TimelockDerivedAccounts.newInstance(PublicKey(owner.toByteArray().toList()), token).vault.publicKey

    fun holdings(): List<Pair<Token, Long>> = (listOf(usdf) + tokens.values).map { it to balance(it.address) }

    fun sellFeeBps(id: String): Int = poolFees[id] ?: tokens.getValue(id).launchpadMetadata!!.sellFeeBps

    fun isServed(rate: Currency.VerifiedCoreMintFiatExchangeRate) = rate in servedRates

    fun isServed(reserve: Currency.VerifiedLaunchpadCurrencyReserveState) = reserve in servedReserves

    /**
     * The held stream's data, stamped now: rates, then reserves. They are two messages because the
     * response carries one or the other. Clients drop a rate older than 13 minutes.
     */
    fun liveData(): List<ByteArray> {
        val rates = buildList {
            add(rate("usd", 1.0))
            if (!seed.currency.equals("usd", ignoreCase = true)) add(rate(seed.currency.lowercase(), fxRate.toDouble()))
        }
        servedRates += rates
        val messages = mutableListOf(
            live {
                setCoreMintFiatExchangeRates(
                    Currency.VerifiedCoreMintFiatExchangeRateBatch.newBuilder().addAllExchangeRates(rates),
                )
            },
        )
        val reserves = supplies.map { (mint, supply) -> reserve(mint, supply) }
        if (reserves.isNotEmpty()) {
            servedReserves += reserves
            messages += live {
                setLaunchpadCurrencyReserveStates(
                    Currency.VerifiedLaunchapdCurrencyReserveStateBatch.newBuilder().addAllReserveStates(reserves),
                )
            }
        }
        return messages
    }

    private fun live(data: Currency.StreamLiveMintDataResponse.LiveData.Builder.() -> Unit): ByteArray =
        Currency.StreamLiveMintDataResponse.newBuilder()
            .setData(Currency.StreamLiveMintDataResponse.LiveData.newBuilder().apply(data))
            .build().toByteArray()

    private fun rate(code: String, value: Double) = Currency.VerifiedCoreMintFiatExchangeRate.newBuilder()
        .setExchangeRate(
            Currency.CoreMintFiatExchangeRate.newBuilder()
                .setCurrencyCode(code).setExchangeRate(value).setTimestamp(now()),
        )
        .setSignature(FILLER)
        .build()

    private fun reserve(mint: Mint, supply: Long) = Currency.VerifiedLaunchpadCurrencyReserveState.newBuilder()
        .setReserveState(
            Currency.LaunchpadCurrencyReserveState.newBuilder()
                .setMint(mint.accountId()).setSupplyFromBonding(supply).setTimestamp(now()),
        )
        .setSignature(FILLER)
        .build()

    // Timeline

    /** Moves the server to the scenario's `release` answers, once. */
    fun release() {
        val moment = moment("release") ?: throw ScriptedViolation("$scenarioId has nothing to release")
        if (isReleased) throw ScriptedViolation("$scenarioId was already released")
        if (moment.sendState != null && !sendIsFunded()) throw ScriptedViolation("released before the send was funded")
        if (moment.sendState != null && scenarioId in RESTART_SCENARIOS && !isResumed) {
            throw ScriptedViolation("released before the restart")
        }
        if (moment.fxRate != null && swaps.isNotEmpty()) throw ScriptedViolation("terms changed after money moved")
        isReleased = true
        apply(moment)
    }

    private fun moment(on: String) = seed.timeline.singleOrNull { it.on == on }

    private fun apply(moment: WithdrawSeed.Moment) {
        moment.sendState?.let { sendState = it }
        moment.withdrawalFeeUsdfQuarks?.let { flatFeeQuarks = it }
        moment.poolSellFeeBps?.let { poolFees += it }
        moment.userFlagsResult?.let {
            if (it != "DENIED") throw ScriptedViolation("unknown user flags result $it")
            flagsDenied = true
        }
        moment.fxRate?.let { rate ->
            fxRate = rate
            // A payment priced at the old rate has to be refused.
            servedRates.removeAll { it.exchangeRate.currencyCode == seed.currency.lowercase() }
        }
    }

    // Restart

    /** What the next process needs to go on answering. Public values only: never a key or a seed. */
    @Serializable
    class Snapshot(val owner: String, val balances: Map<String, Long>, val swaps: List<Swap>) {
        @Serializable
        class Swap(
            val id: String,
            val step: Int,
            val metadata: String,
            val proof: String,
            val fundingId: String,
        )
    }

    /** Ends this process's money calls and returns the state to carry over the restart. */
    fun sealForRestart(owner: ByteString?): Snapshot {
        if (scenarioId !in RESTART_SCENARIOS) throw ScriptedViolation("$scenarioId does not restart")
        if (isResumed) throw ScriptedViolation("a run restarts once")
        if (isSealed) throw ScriptedViolation("the restart is already prepared")
        if (openStream != null || !sendIsFunded()) throw ScriptedViolation("a restart needs a funded send")
        val login = owner ?: throw ScriptedViolation("a restart needs a login")
        isSealed = true
        return Snapshot(
            owner = login.hex(),
            balances = balances.entries.associate { (mint, quarks) -> mint.bytes.toByteArray().hex() to quarks },
            swaps = swaps.values.map { Snapshot.Swap(it.id.hex(), it.step, it.metadata.hex(), it.proof.hex(), it.fundingId) },
        )
    }

    /** Takes over from the process that made [snapshot]. Only reads are answered from here on. */
    fun resume(snapshot: Snapshot) {
        if (scenarioId !in RESTART_SCENARIOS) throw ScriptedViolation("$scenarioId does not restart")
        val restored = snapshot.balances.mapKeys { (mint, _) -> Mint(mint.hexBytes().toList()) }
        if (restored.keys != balances.keys || snapshot.swaps.map { it.step } != steps.indices.toList()) {
            throw ScriptedViolation("the restart state does not fit $scenarioId")
        }
        balances += restored
        snapshot.swaps.forEach {
            record(RecordedSwap(it.id.bytes(), it.step, it.metadata.bytes(), it.proof.bytes(), it.fundingId, isFunded = true))
        }
        // Every sale is funded by now, so the supplies follow from the steps and need no saved copy.
        steps.filter { it.isSale }.forEach(::burn)
        isResumed = true
        moment("resume")?.let(::apply) ?: throw ScriptedViolation("$scenarioId has no resume state")
    }

    private companion object {
        /** The app stores these signatures and never checks them. */
        val FILLER: Signature = Signature.newBuilder().setValue(ByteString.copyFrom(ByteArray(64))).build()

        fun now(): Timestamp = Instant.now().let {
            Timestamp.newBuilder().setSeconds(it.epochSecond).setNanos(it.nano).build()
        }
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun ByteString.hex() = toByteArray().hex()
internal fun String.bytes(): ByteString = ByteString.copyFrom(hexBytes())

internal fun PublicKey.value(): ByteString = ByteString.copyFrom(bytes.toByteArray())
internal fun PublicKey.accountId(): SolanaAccountId = SolanaAccountId.newBuilder().setValue(value()).build()
