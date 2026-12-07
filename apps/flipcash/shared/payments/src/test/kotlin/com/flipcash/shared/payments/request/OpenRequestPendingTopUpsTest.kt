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
    private val gate = OpenRequestPendingTopUps(store) { id ->
        asked += id
        if (hang) awaitCancellation()
        standings.getValue(id)
    }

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
}
