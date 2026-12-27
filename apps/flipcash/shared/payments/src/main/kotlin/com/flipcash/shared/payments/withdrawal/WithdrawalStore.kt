package com.flipcash.shared.payments.withdrawal

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flipcash.app.core.storage.PreferencesFiles
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import javax.inject.Inject
import javax.inject.Singleton

/** What the store holds for an account. */
sealed interface StoredWithdrawal {
    /**
     * @property results one per swipe that ended, oldest first. None is dropped or replaced: a review can
     *   be swiped again long after others, and its result is what stops that sending twice.
     */
    data class Available(
        val attempt: WithdrawalAttempt?,
        val results: List<WithdrawalResult>,
        /** One per sale read back final that the credit-lag hold still tracks, in the order they finalized. */
        val lagSales: List<WithdrawalLagSale> = emptyList(),
    ) : StoredWithdrawal {
        /** The latest swipe's result on [authorizationId]. A final one is always the latest. */
        fun result(authorizationId: String): WithdrawalResult? =
            results.lastOrNull { it.authorization.id == authorizationId }

        /** The result of the swipe at [startedAtMillis] on [authorizationId]. */
        fun result(authorizationId: String, startedAtMillis: Long): WithdrawalResult? =
            results.firstOrNull { it.answers(authorizationId, startedAtMillis) }

        /** The oldest outcome that isn't both reported and seen. */
        val undelivered: WithdrawalResult? get() = results.firstOrNull { !it.reported || !it.seen }
    }

    /**
     * The record couldn't be read or understood. It may name a swap in flight, so this is never
     * treated as nothing kept.
     */
    data class Unreadable(val cause: Throwable) : StoredWithdrawal
}

/**
 * Keeps one attempt per account until it ends, then its result. Every call names the account the
 * attempt was authorised by, never whichever is signed in, and every write names the record it
 * replaces, so a write from a run that lost its place changes nothing.
 *
 * Every write reads the record again and changes it in one step that no other write can come between. One that
 * returned true survives the app being killed: it was synced to a scratch file, which then took the record's place.
 * DataStore doesn't sync the folder after that, so a phone that loses power or restarts without shutting down can
 * bring back an older record, or none. [allowFunding] syncs the folder before it returns true, and returns false when
 * that fails, so every swap whose funding is signed is named in a record that is on disk. A later write can still be
 * lost. The record that comes back names those swaps, and what the lookups find on the server settles them.
 *
 * What the record says about paying a swap ([WithdrawalSwapFunding]) is only changed by [allowFunding] and [letGo].
 * A copy read before one of them still names the same record, and saving it leaves that as it is.
 */
interface WithdrawalStore {
    suspend fun read(account: String): StoredWithdrawal

    /**
     * Replaces [expected] with [next]. False, writing nothing, when the record isn't [expected], one of its swaps
     * was [let go][letGo], [next] leaves out one whose funding may be signed, or the write fails.
     * [lag] is applied to the credit-lag records in the same write, so a record can't be kept without the state it
     * describes, nor the state without its record.
     */
    suspend fun replace(
        account: String,
        expected: WithdrawalAttempt?,
        next: WithdrawalAttempt,
        lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale> = { it },
    ): Boolean

    /**
     * Asked by everything about to sign the funding of [attempt]'s swap in flight. True once the record says that it
     * may be signed and the folder it is in has been synced. False, and it must not be, when the record isn't that
     * swipe with that swap in flight, one of its swaps was [let go][letGo], or the write or the sync fails. After a
     * failed sync the record may already say that it may be signed, and asking again syncs again.
     */
    suspend fun allowFunding(account: String, attempt: WithdrawalAttempt): Boolean

    /**
     * Gives up on [attempt]'s swap in flight, so that [allowFunding] refuses it from here on, and returns the record
     * as it is now, for [finish] to clear. Null, changing nothing, when the record isn't [attempt], its funding may
     * have been signed, it doesn't say, or the write fails.
     */
    suspend fun letGo(account: String, attempt: WithdrawalAttempt): WithdrawalAttempt?

    /** Replaces the credit-lag records [expected] with [next]. False, writing nothing, when they aren't [expected] or the write fails. */
    suspend fun replaceLag(account: String, expected: List<WithdrawalLagSale>, next: List<WithdrawalLagSale>): Boolean

