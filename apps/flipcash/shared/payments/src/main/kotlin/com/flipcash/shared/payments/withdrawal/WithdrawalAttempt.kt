package com.flipcash.shared.payments.withdrawal

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.services.user.UserManager
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the user reviewed before the swipe. A submit only sends when the money it would send still
 * matches these: [currency], [amountMicros], [flatFeeUsdMicros], [destination] and
 * [destinationOwner] exactly, and [receiveMicros] within [WithdrawalQuoteLanding].
 *
 * @property amountMicros the amount entered, in [currency] micros. The withdrawal debits it from
 *   Dollars after converting it to USD at the current rate.
 * @property receiveMicros what the review showed arriving, in [currency] micros.
 * @property flatFeeUsdMicros the flat withdrawal fee, in USD micros.
 */
data class WithdrawalTerms(
    val currency: CurrencyCode,
    val amountMicros: Long,
    val receiveMicros: Long,
    val flatFeeUsdMicros: Long,
    val destination: PublicKey,
    val destinationOwner: PublicKey,
)

/** A sell this attempt submitted, or is about to submit, to convert a balance into Dollars. */
data class WithdrawalSellRecord(
    val from: Mint,
    val swapId: SwapId,
    val fundingIntentId: List<Byte>,
)

/** The USDF to USDC swap that sends the withdrawal, kept from before it is submitted. */
data class WithdrawalSendRecord(
    val swapId: SwapId,
    val fundingIntentId: List<Byte>,
    /** The Dollars it debits, in USD micros. */
    val usdMicros: Long,
)

/**
 * One swipe's withdrawal, kept from the swipe until its outcome is known, so a retry, Check Status
 * or a relaunch asks the server about its swaps instead of selling or sending twice.
 *
 * @property startedAtMillis when the user swiped. A retry or resume never moves it: the
 *   Still Processing clock counts from here, time in the background included.
 * @property fx the rate this attempt priced at, once read; it values the analytics amount.
 * @property sells the sells whose outcome isn't known yet. A sell leaves the list once it
 *   finalises (counted in [completedSells]) or the server fails or cancels it.
 */
data class WithdrawalAttempt(
    val startedAtMillis: Long,
    val terms: WithdrawalTerms,
    val fx: Double? = null,
    val sells: List<WithdrawalSellRecord> = emptyList(),
    val completedSells: Int = 0,
    val withdrawal: WithdrawalSendRecord? = null,
)

/**
 * Where the signed-in account's [WithdrawalAttempt] lives. One attempt per account at a time.
 */
interface WithdrawalStore {
    /** The signed-in account's kept attempt, or null. */
    suspend fun attempt(): WithdrawalAttempt?

    /** Replaces the kept attempt. False when it could not be written, so nothing may be sent. */
    suspend fun put(attempt: WithdrawalAttempt): Boolean

    /**
     * Removes the attempt that started at [startedAtMillis]. True only for the call that removed
     * it, so an outcome is reported once however many callers reach it.
     */
    suspend fun finish(startedAtMillis: Long): Boolean
}

