package com.flipcash.shared.payments.request

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flipcash.app.core.backup.AccessKeyFunding.Charge
import com.flipcash.app.core.backup.AccessKeyFunding.Resolution
import com.flipcash.app.core.backup.AccessKeyHoldRecord
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.core.ID
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataStoreCollectionFundingStoreTest {

    private val dir: File = createTempDirectory("collection-funding").toFile()
    private val owner = MutableStateFlow<String?>("aa01")
    private val dataStore = PreferenceDataStoreFactory.create(produceFile = { File(dir, "funding.preferences_pb") })
    private val store = DataStoreCollectionFundingStore(
        dataStore = dataStore,
        owners = owner,
        currentOwner = { owner.value },
    )

    private val requestId: ID = List(32) { 4 }
    private val other: ID = List(32) { 5 }
    private val first = FundingLegRecord(Mint(List(32) { 1 }), Mint(List(32) { 2 }), SwapId(List(32) { 3 }), List(32) { 6 })
    private val second = FundingLegRecord(Mint(List(32) { 7 }), Mint(List(32) { 2 }), SwapId(List(32) { 8 }), List(32) { 9 })

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `kept legs read back whole, per payment request`() = runTest {
        store.put(requestId, first)
        store.put(requestId, second)
        store.put(other, second)

        assertEquals(setOf(first, second), store.legs(requestId).toSet())
        assertEquals(listOf(second), store.legs(other))
    }

    @Test
    fun `removing a leg keeps the rest, and clearing drops the request`() = runTest {
        store.put(requestId, first)
        store.put(requestId, second)

        store.remove(requestId, first.swapId)
        assertEquals(listOf(second), store.legs(requestId))

        store.clear(requestId)
        assertTrue(store.legs(requestId).isEmpty())
    }

    @Test
    fun `a pending top-up reads back per request and outlives clearing the legs`() = runTest {
        val topUp = PendingTopUpRecord(
            orderId = "order-1",
            usdCents = 637,
            baselineDollarsMicros = 2_010_000,
            payingCurrency = first.from,
        )
        store.put(requestId, first)
        store.putPendingTopUp(requestId, topUp)

        store.clear(requestId)

        assertEquals(topUp, store.pendingTopUp(requestId))
        assertEquals(null, store.pendingTopUp(other))
        store.clearPendingTopUp(requestId)
        assertEquals(null, store.pendingTopUp(requestId))
    }

    @Test
    fun `a pending top-up belongs to the account that ordered it`() = runTest {
        store.putPendingTopUp(requestId, PendingTopUpRecord("order-1", 500, 0, first.from))

        owner.value = "bb02"

        assertEquals(null, store.pendingTopUp(requestId))
    }

    /** The key and value an older build wrote: order, cents and baseline, with no currency. */
    private suspend fun writeTopUp(value: String) {
        dataStore.edit { it[stringPreferencesKey("top-up-aa01-${"04".repeat(32)}")] = value }
    }

    @Test
    fun `a top-up an older build kept reads back with no paying currency`() = runTest {
        writeTopUp("order-1|637|2010000")

        assertEquals(PendingTopUpRecord("order-1", 637, 2_010_000, payingCurrency = null), store.pendingTopUp(requestId))
    }

    @Test
    fun `a top-up with no paying currency writes the fields an older build reads`() = runTest {
        store.putPendingTopUp(requestId, PendingTopUpRecord("order-1", 637, 2_010_000, payingCurrency = null))

        val written = dataStore.data.first()[stringPreferencesKey("top-up-aa01-${"04".repeat(32)}")]
        assertEquals("order-1|637|2010000", written)
    }

    @Test
    fun `a paying currency that won't read back leaves the order kept`() = runTest {
        writeTopUp("order-1|637|2010000|not-a-mint")

        assertEquals(PendingTopUpRecord("order-1", 637, 2_010_000, payingCurrency = null), store.pendingTopUp(requestId))
    }

    @Test
    fun `the last paid currency belongs to the account that paid`() = runTest {
        assertNull(store.lastPaid().first())

        store.setLastPaid(first.from)
        assertEquals(first.from, store.lastPaid().first())

        owner.value = "bb02"
        assertNull(store.lastPaid().first())
        assertTrue(store.legs(requestId).isEmpty())
    }

    // Access Key holds (item 7): kept beside the pending top-ups, restored at launch.

    private val hexRequest = "04".repeat(32)

    @Test
    fun `holds read back whole, per account`() = runTest {
        val open = AccessKeyHoldRecord(hexRequest, startedAtMillis = 1_000, anchorAtMillis = 2_000, cursor = "a|b")
        val resolved = AccessKeyHoldRecord(
            requestId = "05".repeat(32),
            startedAtMillis = 3_000,
            anchorAtMillis = 4_000,
            cursor = null,
            charge = Charge.Declined,
            paid = true,
            resolution = Resolution.NotCharged,
        )
        store.putHold("aa01", open)
        store.putHold("aa01", resolved)
        store.putHold("bb02", open.copy(startedAtMillis = 9))

        assertEquals(setOf(open, resolved), store.holds("aa01").toSet())
        assertEquals(listOf(open.copy(startedAtMillis = 9)), store.holds("bb02"))

        store.removeHold("aa01", hexRequest)
        assertEquals(listOf(resolved), store.holds("aa01"))
    }

    @Test
    fun `a hold sees the pending top-up for its request`() = runTest {
        assertFalse(store.hasPendingTopUp("aa01", hexRequest))

        store.putPendingTopUp(requestId, PendingTopUpRecord("order-1", 500, 0, first.from))

        assertTrue(store.hasPendingTopUp("aa01", hexRequest))
        assertFalse(store.hasPendingTopUp("aa01", "05".repeat(32)))
    }

    @Test
    fun `a hold for an account that is not signed in counts its top-up as pending`() = runTest {
        assertTrue(store.hasPendingTopUp("bb02", hexRequest))
    }
}