    /**
     * Removes [expected] and adds [result], in one write. False, writing nothing, when the record isn't
     * [expected], the write fails, that swipe already has a result, or its authorization has a
     * [final][WithdrawalResult.isFinal] one.
     */
    suspend fun finish(
        account: String,
        expected: WithdrawalAttempt?,
        result: WithdrawalResult,
        lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale> = { it },
    ): Boolean

    /**
     * Marks the result of [authorizationId] for the swipe at [startedAtMillis] as having reached [delivery].
     * True only for the call that marked it. Another swipe's result under the same id is left as it is.
     */
    suspend fun mark(
        account: String,
        authorizationId: String,
        startedAtMillis: Long,
        delivery: WithdrawalDelivery,
    ): Boolean
}

/** Where a result has got to. The two are separate so that dying between them loses neither. */
enum class WithdrawalDelivery {
    /** It is in analytics. */
    Reported,

    /** A screen has shown it. */
    Seen,
}

internal fun WithdrawalResult.reached(delivery: WithdrawalDelivery): Boolean = when (delivery) {
    WithdrawalDelivery.Reported -> reported
    WithdrawalDelivery.Seen -> seen
}

internal fun WithdrawalResult.marked(delivery: WithdrawalDelivery): WithdrawalResult = when (delivery) {
    WithdrawalDelivery.Reported -> copy(reported = true)
    WithdrawalDelivery.Seen -> copy(seen = true)
}

/** Whether this is the result of [authorizationId] for the swipe at [startedAtMillis]. */
internal fun WithdrawalResult.answers(authorizationId: String, startedAtMillis: Long): Boolean =
    authorization.id == authorizationId && this.startedAtMillis == startedAtMillis

/** Whether [result] may be kept in place of [expected]. Shared by every [WithdrawalStore.finish]. */
internal fun StoredWithdrawal.Available.accepts(expected: WithdrawalAttempt?, result: WithdrawalResult): Boolean =
    keeps(expected) &&
        result(result.authorization.id)?.isFinal != true &&
        result(result.authorization.id, result.startedAtMillis) == null

/** Whether the record is [expected], but for what it has since come to say about paying its swaps. */
private fun StoredWithdrawal.Available.keeps(expected: WithdrawalAttempt?): Boolean =
    attempt == expected?.caughtUp(attempt)

/** What to keep when [expected] is replaced by [next], or null when it may not be. Shared by every [WithdrawalStore.replace]. */
internal fun StoredWithdrawal.Available.replacing(expected: WithdrawalAttempt?, next: WithdrawalAttempt): WithdrawalAttempt? {
    if (!keeps(expected)) return null
    val legs = attempt?.legs.orEmpty()
    if (attempt?.isReleased == true) return null
    if (legs.any { leg -> leg.funding.maySign == true && next.legs.none(leg::isSameSwap) }) return null
    return next.caughtUp(attempt)
}

/** The record once [asked]'s swap in flight may be paid for, or null when it may not be. Shared by every [WithdrawalStore.allowFunding]. */
internal fun StoredWithdrawal.Available.allowingFunding(asked: WithdrawalAttempt): WithdrawalAttempt? {
    val swap = asked.inFlight ?: return null
    val kept = attempt?.takeIf { it.isSameSwipe(asked) && it.inFlight?.isSameSwap(swap) == true } ?: return null
    if (kept.isReleased) return null
    return kept.withFunding(WithdrawalSwapFunding(maySign = true), swap)
}

/** The record once [expected]'s swap in flight is given up on, or null when it may not be. Shared by every [WithdrawalStore.letGo]. */
internal fun StoredWithdrawal.Available.lettingGo(expected: WithdrawalAttempt): WithdrawalAttempt? {
    val kept = attempt?.takeIf { keeps(expected) } ?: return null
    if (kept.inFlight?.funding != WithdrawalSwapFunding.NotSigned || kept.isReleased) return null
    return kept.withFunding(WithdrawalSwapFunding(maySign = false, released = true))
}

/** An fsync of [folder] itself, which is what puts a rename inside it on disk. */
internal fun syncToDisk(
    folder: File,
    open: (Path) -> FileChannel = { FileChannel.open(it, StandardOpenOption.READ) },
) {
    open(folder.toPath()).use { it.force(true) }
}

