package com.flipcash.shared.payments.request

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flipcash.app.core.backup.AccessKeyFunding.Charge
import com.flipcash.app.core.backup.AccessKeyFunding.Resolution
import com.flipcash.app.core.backup.AccessKeyHoldRecord
import com.flipcash.app.core.backup.AccessKeyHoldStore
import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.services.user.UserManager
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.core.ID
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A conversion this device has started, or is about to start, to fund a collection payment: the
 * swap id and funding intent id it was submitted under, kept so a retry asks the server about that
 * swap first instead of starting a second one.
 */
data class FundingLegRecord(
    val from: Mint,
    val to: Mint,
    val swapId: SwapId,
    val fundingIntentId: List<Byte>,
)

/**
 * A top-up this device ordered to fund a collection payment, kept from before Google Pay opens
 * until its Dollars are seen or the order is known to have failed, so a retry, a relaunch or a
 * second tap waits on it and never orders again (group-collections spec, "Adding money and
 * recovery" item 1).
 *
 * @property orderId the Coinbase order.
 * @property usdCents what the order lands, in US cents.
 * @property baselineDollarsMicros the Dollars balance, in USD micros, just before the order.
 * @property payingCurrency the currency picked for the payment, which it replans in once the
 *   Dollars land, even after a relaunch; null for a top-up an older build kept, which pays in the
 *   default currency.
 */
data class PendingTopUpRecord(
    val orderId: String,
    val usdCents: Long,
    val baselineDollarsMicros: Long,
    val payingCurrency: Mint?,
)

/**
 * What collection funding keeps across attempts and launches. Legs are keyed by payment request id
 * and live only until their swap's outcome is known; the last paid currency is the default for the
 * next collection payment.
 */
interface CollectionFundingStore {
    suspend fun legs(requestId: ID): List<FundingLegRecord>
    suspend fun put(requestId: ID, leg: FundingLegRecord)
    suspend fun remove(requestId: ID, swapId: SwapId)
    suspend fun clear(requestId: ID)

    /** The top-up ordered for [requestId] whose outcome isn't known yet, or null. [clear] keeps it. */
    suspend fun pendingTopUp(requestId: ID): PendingTopUpRecord?

    /**
     * As [pendingTopUp], but a store that can't be read throws instead of answering null, so an
     * Access Key hold never takes an unread record for "no top-up".
     */
    suspend fun readPendingTopUp(requestId: ID): PendingTopUpRecord?

    suspend fun putPendingTopUp(requestId: ID, record: PendingTopUpRecord)
    suspend fun clearPendingTopUp(requestId: ID)

    /** The currency of the last successful collection payment, or null before the first. */
    fun lastPaid(): Flow<Mint?>
    suspend fun setLastPaid(mint: Mint)
}

/**
 * [CollectionFundingStore] in a preferences file, per account, as the chat's stores are. It also
 * keeps the Access Key prompt's holds, beside the pending top-ups they wait on, under the owner the
 * coordinator opened (the account id in base58).
 */
