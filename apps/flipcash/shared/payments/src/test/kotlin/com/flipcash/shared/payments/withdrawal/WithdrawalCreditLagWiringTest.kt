package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Where the credit-lag hold meets the authorizer and the store: what it does when the store can't be read, when the
 * balances can't, when the swipe sells nothing, when the Dollars are shown, and what the installed build left behind.
 * The rule itself is pinned by [WithdrawalCreditLagVectorsTest].
 */
class WithdrawalCreditLagWiringTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) { every { authorityPublicKey } returns accountKey }
    private val moony = Mint(List(32) { 7 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })
    private val transport = FakeWithdrawalTransport(account)

    private var nowMillis = NOW
    private val clock = WithdrawalClock { nowMillis }
    private val store = InMemoryWithdrawalStore()

    private suspend fun card() = WithdrawalAuthorizer(transport, store, clock).review(owner, transport.verifiedRate!!.currency).getOrThrow()

    private suspend fun authorize(amount: Long, over: WithdrawalStore = store) =
        WithdrawalAuthorizer(transport, over, clock).authorize(owner, card(), amount, destination, destinationOwner)

    /** $1 in Dollars and $9 of moony: $5 sells part of the moony. */
    private fun sellingBalances() {
        transport.serverDollars = 1_000_000
        transport.hold(moony, 9_000_000)
    }

    private fun sale(
        id: String = "sale-1",
        finalizedAt: Long? = NOW - 1_000,
        before: Long? = 1_000_000,
        expected: Long? = 4_000_000,
    ) = WithdrawalLagSale(id, finalizedAt, before, expected)

    @Test
    fun `a swipe that sells is held when the store can't say what was sold`() = runTest {
        sellingBalances()
        val reviewed = card()
        store.unreadable = IOException("unreadable")

        val result = WithdrawalAuthorizer(transport, store, clock)
            .authorize(owner, reviewed, 5_000_000, destination, destinationOwner)

        assertIs<WithdrawalError.CreditLag>(result.exceptionOrNull())
    }

    @Test
    fun `a swipe that sells is held when the records can't be written`() = runTest {
        sellingBalances()
        // An old sale that the read would delete, so the hold has to write.
        store.lagSales = listOf(sale(finalizedAt = NOW - WithdrawalCreditLag.COUNTED_FOR_MS - 1))
        val reviewed = card()
        store.failWrites = true

        val result = WithdrawalAuthorizer(transport, store, clock)
            .authorize(owner, reviewed, 5_000_000, destination, destinationOwner)

        assertIs<WithdrawalError.CreditLag>(result.exceptionOrNull())
    }

    @Test
    fun `a swipe that sells nothing leaves the records as they were`() = runTest {
        transport.serverDollars = 10_000_000
        val old = listOf(sale(finalizedAt = NOW - WithdrawalCreditLag.COUNTED_FOR_MS - 1))
        store.lagSales = old

        val authorization = authorize(5_000_000).getOrThrow()

        assertEquals(emptyList(), authorization.sells)
        // Evaluating would have deleted the old sale: nothing sold, so nothing is read or written.
        assertEquals(old, store.lagSales)
    }

    @Test
    fun `balances that can't be read fail the swipe as before and change no record`() = runTest {
        sellingBalances()
        val old = listOf(sale(finalizedAt = NOW - WithdrawalCreditLag.COUNTED_FOR_MS - 1))
        store.lagSales = old
        val reviewed = card()
        transport.refreshSucceeds = false

        val result = WithdrawalAuthorizer(transport, store, clock)
            .authorize(owner, reviewed, 5_000_000, destination, destinationOwner)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() !is WithdrawalError.CreditLag)
        assertEquals(old, store.lagSales)
    }

    @Test
    fun `a sale whose Dollars are shown no longer holds, and is dropped`() = runTest {
        // The sale was owed $4 on top of the $1 before it: $5 is shown now, and $8 asked for sells $3 more.
        transport.serverDollars = 5_000_000
        transport.hold(moony, 5_000_000)
        store.lagSales = listOf(sale())

        val authorization = authorize(8_000_000).getOrThrow()

        assertEquals(1, authorization.sells.size)
        assertEquals(emptyList(), store.lagSales)
    }

    @Test
    fun `the same sale holds while the Dollars it is owed are not shown`() = runTest {
        transport.serverDollars = 4_999_999
        transport.hold(moony, 5_000_000)
        val owed = listOf(sale())
        store.lagSales = owed

        assertIs<WithdrawalError.CreditLag>(authorize(8_000_000).exceptionOrNull())
        assertEquals(owed, store.lagSales)
    }

    @Test
    fun `the new authorization keeps the Dollars it was planned over`() = runTest {
        sellingBalances()

        assertEquals(1_000_000L, authorize(5_000_000).getOrThrow().plannedDollarsUsdMicros)
    }

    // region what the installed build left behind

    private val dir: File = createTempDirectory("withdrawal-credit-lag").toFile()
    private val dataStore = PreferenceDataStoreFactory.create(produceFile = { File(dir, "attempts.preferences_pb") })
    private val files = DataStoreWithdrawalStore(dataStore, file = { File(dir, "attempts.preferences_pb") })

    @AfterTest
    fun cleanUp() {
        runBlocking { dir.deleteRecursively() }
    }

    @Test
    fun `a result's held row from the installed build holds a swipe that sells by time alone`() = runTest {
        sellingBalances()
        val authorization = authorize(5_000_000, over = files).getOrThrow()
        val result = WithdrawalResult(
            authorization, NOW - 2_000, failure = WithdrawalFailure.BalanceChanged, completedSells = 1,
            heldSales = WithdrawalHeldSales(NOW - 1_000, listOf(1_000_000)),
        )
        // The installed build's row: the time, then only the Dollars.
        val text = WithdrawalCodec.encode(listOf(result)).lines()
            .joinToString("\n") { if (it.startsWith("held=")) "held=${NOW - 1_000}|1000000" else it }
        dataStore.edit { it[DataStoreWithdrawalStore.resultsKey(account)] = text }

        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000, over = files).exceptionOrNull())

        // Nothing is written for it: it is read again, and a minute on it holds nothing.
        nowMillis = NOW - 1_000 + WithdrawalCreditLag.WINDOW_MS
        assertEquals(1, authorize(5_000_000, over = files).getOrThrow().sells.size)
        assertEquals(emptyList(), assertIs<StoredWithdrawal.Available>(files.read(account)).lagSales)
    }

    @Test
    fun `a kept attempt from the installed build, with no planned Dollars, holds a swipe that sells by time alone`() = runTest {
        sellingBalances()
        val authorization = authorize(5_000_000, over = files).getOrThrow()
        val installed = authorization.copy(terms = WithdrawalTerms.Untagged, plannedDollarsUsdMicros = null)
        val kept = WithdrawalAttempt(
            startedAtMillis = NOW - 1_000,
            authorization = installed,
            sells = listOf(
                WithdrawalSellRecord(
                    from = moony,
                    swapId = SwapId(List(32) { 3 }),
                    fundingIntentId = List(32) { 6 },
                    quarks = installed.sells.single().quarks,
                    proceedsUsdMicros = installed.sells.single().proceedsUsdMicros,
                    heldQuarks = installed.sells.single().quarks,
                    dollarsUsdMicros = 1_000_000,
                    state = WithdrawalSellState.Finalized,
                    soldUsdMicros = installed.sells.single().soldUsdMicros,
                ),
            ),
        )
        dataStore.edit { it[DataStoreWithdrawalStore.attemptKey(account)] = WithdrawalCodec.encode(kept) }

        assertIs<WithdrawalError.CreditLag>(authorize(5_000_000, over = files).exceptionOrNull())

        nowMillis = NOW - 1_000 + WithdrawalCreditLag.WINDOW_MS
        assertEquals(1, authorize(5_000_000, over = files).getOrThrow().sells.size)
    }

    // endregion

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