/**
 * @property file the file [dataStore] keeps. Its folder is what [syncFolder] is given.
 * @property syncFolder puts a folder's renames on disk before it returns, and throws when it can't.
 */
@Singleton
internal class DataStoreWithdrawalStore(
    private val dataStore: DataStore<Preferences>,
    private val file: () -> File,
    private val syncFolder: (File) -> Unit = ::syncToDisk,
) : WithdrawalStore {

    @Inject
    constructor(preferencesFiles: PreferencesFiles) : this(file = { preferencesFiles.file(DATASTORE_NAME) })

    private constructor(file: () -> File) : this(PreferenceDataStoreFactory.create(produceFile = file), file)

    private val syncs = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    override suspend fun read(account: String): StoredWithdrawal = try {
        dataStore.data.first().stored(account)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        StoredWithdrawal.Unreadable(e)
    }

    override suspend fun replace(
        account: String,
        expected: WithdrawalAttempt?,
        next: WithdrawalAttempt,
        lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale>,
    ): Boolean =
        update(account, { it.replacing(expected, next) != null }) { prefs, stored ->
            require(next.authorization.account == account) { "attempt belongs to another account" }
            prefs[attemptKey(account)] = WithdrawalCodec.encode(checkNotNull(stored.replacing(expected, next)))
            val sales = lag(stored.lagSales)
            if (sales != stored.lagSales) prefs[lagKey(account)] = WithdrawalCodec.encodeLag(sales)
        }

    override suspend fun allowFunding(account: String, attempt: WithdrawalAttempt): Boolean =
        change(account) { it.allowingFunding(attempt) } != null && isFolderSynced()

    /**
     * Syncs the folder on every call, since DataStore writes nothing when the record already says what is asked. A
     * sync can't be interrupted, so it runs in [syncs], one at a time, and a caller that is out of time stops waiting
     * for it.
     */
    private suspend fun isFolderSynced(): Boolean = syncs.async {
        try {
            syncFolder(checkNotNull(file().absoluteFile.parentFile))
            true
        } catch (_: Exception) {
            false
        }
    }.await()

    override suspend fun letGo(account: String, attempt: WithdrawalAttempt): WithdrawalAttempt? =
        change(account) { it.lettingGo(attempt) }

    /** Keeps what [next] makes of the record, and returns it. Null when that is null or the write fails. */
    private suspend fun change(account: String, next: (StoredWithdrawal.Available) -> WithdrawalAttempt?): WithdrawalAttempt? {
        var changed: WithdrawalAttempt? = null
        val written = edit { prefs ->
            changed = next(prefs.stored(account))
            changed?.let { prefs[attemptKey(account)] = WithdrawalCodec.encode(it) }
        }
        return changed.takeIf { written }
    }

    override suspend fun replaceLag(
        account: String,
        expected: List<WithdrawalLagSale>,
        next: List<WithdrawalLagSale>,
    ): Boolean = update(account, { it.lagSales == expected }) { prefs, _ ->
        prefs[lagKey(account)] = WithdrawalCodec.encodeLag(next)
    }

    override suspend fun finish(
        account: String,
        expected: WithdrawalAttempt?,
        result: WithdrawalResult,
        lag: (List<WithdrawalLagSale>) -> List<WithdrawalLagSale>,
    ): Boolean =
        update(account, { it.accepts(expected, result) }) { prefs, stored ->
            require(result.authorization.account == account) { "result belongs to another account" }
            prefs.remove(attemptKey(account))
            prefs[resultsKey(account)] = WithdrawalCodec.encode(stored.results + result)
            val sales = lag(stored.lagSales)
            if (sales != stored.lagSales) prefs[lagKey(account)] = WithdrawalCodec.encodeLag(sales)
        }

    override suspend fun mark(
        account: String,
        authorizationId: String,
        startedAtMillis: Long,
        delivery: WithdrawalDelivery,
    ): Boolean {
        var marked = false
        val written = edit { prefs ->
            marked = false
            val results = prefs.stored(account).results
            val updated = results.map { result ->
                if (!result.answers(authorizationId, startedAtMillis) || result.reached(delivery)) return@map result
                marked = true
                result.marked(delivery)
            }
            if (marked) prefs[resultsKey(account)] = WithdrawalCodec.encode(updated)
        }
        return written && marked
    }

    private suspend fun update(
        account: String,
        accepts: (StoredWithdrawal.Available) -> Boolean,
        write: (MutablePreferences, StoredWithdrawal.Available) -> Unit,
    ): Boolean {
        var matched = false
        val written = edit { prefs ->
            // Decoding first: a record that can't be read throws here, and is left as it is.
            val stored = prefs.stored(account)
            matched = accepts(stored)
            if (matched) write(prefs, stored)
        }
        return written && matched
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit): Boolean = try {
        dataStore.edit { block(it) }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private fun Preferences.stored(account: String) = StoredWithdrawal.Available(
        attempt = this[attemptKey(account)]?.let(WithdrawalCodec::attempt)?.also { it.authorization.requireAccount(account) },
        results = this[resultsKey(account)]?.let(WithdrawalCodec::results).orEmpty()
            .onEach { it.authorization.requireAccount(account) },
        lagSales = this[lagKey(account)]?.let(WithdrawalCodec::lagSales).orEmpty(),
    )

    private fun WithdrawalAuthorization.requireAccount(expected: String) =
        require(account == expected) { "record belongs to another account" }

    internal companion object {
        const val DATASTORE_NAME = "withdrawal_attempts"

        fun attemptKey(account: String) = stringPreferencesKey("attempt-$account")
        fun resultsKey(account: String) = stringPreferencesKey("results-$account")
        fun lagKey(account: String) = stringPreferencesKey("lag-$account")
    }
}

/**
 * The stored form: a version line, `name=value` lines with `|` between fields, and a closing line that
 * a truncated record lacks. Decoding throws on anything it doesn't know.
 */
@OptIn(ExperimentalStdlibApi::class)
internal object WithdrawalCodec {
    private const val VERSION = "v2"
    private const val END = "end"
    private const val SEPARATOR = '|'

    fun encode(attempt: WithdrawalAttempt): String = document {
        row("started", attempt.startedAtMillis)
        authorization(attempt.authorization)
        for (sell in attempt.sells) {
            row(
                "sell", sell.from.base58(), hex(sell.swapId), sell.fundingIntentId.toByteArray().toHexString(),
                sell.quarks, sell.proceedsUsdMicros, sell.heldQuarks, sell.dollarsUsdMicros, sell.state.name,
                sell.soldUsdMicros ?: NOT_KEPT, sell.funding.maySign ?: NOT_KEPT, sell.funding.released,
            )
        }
        attempt.withdrawal?.let {
            row(
                "send", hex(it.swapId), it.fundingIntentId.toByteArray().toHexString(), it.sendUsdMicros ?: NOT_KEPT,
                it.funding.maySign ?: NOT_KEPT, it.funding.released,
            )
        }
    }

    fun encode(results: List<WithdrawalResult>): String = document {
        for (result in results) {
            row(
                "result", result.startedAtMillis, result.failure?.name ?: SENT, result.completedSells,
                result.balanceAtOrBelowFee, result.reported, result.seen, result.sentUsdMicros ?: NOT_KEPT,
            )
            authorization(result.authorization)
            // The time, the Dollars each sale was made over, then `mint:quarks` for each token sold. A row from before
            // the tokens were kept has only Dollars after the time. Sales over the same figures are kept once.
            result.heldSales?.let { held ->
                row(
                    "held", held.releasedAtMillis,
                    *held.dollarsBeforeUsdMicros.distinct().toTypedArray(),
                    *held.soldTokens.distinct().map { "${it.from.base58()}$TOKEN_SEPARATOR${it.heldQuarks}" }.toTypedArray(),
                )
            }
        }
    }

    /** One row per sale: id, finalized time, the Dollars it was made over, what it should deliver, proven, void. */
    fun encodeLag(sales: List<WithdrawalLagSale>): String = document {
        for (sale in sales) {
            row(
                "lag", sale.id, sale.finalizedAtMs ?: NOT_KEPT, sale.dollarsBefore ?: NOT_KEPT,
                sale.expectedDelivered ?: NOT_KEPT, sale.proven, sale.void,
            )
        }
    }

    fun lagSales(text: String): List<WithdrawalLagSale> {
        val rows = Rows(text)
        val sales = rows.all("lag", 6).map {
            WithdrawalLagSale(
                id = it[0],
                finalizedAtMs = it[1].kept()?.toLong(),
                dollarsBefore = it[2].kept()?.toLong(),
                expectedDelivered = it[3].kept()?.toLong(),
                proven = it[4].toBooleanStrict(),
                void = it[5].toBooleanStrict(),
            )
        }
        rows.done()
        return sales
    }

    fun attempt(text: String): WithdrawalAttempt {
        val rows = Rows(text)
        val started = rows.take("started", 1)[0].toLong()
        val authorization = rows.authorization()
        val sells = rows.all("sell", 8..11).map {
            WithdrawalSellRecord(
                from = Mint(it[0]),
                swapId = SwapId(bytes(it[1])),
                fundingIntentId = bytes(it[2]),
                quarks = it[3].toLong(),
                proceedsUsdMicros = it[4].toLong(),
                heldQuarks = it[5].toLong(),
                dollarsUsdMicros = it[6].toLong(),
                state = WithdrawalSellState.valueOf(it[7]),
                // Eight fields: written before the sale's gross worth was kept.
                soldUsdMicros = it.getOrNull(8).kept()?.toLong(),
                funding = funding(it.drop(9)),
            )
        }
        val send = rows.all("send", 2..5).map {
            // Two fields: written before the send could be less than the approved one.
            WithdrawalSendRecord(SwapId(bytes(it[0])), bytes(it[1]), it.getOrNull(2).kept()?.toLong(), funding(it.drop(3)))
        }
        rows.done()
        require(send.size <= 1) { "more than one send" }
        require(sells.map { it.from to it.quarks } == authorization.sells.take(sells.size).map { it.from to it.quarks }) {
            "sells don't match the authorization"
        }
        return WithdrawalAttempt(started, authorization, sells, send.singleOrNull())
    }

    /** Whether funding may be signed, then whether the swap was let go; neither on a row written before they were kept. */
    private fun funding(fields: List<String>): WithdrawalSwapFunding {
        if (fields.isEmpty()) return WithdrawalSwapFunding()
        require(fields.size == 2) { "a swap's funding is cut short" }
        return WithdrawalSwapFunding(fields[0].kept()?.toBooleanStrict(), fields[1].toBooleanStrict())
    }

    fun results(text: String): List<WithdrawalResult> {
        val rows = Rows(text)
        val results = buildList {
            while (rows.next == "result") {
                val fields = rows.take("result", 5..7)
                add(
                    WithdrawalResult(
                        startedAtMillis = fields[0].toLong(),
                        failure = fields[1].takeIf { it != SENT }?.let(WithdrawalFailure::valueOf),
                        completedSells = fields[2].toInt(),
                        balanceAtOrBelowFee = fields[3].toBooleanStrict(),
                        reported = fields[4].toBooleanStrict(),
                        // Five fields: written when one mark meant both.
                        seen = (fields.getOrNull(5) ?: fields[4]).toBooleanStrict(),
                        sentUsdMicros = fields.getOrNull(6).kept()?.toLong(),
                        authorization = rows.authorization(),
                        // Absent on a result that kept no sale, and on one written before sales were remembered.
                        heldSales = if (rows.next == "held") {
                            // However many the result let go of: the encoder writes every one of them.
                            rows.take("held", 2..Int.MAX_VALUE).let { held ->
                                val (tokens, dollars) = held.drop(1).partition { TOKEN_SEPARATOR in it }
                                WithdrawalHeldSales(
                                    releasedAtMillis = held[0].toLong(),
                                    dollarsBeforeUsdMicros = dollars.map(String::toLong),
                                    soldTokens = tokens.map {
                                        WithdrawalHeldToken(Mint(it.substringBefore(TOKEN_SEPARATOR)), it.substringAfter(TOKEN_SEPARATOR).toLong())
                                    },
                                )
                            }
                        } else {
                            null
                        },
                    ),
                )
            }
        }
        rows.done()
        return results
    }

    private fun StringBuilder.authorization(value: WithdrawalAuthorization) {
        row(
            "authorization", value.id, value.account, value.currency.name, value.amountMicros,
            value.fx.toRawBits(), value.grossUsdMicros, value.feeUsdMicros, value.dollarsUsdMicros,
            value.destination.base58(), value.destinationOwner.base58(),
            *listOfNotNull<Any>(
                value.terms.tag?.let { value.amountUsdMicros },
                value.terms.tag,
                value.terms.tag?.let { value.plannedDollarsUsdMicros },
            ).toTypedArray(),
        )
        for (sell in value.sells) {
            row("leg", sell.from.base58(), sell.quarks, sell.proceedsUsdMicros, sell.sellFeeBps ?: NOT_KEPT, sell.soldUsdMicros ?: NOT_KEPT)
        }
    }

    private fun Rows.authorization(): WithdrawalAuthorization {
        // Ten fields: written by an earlier build. Twelve: the amount entered in USD micros, then the terms tag.
        // Thirteen: then the Dollars the swipe was planned from.
        val fields = take("authorization", 10..13)
        require(fields.size != 11) { "authorization has 11 fields" }
        val terms = if (fields.size == 10) {
            WithdrawalTerms.Untagged
        } else {
            requireNotNull(WithdrawalTerms.entries.firstOrNull { it.tag == fields[11] }) { "unknown terms tag" }
        }
        val send = fields[5].toLong()
        val fee = fields[6].toLong()
        // A send at or under the flat fee leaves nothing to net, whichever build wrote it.
        require(send > fee) { "send is at or under the fee" }
        val amountUsd = if (terms == WithdrawalTerms.AmountIncludesFees) fields[10].toLong() else send
        require(send <= amountUsd) { "send is over the amount" }
        return WithdrawalAuthorization(
            id = fields[0],
            account = fields[1],
            currency = CurrencyCode.valueOf(fields[2]),
            amountMicros = fields[3].toLong(),
            fx = Double.fromBits(fields[4].toLong()),
            grossUsdMicros = fields[5].toLong(),
            feeUsdMicros = fields[6].toLong(),
            dollarsUsdMicros = fields[7].toLong(),
            destination = PublicKey(fields[8]),
            destinationOwner = PublicKey(fields[9]),
            terms = terms,
            amountUsdMicros = amountUsd,
            plannedDollarsUsdMicros = fields.getOrNull(12)?.toLong(),
            sells = all("leg", 3..5).map {
                // Three fields: written before the sell fee was kept. Four: before the sale's gross worth was.
                AuthorizedSell(Mint(it[0]), it[1].toLong(), it[2].toLong(), it.getOrNull(3).kept()?.toInt(), it.getOrNull(4).kept()?.toLong())
            },
        )
    }

    private fun document(body: StringBuilder.() -> Unit): String = buildString {
        appendLine(VERSION)
        body()
        append(END)
    }

    private fun StringBuilder.row(name: String, vararg fields: Any) {
        append(name).append('=').appendLine(fields.joinToString(SEPARATOR.toString()))
    }

    private fun String?.kept(): String? = takeIf { it != NOT_KEPT }

    private fun hex(id: SwapId): String = id.value.toByteArray().toHexString()

    private fun bytes(hex: String): List<Byte> = hex.hexToByteArray().toList()

    private class Rows(text: String) {
        private val lines = ArrayDeque(text.lines())

        init {
            require(lines.removeFirst() == VERSION) { "unknown record version" }
            require(lines.removeLastOrNull() == END) { "record is cut short" }
        }

        val next: String? get() = lines.firstOrNull()?.substringBefore('=')

        fun take(name: String, count: Int): List<String> = take(name, count..count)

        fun take(name: String, count: IntRange): List<String> {
            require(next == name) { "expected $name" }
            val fields = lines.removeFirst().substringAfter('=').split(SEPARATOR)
            require(fields.size in count) { "$name has ${fields.size} fields" }
            return fields
        }

        fun all(name: String, count: Int): List<List<String>> = all(name, count..count)

        fun all(name: String, count: IntRange): List<List<String>> = buildList {
            while (next == name) add(take(name, count))
        }

        fun done() = require(lines.isEmpty()) { "unexpected ${next}" }
    }

    private const val SENT = "Sent"
    private const val TOKEN_SEPARATOR = ':'
    private const val NOT_KEPT = "none"
}