@OptIn(ExperimentalStdlibApi::class)
@Singleton
internal class DataStoreCollectionFundingStore(
    private val dataStore: DataStore<Preferences>,
    private val owners: Flow<String?>,
    private val currentOwner: () -> String?,
) : CollectionFundingStore, AccessKeyHoldStore {

    @Inject
    constructor(preferencesFiles: PreferencesFiles, userManager: UserManager) : this(
        dataStore = PreferenceDataStoreFactory.create(
            produceFile = { preferencesFiles.file(DATASTORE_NAME) },
        ),
        owners = userManager.state.map { it.accountId?.hexEncodedString() },
        currentOwner = { userManager.accountId?.hexEncodedString() },
    )

    private val data: Flow<Preferences>
        get() = dataStore.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    override suspend fun legs(requestId: ID): List<FundingLegRecord> {
        val owner = currentOwner() ?: return emptyList()
        return data.first()[legsKey(owner, requestId)].orEmpty().mapNotNull(::decode)
    }

    override suspend fun put(requestId: ID, leg: FundingLegRecord) {
        val owner = currentOwner() ?: return
        dataStore.edit { prefs ->
            val key = legsKey(owner, requestId)
            prefs[key] = prefs[key].orEmpty() + encode(leg)
        }
    }

    override suspend fun remove(requestId: ID, swapId: SwapId) {
        val owner = currentOwner() ?: return
        dataStore.edit { prefs ->
            val key = legsKey(owner, requestId)
            val kept = prefs[key].orEmpty().filterNot { decode(it)?.swapId == swapId }.toSet()
            if (kept.isEmpty()) prefs.remove(key) else prefs[key] = kept
        }
    }

    override suspend fun clear(requestId: ID) {
        val owner = currentOwner() ?: return
        dataStore.edit { it.remove(legsKey(owner, requestId)) }
    }

    override suspend fun pendingTopUp(requestId: ID): PendingTopUpRecord? {
        val owner = currentOwner() ?: return null
        return data.first()[topUpKey(owner, requestId)]?.let(::decodeTopUp)
    }

    override suspend fun readPendingTopUp(requestId: ID): PendingTopUpRecord? {
        val owner = currentOwner() ?: return null
        return dataStore.data.first()[topUpKey(owner, requestId)]?.let(::decodeTopUp)
    }

    override suspend fun putPendingTopUp(requestId: ID, record: PendingTopUpRecord) {
        val owner = currentOwner() ?: return
        dataStore.edit { it[topUpKey(owner, requestId)] = encodeTopUp(record) }
    }

    override suspend fun clearPendingTopUp(requestId: ID) {
        val owner = currentOwner() ?: return
        dataStore.edit { it.remove(topUpKey(owner, requestId)) }
    }

    override fun lastPaid(): Flow<Mint?> =
        combine(owners.distinctUntilChanged(), data) { owner, prefs ->
            owner?.let { prefs[lastPaidKey(it)] }?.let(::Mint)
        }.distinctUntilChanged()

    override suspend fun setLastPaid(mint: Mint) {
        val owner = currentOwner() ?: return
        dataStore.edit { it[lastPaidKey(owner)] = mint.base58() }
    }

    /**
     * Reads past [data]'s catch: a read that fails must not be taken for "no holds", so the error
     * reaches the coordinator, which leaves the account unloaded. A hold that won't decode is dropped.
     */
    override suspend fun holds(owner: String): List<AccessKeyHoldRecord> {
        val prefix = holdKeyPrefix(owner)
        return dataStore.data.first().asMap().mapNotNull { (key, value) ->
            if (key.name.startsWith(prefix)) (value as? String)?.let(::decodeHold) else null
        }
    }

    override suspend fun putHold(owner: String, hold: AccessKeyHoldRecord) {
        dataStore.edit { it[holdKey(owner, hold.requestId)] = encodeHold(hold) }
    }

    override suspend fun removeHold(owner: String, requestId: String) {
        dataStore.edit { it.remove(holdKey(owner, requestId)) }
    }

    private fun holdKeyPrefix(owner: String) = "access-key-hold-$owner-"

    private fun holdKey(owner: String, requestId: String) = stringPreferencesKey(holdKeyPrefix(owner) + requestId)

    /** The cursor goes last and may hold the separator; an empty one is a cursor that was lost. */
    private fun encodeHold(hold: AccessKeyHoldRecord): String = listOf(
        hold.requestId,
        hold.startedAtMillis,
        hold.anchorAtMillis,
        hold.charge.name,
        hold.paid,
        hold.resolution?.name.orEmpty(),
        hold.cursor.orEmpty(),
    ).joinToString(SEPARATOR)

    private fun decodeHold(value: String): AccessKeyHoldRecord? = runCatching {
        val fields = value.split(SEPARATOR, limit = 7)
        AccessKeyHoldRecord(
            requestId = fields[0],
            startedAtMillis = fields[1].toLong(),
            anchorAtMillis = fields[2].toLong(),
            charge = Charge.valueOf(fields[3]),
            paid = fields[4].toBooleanStrict(),
            resolution = fields[5].takeIf { it.isNotEmpty() }?.let(Resolution::valueOf),
            cursor = fields[6].takeIf { it.isNotEmpty() },
        )
    }.getOrNull()

    private fun legsKey(owner: String, requestId: ID) =
        stringSetPreferencesKey("legs-$owner-${requestId.hexEncodedString()}")

    private fun lastPaidKey(owner: String) = stringPreferencesKey("last-paid-$owner")

    private fun topUpKey(owner: String, requestId: ID) =
        stringPreferencesKey("top-up-$owner-${requestId.hexEncodedString()}")

    /** The paying currency is a fourth field, after the three an older build writes. */
    private fun encodeTopUp(record: PendingTopUpRecord): String = listOfNotNull(
        record.orderId,
        record.usdCents,
        record.baselineDollarsMicros,
        record.payingCurrency?.base58(),
    ).joinToString(SEPARATOR)

    /**
     * A currency that won't read back is dropped on its own, so the order stays kept and a retry
     * still waits on it instead of ordering again.
     */
    private fun decodeTopUp(value: String): PendingTopUpRecord? = runCatching {
        val fields = value.split(SEPARATOR)
        val (orderId, cents, baseline) = fields
        PendingTopUpRecord(
            orderId = orderId,
            usdCents = cents.toLong(),
            baselineDollarsMicros = baseline.toLong(),
            payingCurrency = fields.getOrNull(3)?.let { runCatching { Mint(it) }.getOrNull() },
        )
    }.getOrNull()

    private fun encode(leg: FundingLegRecord): String = listOf(
        leg.from.base58(),
        leg.to.base58(),
        leg.swapId.value.hexEncodedString(),
        leg.fundingIntentId.hexEncodedString(),
    ).joinToString(SEPARATOR)

    private fun decode(value: String): FundingLegRecord? = runCatching {
        val (from, to, swapId, funding) = value.split(SEPARATOR)
        FundingLegRecord(
            from = Mint(from),
            to = Mint(to),
            swapId = SwapId(swapId.hexToByteArray().toList()),
            fundingIntentId = funding.hexToByteArray().toList(),
        )
    }.getOrNull()

    private companion object {
        const val DATASTORE_NAME = "collection_funding"
        const val SEPARATOR = "|"
    }
}

@OptIn(ExperimentalStdlibApi::class)
private fun List<Byte>.hexEncodedString(): String = toByteArray().toHexString()