/** [WithdrawalStore] in a preferences file, keyed by account, as the collection-funding store is. */
@OptIn(ExperimentalStdlibApi::class)
@Singleton
internal class DataStoreWithdrawalStore(
    private val dataStore: DataStore<Preferences>,
    private val currentOwner: () -> String?,
) : WithdrawalStore {

    @Inject
    constructor(preferencesFiles: PreferencesFiles, userManager: UserManager) : this(
        dataStore = PreferenceDataStoreFactory.create(
            produceFile = { preferencesFiles.file(DATASTORE_NAME) },
        ),
        currentOwner = { userManager.accountId?.hexEncodedString() },
    )

    private val data: Flow<Preferences>
        get() = dataStore.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    override suspend fun attempt(): WithdrawalAttempt? {
        val owner = currentOwner() ?: return null
        return data.first()[key(owner)]?.let(::decode)
    }

    override suspend fun put(attempt: WithdrawalAttempt): Boolean {
        val owner = currentOwner() ?: return false
        return try {
            dataStore.edit { it[key(owner)] = encode(attempt) }
            true
        } catch (error: IOException) {
            false
        }
    }

    override suspend fun finish(startedAtMillis: Long): Boolean {
        val owner = currentOwner() ?: return false
        var removed = false
        try {
            // One edit reads and removes, so two callers can't both remove the same attempt.
            dataStore.edit { prefs ->
                val kept = prefs[key(owner)]?.let(::decode)
                if (kept?.startedAtMillis == startedAtMillis) {
                    prefs.remove(key(owner))
                    removed = true
                }
            }
        } catch (error: IOException) {
            return false
        }
        return removed
    }

    private fun key(owner: String) = stringPreferencesKey("$ATTEMPT_PREFIX$owner")

    internal companion object {
        const val DATASTORE_NAME = "withdrawal_attempts"
        private const val ATTEMPT_PREFIX = "attempt-"
        private const val SEPARATOR = "|"
        private const val VERSION = "v1"

        /** One field per line, `name=value`; a sell repeats its line. */
        fun encode(attempt: WithdrawalAttempt): String = buildList {
            val terms = attempt.terms
            add(VERSION)
            add("started=${attempt.startedAtMillis}")
            add("currency=${terms.currency.name}")
            add("amount=${terms.amountMicros}")
            add("receive=${terms.receiveMicros}")
            add("fee=${terms.flatFeeUsdMicros}")
            add("destination=${terms.destination.base58()}")
            add("destinationOwner=${terms.destinationOwner.base58()}")
            attempt.fx?.let { add("fx=${it.toRawBits()}") }
            add("completed=${attempt.completedSells}")
            attempt.sells.forEach { sell ->
                add(
                    "sell=" + listOf(
                        sell.from.base58(),
                        sell.swapId.value.hexEncodedString(),
                        sell.fundingIntentId.hexEncodedString(),
                    ).joinToString(SEPARATOR),
                )
            }
            attempt.withdrawal?.let { send ->
                add(
                    "withdrawal=" + listOf(
                        send.swapId.value.hexEncodedString(),
                        send.fundingIntentId.hexEncodedString(),
                        send.usdMicros.toString(),
                    ).joinToString(SEPARATOR),
                )
            }
        }.joinToString("\n")

        /** Null for a value this build can't read; the attempt is then treated as absent. */
        fun decode(value: String): WithdrawalAttempt? = runCatching {
            val lines = value.split("\n")
            if (lines.firstOrNull() != VERSION) return null
            val fields = lines.drop(1).map { it.substringBefore('=') to it.substringAfter('=') }
            fun one(name: String): String = fields.first { it.first == name }.second
            fun optional(name: String): String? = fields.firstOrNull { it.first == name }?.second
            WithdrawalAttempt(
                startedAtMillis = one("started").toLong(),
                terms = WithdrawalTerms(
                    currency = CurrencyCode.valueOf(one("currency")),
                    amountMicros = one("amount").toLong(),
                    receiveMicros = one("receive").toLong(),
                    flatFeeUsdMicros = one("fee").toLong(),
                    destination = PublicKey(one("destination")),
                    destinationOwner = PublicKey(one("destinationOwner")),
                ),
                fx = optional("fx")?.let { Double.fromBits(it.toLong()) },
                sells = fields.filter { it.first == "sell" }.map { (_, sell) ->
                    val (from, swapId, funding) = sell.split(SEPARATOR)
                    WithdrawalSellRecord(
                        from = Mint(from),
                        swapId = SwapId(swapId.hexToByteArray().toList()),
                        fundingIntentId = funding.hexToByteArray().toList(),
                    )
                },
                completedSells = one("completed").toInt(),
                withdrawal = optional("withdrawal")?.let { send ->
                    val (swapId, funding, usd) = send.split(SEPARATOR)
                    WithdrawalSendRecord(
                        swapId = SwapId(swapId.hexToByteArray().toList()),
                        fundingIntentId = funding.hexToByteArray().toList(),
                        usdMicros = usd.toLong(),
                    )
                },
            )
        }.getOrNull()

        private fun List<Byte>.hexEncodedString(): String = toByteArray().toHexString()
    }
}
