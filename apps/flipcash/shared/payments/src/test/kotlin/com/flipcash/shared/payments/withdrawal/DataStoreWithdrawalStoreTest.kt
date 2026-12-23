package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataStoreWithdrawalStoreTest {

    private val dir: File = createTempDirectory("withdrawal-attempts").toFile()
    private val dataStore = PreferenceDataStoreFactory.create(produceFile = { File(dir, "attempts.preferences_pb") })
    private val store = DataStoreWithdrawalStore(dataStore)
    private val moony = Mint(List(32) { 7 })
    private val bits = Mint(List(32) { 9 })

    private val attempt = attempt(ACCOUNT, "review-1")

    private fun authorization(account: String, id: String) = WithdrawalAuthorization(
        id = id,
        account = account,
        currency = CurrencyCode.CAD,
        amountMicros = 8_000_000,
        fx = 1.3712345,
        grossUsdMicros = 5_834_159,
        feeUsdMicros = 500_000,
        dollarsUsdMicros = 1_000_002,
        sells = listOf(
            AuthorizedSell(moony, 24_903_966_599, 2_000_002),
            AuthorizedSell(bits, 35_289_000_000, 2_834_155),
        ),
        destination = PublicKey(List(32) { 22 }),
        destinationOwner = PublicKey(List(32) { 21 }),
    )

    private fun attempt(account: String, id: String) = WithdrawalAttempt(
        startedAtMillis = 1_700_000_000_000,
        authorization = authorization(account, id),
        sells = listOf(
            WithdrawalSellRecord(
                from = moony,
                swapId = SwapId(List(32) { 3 }),
                fundingIntentId = List(32) { 6 },
                quarks = 24_903_966_599,
                proceedsUsdMicros = 2_000_002,
                heldQuarks = 24_903_966_599,
                dollarsUsdMicros = 1_000_002,
                state = WithdrawalSellState.Settled,
            ),
            WithdrawalSellRecord(
                from = bits,
                swapId = SwapId(List(32) { 4 }),
                fundingIntentId = List(32) { 5 },
                quarks = 35_289_000_000,
                proceedsUsdMicros = 2_834_155,
                heldQuarks = 99_000_000_000,
                dollarsUsdMicros = 3_000_004,
                state = WithdrawalSellState.Finalized,
            ),
        ),
        withdrawal = WithdrawalSendRecord(SwapId(List(32) { 8 }), List(32) { 9 }),
    )

    private suspend fun read(account: String = ACCOUNT) = assertIs<StoredWithdrawal.Available>(store.read(account))

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `an attempt reads back exactly, ids and rate included`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, attempt))

        assertEquals(attempt, read().attempt)
        assertEquals(1.3712345, read().attempt?.authorization?.fx)
    }

    @Test
    fun `an attempt that has started nothing reads back`() = runTest {
        val fresh = attempt.copy(
            authorization = attempt.authorization.copy(sells = emptyList()),
            sells = emptyList(),
            withdrawal = null,
        )
        assertTrue(store.replace(ACCOUNT, null, fresh))

        assertEquals(fresh, read().attempt)
    }

    @Test
    fun `nothing stored reads as empty, not unreadable`() = runTest {
        assertEquals(StoredWithdrawal.Available(null, emptyList()), store.read(ACCOUNT))
    }

    @Test
    fun `an attempt that can't be decoded is unreadable, and no write replaces it`() = runTest {
        val key = DataStoreWithdrawalStore.attemptKey(ACCOUNT)
        dataStore.edit { it[key] = "garbage" }

        assertIs<StoredWithdrawal.Unreadable>(store.read(ACCOUNT))
        assertFalse(store.replace(ACCOUNT, null, attempt))
        assertFalse(store.finish(ACCOUNT, null, WithdrawalResult(attempt.authorization, 1)))
        assertFalse(store.markReported(ACCOUNT, "review-1"))

        assertEquals("garbage", dataStore.data.first()[key])
    }

    @Test
    fun `results that can't be decoded make the account unreadable`() = runTest {
        dataStore.edit { it[DataStoreWithdrawalStore.resultsKey(ACCOUNT)] = "v2\nresult=1|Sent" }

        assertIs<StoredWithdrawal.Unreadable>(store.read(ACCOUNT))
        assertFalse(store.replace(ACCOUNT, null, attempt))
    }

    @Test
    fun `a write only replaces the attempt it read`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, attempt))
        val next = attempt.copy(withdrawal = null)

        assertFalse(store.replace(ACCOUNT, null, next))
        assertFalse(store.replace(ACCOUNT, next, next))
        assertFalse(store.finish(ACCOUNT, next, WithdrawalResult(attempt.authorization, 1)))
        assertEquals(attempt, read().attempt)

        assertTrue(store.replace(ACCOUNT, attempt, next))
        assertEquals(next, read().attempt)
    }

    @Test
    fun `of two writes from the same read, one lands`() = runTest {
        val written = listOf("a", "b", "c", "d")
            .map { id -> async { store.replace(ACCOUNT, null, attempt(ACCOUNT, id)) } }
            .awaitAll()

        assertEquals(1, written.count { it })
    }

    @Test
    fun `finishing clears the attempt and keeps its result`() = runTest {
        store.replace(ACCOUNT, null, attempt)
        val result = WithdrawalResult(
            authorization = attempt.authorization,
            startedAtMillis = attempt.startedAtMillis,
            failure = WithdrawalFailure.BalanceChanged,
            completedSells = 2,
            balanceAtOrBelowFee = true,
        )

        assertTrue(store.finish(ACCOUNT, attempt, result))

        assertNull(read().attempt)
        assertEquals(result, read().result("review-1"))
        assertNull(read().result("review-2"))
    }

    @Test
    fun `a result is marked reported once`() = runTest {
        store.finish(ACCOUNT, null, WithdrawalResult(attempt.authorization, 1))

        assertTrue(store.markReported(ACCOUNT, "review-1"))
        assertFalse(store.markReported(ACCOUNT, "review-1"))
        assertFalse(store.markReported(ACCOUNT, "review-2"))
        assertEquals(true, read().result("review-1")?.reported)
    }

    @Test
    fun `the newest 16 results are kept, one for each review`() = runTest {
        for (index in 1..20) {
            assertTrue(store.finish(ACCOUNT, null, WithdrawalResult(authorization(ACCOUNT, "review-$index"), index.toLong())))
        }
        assertTrue(store.finish(ACCOUNT, null, WithdrawalResult(authorization(ACCOUNT, "review-5"), 21)))

        assertEquals((6..20).map { "review-$it" } + "review-5", read().results.map { it.authorization.id })
        assertEquals(21, read().results.last().startedAtMillis)
    }

    @Test
    fun `accounts are kept apart, and one can't hold another's record`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, attempt))
        assertNull(read(OTHER).attempt)
        assertFalse(store.replace(OTHER, null, attempt))
        assertFalse(store.finish(OTHER, null, WithdrawalResult(attempt.authorization, 1)))
        assertEquals(StoredWithdrawal.Available(null, emptyList()), store.read(OTHER))

        val theirs = attempt(OTHER, "review-9")
        assertTrue(store.replace(OTHER, null, theirs))
        assertEquals(attempt, read().attempt)
        assertEquals(theirs, read(OTHER).attempt)
    }

    @Test
    fun `an unknown version, a cut-off record or a sell that wasn't authorised doesn't decode`() {
        val text = WithdrawalCodec.encode(attempt)
        assertEquals(attempt, WithdrawalCodec.attempt(text))
        val wrongSell = attempt.copy(sells = listOf(attempt.sells[0].copy(quarks = 1)))

        for (bad in listOf(
            "",
            "v1\nstarted=x",
            text.replaceFirst("v2", "v9"),
            text.dropLast(1),
            text.lines().dropLast(2).joinToString("\n"),
            WithdrawalCodec.encode(wrongSell),
        )) {
            assertFailsWith<IllegalArgumentException>(bad) { WithdrawalCodec.attempt(bad) }
        }
    }

    private companion object {
        const val ACCOUNT = "aa01"
        const val OTHER = "bb02"
    }
}
