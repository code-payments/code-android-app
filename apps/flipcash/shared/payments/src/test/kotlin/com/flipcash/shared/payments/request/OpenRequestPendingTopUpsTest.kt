package com.flipcash.shared.payments.request

import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The Access Key prompt's launch read of pending top-up records: only an open request's record counts. */
class OpenRequestPendingTopUpsTest {

    private val store = InMemoryCollectionFundingStore()
    private val standings = mutableMapOf<ID, RequestStanding>()
    private val asked = mutableListOf<ID>()
    private var hang = false
    private val orders = mutableMapOf<String, Boolean?>()
    private val orderLookups = mutableListOf<String>()
    private var orderHang = false
    /** Requests whose record this "session" wrote; every other record is a previous launch's leftover. */
    private val live = mutableSetOf<ID>()
    private val sessionStore = object : CollectionFundingStore by store {
        override fun wasPutThisSession(requestId: ID): Boolean = requestId in live
    }
    private val gate = OpenRequestPendingTopUps(
        sessionStore,
        standing = { id ->
            asked += id
            if (hang) awaitCancellation()
            standings.getValue(id)
        },
        orderFailed = { orderId ->
            orderLookups += orderId
            if (orderHang) awaitCancellation()
            orders[orderId]
        },
    )

    private val ended: ID = List(32) { 1 }
    private val open: ID = List(32) { 2 }
    private val record = PendingTopUpRecord("order", usdCents = 500, baselineDollarsMicros = 0, payingCurrency = null)

    @Test
    fun `a record whose request has ended is ignored and kept`() = runTest {
        store.putPendingTopUp(ended, record)
        standings[ended] = RequestStanding.Ended

        assertFalse(gate.hasPendingForOpenRequest("owner"))
        assertNotNull(store.pendingTopUp(ended), "the settle path still needs the record")
    }

    @Test
    fun `a record whose request is open still counts and is kept`() = runTest {
        store.putPendingTopUp(open, record)
        standings[open] = RequestStanding.Open

        assertTrue(gate.hasPendingForOpenRequest("owner"))
        assertNotNull(store.pendingTopUp(open))
    }

    @Test
    fun `a record whose request can't be told still counts and is kept`() = runTest {
        store.putPendingTopUp(open, record)
        standings[open] = RequestStanding.Unknown

        assertTrue(gate.hasPendingForOpenRequest("owner"))
        assertNotNull(store.pendingTopUp(open))
    }

    @Test
    fun `an open request's record counts beside an ended one`() = runTest {
        store.putPendingTopUp(ended, record)
        store.putPendingTopUp(open, record)
        standings[ended] = RequestStanding.Ended
        standings[open] = RequestStanding.Open

        assertTrue(gate.hasPendingForOpenRequest("owner"))
    }

    @Test
    fun `a standing that never comes reads as pending within the read budget`() = runTest {
        store.putPendingTopUp(open, record)
        hang = true

        assertTrue(gate.hasPendingForOpenRequest("owner"))
        assertTrue(testScheduler.currentTime <= OpenRequestPendingTopUps.ReadBudget.inWholeMilliseconds)
    }

    @Test
    fun `with no record no request is asked about`() = runTest {
        assertFalse(gate.hasPendingForOpenRequest("owner"))
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `the plain read still counts a record whose request has ended`() = runTest {
        store.putPendingTopUp(ended, record)
        standings[ended] = RequestStanding.Ended

        assertTrue(gate.hasPending("owner"))
        assertNotNull(store.pendingTopUp(ended))
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `an unknown request whose order failed is ignored and kept`() = runTest {
        store.putPendingTopUp(open, record)
        standings[open] = RequestStanding.Unknown
        orders["order"] = true

        assertFalse(gate.hasPendingForOpenRequest("owner"))
        assertEquals(listOf("order"), orderLookups)
        assertNotNull(store.pendingTopUp(open), "the settle path still needs the record")
    }

    @Test
    fun `an unknown request whose order did not fail still counts`() = runTest {
        // A delivered order lands here too: its Dollars still need the settle path's sweep.
        store.putPendingTopUp(open, record)
        standings[open] = RequestStanding.Unknown
        orders["order"] = false

        assertTrue(gate.hasPendingForOpenRequest("owner"))
    }

    @Test
    fun `an unknown request whose order can't be read still counts`() = runTest {
        store.putPendingTopUp(open, record)
        standings[open] = RequestStanding.Unknown
        orders["order"] = null

        assertTrue(gate.hasPendingForOpenRequest("owner"))
    }

    @Test
    fun `an unknown request whose record has no order id still counts without a lookup`() = runTest {
        store.putPendingTopUp(open, record.copy(orderId = ""))
        standings[open] = RequestStanding.Unknown

        assertTrue(gate.hasPendingForOpenRequest("owner"))
        assertEquals(emptyList(), orderLookups)
    }

    @Test
    fun `an unknown request whose order lookup never answers still counts within the read budget`() = runTest {
        store.putPendingTopUp(open, record)
        standings[open] = RequestStanding.Unknown
        orderHang = true

        assertTrue(gate.hasPendingForOpenRequest("owner"))
        assertTrue(testScheduler.currentTime <= OpenRequestPendingTopUps.ReadBudget.inWholeMilliseconds)
    }

    @Test
    fun `a request known to be open or ended never looks up its order`() = runTest {
        store.putPendingTopUp(open, record)
        store.putPendingTopUp(ended, record.copy(orderId = "other"))
        standings[open] = RequestStanding.Open
        standings[ended] = RequestStanding.Ended
        orders["order"] = true
        orders["other"] = false

        assertTrue(gate.hasPendingForOpenRequest("owner"), "an open request still blocks, whatever its order says")
        assertEquals(emptyList(), orderLookups)
    }

    @Test
    fun `a record this session wrote counts without asking about its request, even once the request ended`() = runTest {
        store.putPendingTopUp(ended, record)
        live += ended
        standings[ended] = RequestStanding.Ended

        assertTrue(gate.hasPendingForOpenRequest("owner"))
        assertEquals(emptyList(), asked)
        assertNotNull(store.pendingTopUp(ended))
    }

    @Test
    fun `a leftover record is still judged by its request beside a live one for an open request`() = runTest {
        store.putPendingTopUp(ended, record)
        store.putPendingTopUp(open, record.copy(orderId = "other"))
        live += open
        standings[ended] = RequestStanding.Ended

        assertTrue(gate.hasPendingForOpenRequest("owner"))
        assertEquals(emptyList(), asked, "a live record settles the answer without asking")
    }
}
