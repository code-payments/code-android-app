package com.flipcash.shared.payments.request

import com.flipcash.app.core.backup.KeptTopUp
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalStdlibApi::class)
class KeptTopUpCheckTest {

    private val requestId: ID = List(32) { 4 }
    private val hexRequest = "04".repeat(32)
    private val owner = "Owner58"

    /** 500 cents over a 1.00 baseline: 98% lands at 5.90 Dollars. */
    private val record = PendingTopUpRecord("order-1", usdCents = 500, baselineDollarsMicros = 1_000_000, payingCurrency = null)
    private val landedMicros = 5_900_000L

    private enum class Await { Read, Balance, Lookup, Clear }

    private val store = object : CollectionFundingStore by InMemoryCollectionFundingStore() {
        val topUps = mutableMapOf<ID, PendingTopUpRecord>()
        var clearFails = false

        override suspend fun readPendingTopUp(requestId: ID): PendingTopUpRecord? {
            hangAt(Await.Read)
            return topUps[requestId]
        }

        override suspend fun clearPendingTopUp(requestId: ID) {
            hangAt(Await.Clear)
            if (clearFails) throw IOException("disk full")
            topUps.remove(requestId)
        }
    }

    private var signedIn: String? = owner
    private var dollars: Long? = 1_000_000L
    private var failed: Boolean? = false
    private var hang: Await? = null
    private var afterBalance: () -> Unit = {}
    private val locks = CollectionTopUpLocks()
    private var clock = 1_800_000_000_000L

    private suspend fun hangAt(at: Await) {
        if (hang == at) awaitCancellation()
    }

    private val check = KeptTopUpCheck(
        signedInOwner = { signedIn },
        store = store,
        locks = locks,
        dollarsMicros = {
            hangAt(Await.Balance)
            dollars.also { afterBalance() }
        },
        orderFailed = {
            hangAt(Await.Lookup)
            failed
        },
        now = { clock },
    )

    @Test
    fun `a top-up whose Dollars reached 98 percent lands at the time they were seen, and is cleared`() = runTest {
        store.topUps[requestId] = record
        dollars = landedMicros

        assertEquals(KeptTopUp.Landed(clock), check.check(owner, hexRequest))
        assertNull(store.topUps[requestId])
    }

    @Test
    fun `Dollars short of 98 percent with the order still live stay pending and kept`() = runTest {
        store.topUps[requestId] = record
        dollars = landedMicros - 1

        assertEquals(KeptTopUp.Pending, check.check(owner, hexRequest))
        assertEquals(record, store.topUps[requestId])
    }

    @Test
    fun `an order Coinbase reports failed is cleared`() = runTest {
        store.topUps[requestId] = record
        failed = true

        assertEquals(KeptTopUp.Failed, check.check(owner, hexRequest))
        assertNull(store.topUps[requestId])
    }

    @Test
    fun `no kept top-up answers none`() = runTest {
        assertEquals(KeptTopUp.None, check.check(owner, hexRequest))
    }

    @Test
    fun `a balance and a lookup that both fail stay pending and kept`() = runTest {
        store.topUps[requestId] = record
        dollars = null
        failed = null

        assertEquals(KeptTopUp.Pending, check.check(owner, hexRequest))
        assertEquals(record, store.topUps[requestId])
    }

    @Test
    fun `a failed balance fetch still clears an order Coinbase reports failed`() = runTest {
        store.topUps[requestId] = record
        dollars = null
        failed = true

        assertEquals(KeptTopUp.Failed, check.check(owner, hexRequest))
    }

    @Test
    fun `a pay flow holding the request leaves its top-up to that flow`() = runTest {
        store.topUps[requestId] = record
        dollars = landedMicros
        val release = CompletableDeferred<Unit>()
        val flow = async { locks.withLock(requestId) { release.await() } }
        runCurrent()

        assertEquals(KeptTopUp.Pending, check.check(owner, hexRequest))
        assertEquals(record, store.topUps[requestId])

        release.complete(Unit)
        flow.await()
    }

    @Test
    fun `an account that is not signed in is not read`() = runTest {
        store.topUps[requestId] = record
        dollars = landedMicros
        signedIn = "Other58"

        assertEquals(KeptTopUp.Pending, check.check(owner, hexRequest))
        assertEquals(record, store.topUps[requestId])
    }

    @Test
    fun `a sign-out during the balance read leaves the record kept`() = runTest {
        store.topUps[requestId] = record
        dollars = landedMicros
        afterBalance = { signedIn = null }

        assertEquals(KeptTopUp.Pending, check.check(owner, hexRequest))
        assertEquals(record, store.topUps[requestId])
    }

    @Test
    fun `a clear that fails does not report the landing`() = runTest {
        store.topUps[requestId] = record
        dollars = landedMicros
        store.clearFails = true

        assertEquals(KeptTopUp.Pending, check.check(owner, hexRequest))
        assertEquals(record, store.topUps[requestId])
    }

    @Test
    fun `a check cut off at any await frees the request for its pay flow`() = runTest {
        for (at in Await.entries) {
            store.topUps[requestId] = record
            dollars = if (at == Await.Lookup) landedMicros - 1 else landedMicros
            hang = at

            assertNull(withTimeoutOrNull(15.seconds) { check.check(owner, hexRequest) }, "$at answered")
            assertEquals(record, store.topUps[requestId], "$at dropped the record")
            assertNotNull(withTimeoutOrNull(1.seconds) { locks.withLock(requestId) { Unit } }, "$at kept the lock")
        }
    }
}
