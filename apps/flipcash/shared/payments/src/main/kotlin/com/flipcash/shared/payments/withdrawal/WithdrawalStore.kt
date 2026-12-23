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
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** What the store holds for an account. */
sealed interface StoredWithdrawal {
    /** @property results the latest outcomes, oldest first. */
    data class Available(
        val attempt: WithdrawalAttempt?,
        val results: List<WithdrawalResult>,
    ) : StoredWithdrawal {
        fun result(authorizationId: String): WithdrawalResult? =
            results.firstOrNull { it.authorization.id == authorizationId }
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
 */
interface WithdrawalStore {
    suspend fun read(account: String): StoredWithdrawal

    /** Replaces [expected] with [next]. False, writing nothing, when the record isn't [expected] or the write fails. */
    suspend fun replace(account: String, expected: WithdrawalAttempt?, next: WithdrawalAttempt): Boolean

    /**
     * Removes [expected] and keeps [result] under its authorization id, in one write. False, writing
     * nothing, when the record isn't [expected] or the write fails.
     */
    suspend fun finish(account: String, expected: WithdrawalAttempt?, result: WithdrawalResult): Boolean

    /** Marks the result of [authorizationId] reported. True only for the call that marked it. */
    suspend fun markReported(account: String, authorizationId: String): Boolean
}

@Singleton
internal class DataStoreWithdrawalStore(
    private val dataStore: DataStore<Preferences>,
) : WithdrawalStore {

    @Inject
    constructor(preferencesFiles: PreferencesFiles) : this(
        PreferenceDataStoreFactory.create(produceFile = { preferencesFiles.file(DATASTORE_NAME) }),
    )

    override suspend fun read(account: String): StoredWithdrawal = try {
        dataStore.data.first().stored(account)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        StoredWithdrawal.Unreadable(e)
    }

    override suspend fun replace(account: String, expected: WithdrawalAttempt?, next: WithdrawalAttempt): Boolean =
        update(account, expected) { prefs, _ ->
            require(next.authorization.account == account) { "attempt belongs to another account" }
            prefs[attemptKey(account)] = WithdrawalCodec.encode(next)
        }

    override suspend fun finish(account: String, expected: WithdrawalAttempt?, result: WithdrawalResult): Boolean =
        update(account, expected) { prefs, stored ->
            require(result.authorization.account == account) { "result belongs to another account" }
            prefs.remove(attemptKey(account))
            val others = stored.results.filter { it.authorization.id != result.authorization.id }
            prefs[resultsKey(account)] = WithdrawalCodec.encode((others + result).takeLast(KEPT_RESULTS))
        }

    override suspend fun markReported(account: String, authorizationId: String): Boolean {
        var marked = false
        val written = edit { prefs ->
            marked = false
            val results = prefs.stored(account).results
            val updated = results.map { result ->
                if (result.authorization.id != authorizationId || result.reported) return@map result
                marked = true
                result.copy(reported = true)
            }
            if (marked) prefs[resultsKey(account)] = WithdrawalCodec.encode(updated)
        }
        return written && marked
    }

    private suspend fun update(
        account: String,
        expected: WithdrawalAttempt?,
        write: (MutablePreferences, StoredWithdrawal.Available) -> Unit,
    ): Boolean {
        var matched = false
        val written = edit { prefs ->
            // Decoding first: a record that can't be read throws here, and is left as it is.
            val stored = prefs.stored(account)
            matched = stored.attempt == expected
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
    )

    private fun WithdrawalAuthorization.requireAccount(expected: String) =
        require(account == expected) { "record belongs to another account" }

    internal companion object {
        const val DATASTORE_NAME = "withdrawal_attempts"

        /** Enough for a swipe delivered again after others; older results are only history. */
        const val KEPT_RESULTS = 16

        fun attemptKey(account: String) = stringPreferencesKey("attempt-$account")
        fun resultsKey(account: String) = stringPreferencesKey("results-$account")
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
            )
        }
        attempt.withdrawal?.let { row("send", hex(it.swapId), it.fundingIntentId.toByteArray().toHexString()) }
    }

    fun encode(results: List<WithdrawalResult>): String = document {
        for (result in results) {
            row(
                "result", result.startedAtMillis, result.failure?.name ?: SENT, result.completedSells,
                result.balanceAtOrBelowFee, result.reported,
            )
            authorization(result.authorization)
        }
    }

    fun attempt(text: String): WithdrawalAttempt {
        val rows = Rows(text)
        val started = rows.take("started", 1)[0].toLong()
        val authorization = rows.authorization()
        val sells = rows.all("sell", 8).map {
            WithdrawalSellRecord(
                from = Mint(it[0]),
                swapId = SwapId(bytes(it[1])),
                fundingIntentId = bytes(it[2]),
                quarks = it[3].toLong(),
                proceedsUsdMicros = it[4].toLong(),
                heldQuarks = it[5].toLong(),
                dollarsUsdMicros = it[6].toLong(),
                state = WithdrawalSellState.valueOf(it[7]),
            )
        }
        val send = rows.all("send", 2).map { WithdrawalSendRecord(SwapId(bytes(it[0])), bytes(it[1])) }
        rows.done()
        require(send.size <= 1) { "more than one send" }
        require(sells.map { it.from to it.quarks } == authorization.sells.take(sells.size).map { it.from to it.quarks }) {
            "sells don't match the authorization"
        }
        return WithdrawalAttempt(started, authorization, sells, send.singleOrNull())
    }

    fun results(text: String): List<WithdrawalResult> {
        val rows = Rows(text)
        val results = buildList {
            while (rows.next == "result") {
                val fields = rows.take("result", 5)
                add(
                    WithdrawalResult(
                        startedAtMillis = fields[0].toLong(),
                        failure = fields[1].takeIf { it != SENT }?.let(WithdrawalFailure::valueOf),
                        completedSells = fields[2].toInt(),
                        balanceAtOrBelowFee = fields[3].toBooleanStrict(),
                        reported = fields[4].toBooleanStrict(),
                        authorization = rows.authorization(),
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
        )
        for (sell in value.sells) row("leg", sell.from.base58(), sell.quarks, sell.proceedsUsdMicros)
    }

    private fun Rows.authorization(): WithdrawalAuthorization {
        val fields = take("authorization", 10)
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
            sells = all("leg", 3).map { AuthorizedSell(Mint(it[0]), it[1].toLong(), it[2].toLong()) },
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

    private fun hex(id: SwapId): String = id.value.toByteArray().toHexString()

    private fun bytes(hex: String): List<Byte> = hex.hexToByteArray().toList()

    private class Rows(text: String) {
        private val lines = ArrayDeque(text.lines())

        init {
            require(lines.removeFirst() == VERSION) { "unknown record version" }
            require(lines.removeLastOrNull() == END) { "record is cut short" }
        }

        val next: String? get() = lines.firstOrNull()?.substringBefore('=')

        fun take(name: String, count: Int): List<String> {
            require(next == name) { "expected $name" }
            val fields = lines.removeFirst().substringAfter('=').split(SEPARATOR)
            require(fields.size == count) { "$name has ${fields.size} fields" }
            return fields
        }

        fun all(name: String, count: Int): List<List<String>> = buildList {
            while (next == name) add(take(name, count))
        }

        fun done() = require(lines.isEmpty()) { "unexpected ${next}" }
    }

    private const val SENT = "Sent"
}
