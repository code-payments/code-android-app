package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import io.mockk.mockk
import io.mockk.verifyOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class DataStoreWithdrawalStoreTest {

    private val dir: File = createTempDirectory("withdrawal-attempts").toFile()
    private val file = File(dir, "attempts.preferences_pb")
    private val dataStore = PreferenceDataStoreFactory.create(produceFile = { file })
    private val store = DataStoreWithdrawalStore(dataStore, file = { file })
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
            AuthorizedSell(moony, 24_903_966_599, 2_000_002, sellFeeBps = 100, soldUsdMicros = 2_020_204),
            AuthorizedSell(bits, 35_289_000_000, 2_834_155, sellFeeBps = 0, soldUsdMicros = 2_834_155),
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
                soldUsdMicros = 2_020_210,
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
                soldUsdMicros = 2_834_155,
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
    fun `every sell state reads back as itself`() = runTest {
        var kept: WithdrawalAttempt? = null
        for (state in WithdrawalSellState.entries) {
            val next = attempt.copy(sells = attempt.sells.map { it.copy(state = state) })
            assertTrue(store.replace(ACCOUNT, kept, next), "$state")
            assertEquals(next, read().attempt)
            kept = next
        }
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

    /** The text a released record may hold. It must not change without a migration, so it is written out here. */
    @Test
    fun `the stored text of an attempt, a result and a credit-lag record is exactly this, and reads back`() = runTest {
        val now = attempt.authorization.copy(amountUsdMicros = 5_934_159, plannedDollarsUsdMicros = 1_000_002)
        val kept = attempt.copy(
            authorization = now,
            sells = attempt.sells.mapIndexed { i, it ->
                it.copy(state = if (i == 0) WithdrawalSellState.Finalized else WithdrawalSellState.Dispatched, funding = WithdrawalSwapFunding(maySign = i == 0))
            },
            withdrawal = attempt.withdrawal!!.copy(sendUsdMicros = 5_834_100, funding = WithdrawalSwapFunding(maySign = false, released = true)),
        )
        val result = WithdrawalResult(now, 1_700_000_000_000, completedSells = 2, reported = true, sentUsdMicros = 5_834_100)
        val terms = "authorization=review-1|aa01|CAD|8000000|4608854310355884480|5834159|500000|1000002|$DESTINATION|$OWNER|" +
            "5934159|amount_includes_fees|1000002\nleg=$MOONY|24903966599|2000002|100|2020204\nleg=$BITS|35289000000|2834155|0|2834155\n"
        val keys = listOf(DataStoreWithdrawalStore.attemptKey(ACCOUNT), DataStoreWithdrawalStore.resultsKey(ACCOUNT), DataStoreWithdrawalStore.lagKey(ACCOUNT))
        val texts = listOf(
            "v2\nstarted=1700000000000\n$terms" +
                "sell=$MOONY|${"03".repeat(32)}|${"06".repeat(32)}|24903966599|2000002|24903966599|1000002|Finalized|2020210|true|false\n" +
                "sell=$BITS|${"04".repeat(32)}|${"05".repeat(32)}|35289000000|2834155|99000000000|3000004|Dispatched|2834155|false|false\n" +
                "send=${"08".repeat(32)}|${"09".repeat(32)}|5834100|false|true\nend",
            "v2\nresult=1700000000000|Sent|2|false|true|false|5834100\n${terms}end",
            "v2\nlag=sale-1|1700000000000|1000000|4000000|false|false\nlag=sale-2|none|none|none|true|false\nend",
        )
        val lag = listOf(sale, WithdrawalLagSale("sale-2", null, null, null, proven = true))

        assertEquals(texts, listOf(WithdrawalCodec.encode(kept), WithdrawalCodec.encode(listOf(result)), WithdrawalCodec.encodeLag(lag)))
        dataStore.edit { prefs -> keys.zip(texts).forEach { (key, text) -> prefs[key] = text } }
        assertEquals(StoredWithdrawal.Available(kept, listOf(result), lag), read())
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
        assertFalse(store.mark(ACCOUNT, "review-1", 1, WithdrawalDelivery.Reported))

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
    fun `a result is marked reported once and seen once, each on its own`() = runTest {
        store.finish(ACCOUNT, null, WithdrawalResult(attempt.authorization, 1))

        assertTrue(store.mark(ACCOUNT, "review-1", 1, WithdrawalDelivery.Reported))
        assertFalse(store.mark(ACCOUNT, "review-1", 1, WithdrawalDelivery.Reported))
        assertFalse(store.mark(ACCOUNT, "review-1", 2, WithdrawalDelivery.Reported))
        assertFalse(store.mark(ACCOUNT, "review-2", 1, WithdrawalDelivery.Reported))
        assertEquals(WithdrawalResult(attempt.authorization, 1, reported = true), read().undelivered)

        assertTrue(store.mark(ACCOUNT, "review-1", 1, WithdrawalDelivery.Seen))
        assertFalse(store.mark(ACCOUNT, "review-1", 1, WithdrawalDelivery.Seen))
        assertEquals(WithdrawalResult(attempt.authorization, 1, reported = true, seen = true), read().result("review-1"))
        assertNull(read().undelivered)
    }

    @Test
    fun `every result is kept, and nothing replaces a final one`() = runTest {
        for (index in 1..40) {
            assertTrue(store.finish(ACCOUNT, null, WithdrawalResult(authorization(ACCOUNT, "review-$index"), index.toLong())))
        }
        val again = WithdrawalResult(authorization(ACCOUNT, "review-1"), 41)
        assertFalse(store.finish(ACCOUNT, null, again))
        assertFalse(store.finish(ACCOUNT, null, again.copy(failure = WithdrawalFailure.PreSend)))

        assertEquals((1..40).map { "review-$it" }, read().results.map { it.authorization.id })
        assertEquals(1, read().result("review-1")?.startedAtMillis)
    }

    @Test
    fun `a review that sold something and stopped is final, and one that didn't takes a later swipe`() = runTest {
        val partial = WithdrawalResult(authorization(ACCOUNT, "partial"), 1, WithdrawalFailure.StaleRate, completedSells = 1)
        val nothing = WithdrawalResult(authorization(ACCOUNT, "nothing"), 2, WithdrawalFailure.StaleRate)
        assertTrue(store.finish(ACCOUNT, null, partial))
        assertTrue(store.finish(ACCOUNT, null, nothing))

        assertFalse(store.finish(ACCOUNT, null, partial.copy(startedAtMillis = 3, failure = null)))
        assertFalse(store.finish(ACCOUNT, null, nothing.copy(failure = null)))
        assertTrue(store.finish(ACCOUNT, null, nothing.copy(startedAtMillis = 3, failure = null)))

        assertEquals(partial, read().result("partial"))
        assertEquals(nothing, read().result("nothing", 2))
        assertEquals(3, read().result("nothing")?.startedAtMillis)
    }

    @Test
    fun `records from before the sell fee and the seen mark still read`() = runTest {
        store.finish(ACCOUNT, null, WithdrawalResult(attempt.authorization, 1, reported = true))
        val key = DataStoreWithdrawalStore.resultsKey(ACCOUNT)
        val written = dataStore.data.first()[key].orEmpty()
        val older = written.lines().joinToString("\n") { row ->
            when {
                row.startsWith("leg=") -> row.substringBeforeLast('|').substringBeforeLast('|')
                // The sent figure and the seen mark, both written later than the rest.
                row.startsWith("result=") -> row.substringBeforeLast('|').substringBeforeLast('|')
                else -> row
            }
        }
        assertNotEquals(written, older)
        dataStore.edit { it[key] = older }

        val result = read().results.single()
        assertEquals(listOf(null, null), result.authorization.sells.map { it.sellFeeBps })
        assertEquals(listOf(null, null), result.authorization.sells.map { it.soldUsdMicros })
        assertEquals(attempt.authorization.sells.map { it.quarks }, result.authorization.sells.map { it.quarks })
        assertTrue(result.reported && result.seen)
    }

    @Test
    fun `what a result sent reads back, and a result from before it was kept reads as the approved send`() {
        val sent = WithdrawalResult(attempt.authorization, 1, sentUsdMicros = attempt.authorization.grossUsdMicros - 7)
        val text = WithdrawalCodec.encode(listOf(sent))
        assertEquals(listOf(sent), WithdrawalCodec.results(text))
        assertEquals(attempt.authorization.netUsdMicros - 7, WithdrawalCodec.results(text).single().sentNetUsdMicros)

        val older = text.lines().joinToString("\n") { row ->
            if (row.startsWith("result=")) row.substringBeforeLast('|') else row
        }
        assertNotEquals(text, older)
        val read = WithdrawalCodec.results(older).single()
        assertEquals(null, read.sentUsdMicros)
        assertEquals(attempt.authorization.netUsdMicros, read.sentNetUsdMicros)
    }

    @Test
    fun `records from before the sold worth still read, and only that is missing`() {
        val text = WithdrawalCodec.encode(attempt)
        val older = text.lines().joinToString("\n") { row ->
            when {
                row.startsWith("leg=") -> row.substringBeforeLast('|')
                // Its last two fields say whether the sale may be paid for, and are newer still.
                row.startsWith("sell=") -> row.split('|').dropLast(3).joinToString("|")
                else -> row
            }
        }
        assertNotEquals(text, older)

        val read = WithdrawalCodec.attempt(older)
        val authorization = attempt.authorization
        val sells = authorization.sells.map { it.copy(soldUsdMicros = null) }
        assertEquals(
            attempt.copy(
                authorization = authorization.copy(sells = sells),
                sells = attempt.sells.map { it.copy(soldUsdMicros = null) },
            ),
            read,
        )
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

    // region paying for a swap

    private val notSigned = WithdrawalSwapFunding(maySign = false)
    private val signed = WithdrawalSwapFunding(maySign = true)
    private val released = WithdrawalSwapFunding(maySign = false, released = true)

    /** [attempt] as it is written before its send goes out: the sales are paid for and the send isn't. */
    private val sending = attempt.copy(sells = attempt.sells.map { it.copy(funding = signed) }).withFunding(notSigned)

    private suspend fun assertKept(expected: WithdrawalAttempt, what: String) = assertEquals(expected, read().attempt, what)

    @Test
    fun `what a record says about paying each swap reads back`() {
        for (maySign in listOf(null, false, true)) for (letGo in listOf(false, true)) {
            val funding = WithdrawalSwapFunding(maySign, letGo)
            val second = attempt.sells[1].copy(funding = funding)
            for (kept in listOf(attempt.withFunding(funding), attempt.copy(sells = listOf(attempt.sells[0], second)))) {
                assertEquals(kept, WithdrawalCodec.attempt(WithdrawalCodec.encode(kept)))
            }
        }
    }

    @Test
    fun `a record from before that was kept doesn't say, and one cut short or unknown isn't read`() {
        val text = WithdrawalCodec.encode(sending)
        val legs = listOf("sell=", "send=")
        fun rows(change: (String) -> String) =
            text.lines().joinToString("\n") { row -> if (legs.any(row::startsWith)) change(row) else row }

        val older = WithdrawalCodec.attempt(rows { it.substringBeforeLast('|').substringBeforeLast('|') })
        assertEquals(attempt, older)
        assertEquals(List(3) { WithdrawalSwapFunding() }, older.legs.map { it.funding })

        for (bad in listOf(
            rows { it.substringBeforeLast('|') },
            rows { it.substringBeforeLast('|') + "|" },
            rows { it.substringBeforeLast('|') + "|maybe" },
            rows { it.replace("|false|false", "|no|false") },
            rows { "$it|false" },
        )) {
            assertNotEquals(text, bad)
            assertFailsWith<IllegalArgumentException>(bad) { WithdrawalCodec.attempt(bad) }
        }
    }

    @Test
    fun `a stale save doesn't take back that a funding may be signed`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, sending))
        assertTrue(store.allowFunding(ACCOUNT, sending))
        assertKept(sending.withFunding(signed), "allowed")

        val stale = sending.copy(sells = sending.sells.map { it.copy(state = WithdrawalSellState.Settled, funding = notSigned) })
        assertTrue(store.replace(ACCOUNT, sending, stale))

        assertEquals(List(3) { signed }, read().attempt?.legs?.map { it.funding })
        assertEquals(WithdrawalSellState.Settled, read().attempt?.sells?.last()?.state)
    }

    @Test
    fun `a stale save doesn't drop a swap whose funding may be signed`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, sending))
        assertTrue(store.allowFunding(ACCOUNT, sending))

        assertFalse(store.replace(ACCOUNT, sending, sending.copy(withdrawal = null)))

        assertKept(sending.withFunding(signed), "dropped")
    }

    @Test
    fun `a stale save doesn't take back that a swap was let go`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, sending))
        assertEquals(sending.withFunding(released), store.letGo(ACCOUNT, sending))

        for (stale in listOf(sending, sending.withFunding(signed), sending.copy(withdrawal = null))) {
            assertFalse(store.replace(ACCOUNT, sending, stale))
            assertKept(sending.withFunding(released), "$stale")
        }
        assertFalse(store.allowFunding(ACCOUNT, sending))
        assertKept(sending.withFunding(released), "asked for its funding")
    }

    @Test
    fun `only a swap of the attempt that is kept may be paid for`() = runTest {
        assertFalse(store.allowFunding(ACCOUNT, sending))
        assertIs<StoredWithdrawal.Available>(store.read(ACCOUNT)).also { assertNull(it.attempt) }

        assertTrue(store.replace(ACCOUNT, null, sending))
        val send = sending.withdrawal!!
        for (other in listOf(
            sending.copy(startedAtMillis = 1),
            sending.copy(authorization = authorization(ACCOUNT, "review-2")),
            sending.copy(withdrawal = send.copy(swapId = SwapId(List(32) { 77 }))),
            sending.copy(withdrawal = send.copy(fundingIntentId = List(32) { 77 })),
            sending.copy(withdrawal = null),
        )) {
            assertFalse(store.allowFunding(ACCOUNT, other))
            assertKept(sending, "$other")
        }
        assertTrue(store.allowFunding(ACCOUNT, sending))
        assertTrue(store.allowFunding(ACCOUNT, sending), "a found swap asks again")
    }

    @Test
    fun `a sale the attempt has moved on from isn't paid for again`() = runTest {
        // A copy from while each sale was still in flight, over a record that has reached the send.
        val selling = sending.sells.indices.map { last ->
            val sells = sending.sells.take(last + 1)
            sending.copy(sells = sells.dropLast(1) + sells.last().copy(state = WithdrawalSellState.Dispatched), withdrawal = null)
        }
        val unmarked = sending.copy(sells = sending.sells.map { it.copy(funding = notSigned) })
        assertTrue(store.replace(ACCOUNT, null, unmarked))
        for (asked in selling) {
            assertFalse(store.allowFunding(ACCOUNT, asked))
            assertKept(unmarked, "$asked")
        }

        // Nor once all of its sales are final and the send isn't recorded yet.
        val sold = unmarked.copy(withdrawal = null)
        assertTrue(store.replace(ACCOUNT, unmarked, sold))
        for (asked in selling) {
            assertFalse(store.allowFunding(ACCOUNT, asked))
            assertKept(sold, "$asked")
        }
    }

    @Test
    fun `only a swap whose funding was never signed is let go`() = runTest {
        for (funding in listOf(WithdrawalSwapFunding(), signed, WithdrawalSwapFunding(null, true), WithdrawalSwapFunding(true, true))) {
            val kept = sending.withFunding(funding)
            assertTrue(store.replace(ACCOUNT, read().attempt, kept) || read().attempt == kept, "$funding")
            assertNull(store.letGo(ACCOUNT, kept), "$funding")
            assertKept(kept, "$funding")
            dataStore.edit { it.clear() }
        }
        assertNull(store.letGo(ACCOUNT, sending))

        assertTrue(store.replace(ACCOUNT, null, sending))
        assertNull(store.letGo(ACCOUNT, sending.copy(startedAtMillis = 1)))
        assertKept(sending, "another swipe")
    }

    @Test
    fun `neither answer counts until it is written`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, sending))
        assertTrue(dir.setWritable(false))
        try {
            assertFalse(store.allowFunding(ACCOUNT, sending))
            assertNull(store.letGo(ACCOUNT, sending))
        } finally {
            dir.setWritable(true)
        }
        assertKept(sending, "a write that failed")
    }

    private fun syncing(sync: (File) -> Unit) = DataStoreWithdrawalStore(dataStore, file = { file }, syncFolder = sync)

    @Test
    fun `a funding is allowed once the folder of the written record is synced`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, sending))
        val before = file.readBytes()
        val synced = mutableListOf<File>()
        val store = syncing {
            assertFalse(before.contentEquals(file.readBytes()), "synced before the record took its place")
            synced += it
        }

        assertTrue(store.allowFunding(ACCOUNT, sending))

        assertEquals(listOf(dir), synced)
        assertKept(sending.withFunding(signed), "allowed")
    }

    @Test
    fun `a funding is refused when the folder can't be synced`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, sending))

        assertFalse(syncing { throw IOException("fsync failed") }.allowFunding(ACCOUNT, sending))
        assertFalse(DataStoreWithdrawalStore(dataStore, file = { File(dir, "missing/file") }).allowFunding(ACCOUNT, sending))

        assertTrue(store.allowFunding(ACCOUNT, sending))
    }

    @Test
    fun `a record that already allows the funding is still synced each time`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, sending))
        assertTrue(store.allowFunding(ACCOUNT, sending))
        val written = file.readBytes()
        var syncs = 0
        val counting = syncing { syncs++ }

        assertTrue(counting.allowFunding(ACCOUNT, sending))
        assertTrue(counting.allowFunding(ACCOUNT, sending))
        assertEquals(2, syncs)

        assertFalse(syncing { throw IOException("fsync failed") }.allowFunding(ACCOUNT, sending))
        assertTrue(written.contentEquals(file.readBytes()))
    }

    @Test
    fun `a sync that outlasts the caller's deadline is not waited for`() {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val ended = CountDownLatch(1)
        try {
            // As the gate asks: from a thread that it blocks for the answer.
            val answer = runBlocking {
                assertTrue(store.replace(ACCOUNT, null, sending))
                val stuck = syncing {
                    started.countDown()
                    release.await(30, TimeUnit.SECONDS)
                    ended.countDown()
                }
                withTimeoutOrNull(1.seconds) { stuck.allowFunding(ACCOUNT, sending) }
            }

            assertNull(answer)
            assertEquals(0, started.count, "the sync never ran")
            assertEquals(1, ended.count, "the answer waited for the sync")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `fundings asked for at once are synced one at a time, each for itself`() = runBlocking {
        assertTrue(store.replace(ACCOUNT, null, sending))
        val started = Semaphore(0)
        val release = CountDownLatch(1)
        val syncing = syncing {
            started.release()
            release.await(30, TimeUnit.SECONDS)
        }
        try {
            val answers = List(2) { async(Dispatchers.IO) { syncing.allowFunding(ACCOUNT, sending) } }

            assertTrue(started.tryAcquire(30, TimeUnit.SECONDS), "no sync ran")
            assertFalse(started.tryAcquire(1, TimeUnit.SECONDS), "two syncs ran at once")
            release.countDown()

            assertEquals(listOf(true, true), answers.awaitAll())
            assertEquals(1, started.availablePermits(), "a funding was allowed without its own sync")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `the sync forces the folder itself to disk`() {
        val opened = mutableListOf<Path>()
        val channel = mockk<FileChannel>(relaxed = true)

        syncToDisk(dir) { opened.add(it); channel }

        assertEquals(listOf(dir.toPath()), opened)
        verifyOrder {
            channel.force(true)
            channel.close()
        }
    }

    // endregion

    @Test
    fun `the sales a result let go of are kept with it and read back`() = runBlocking {
        val held = WithdrawalHeldSales(releasedAtMillis = 1_700_000_000_000, dollarsBeforeUsdMicros = listOf(1_000_000, 2_500_000))
        val result = WithdrawalResult(
            attempt.authorization, 1, failure = WithdrawalFailure.BalanceChanged, completedSells = 2, heldSales = held,
        )
        val plain = WithdrawalResult(authorization(ACCOUNT, "review-2"), 2)
        assertEquals(listOf(result, plain), WithdrawalCodec.results(WithdrawalCodec.encode(listOf(result, plain))))

        assertTrue(store.finish(ACCOUNT, null, result))
        assertEquals(held, read().result("review-1")?.heldSales)
    }

    @Test
    fun `results written before sales were remembered still read, with none held`() {
        val result = WithdrawalResult(
            attempt.authorization, 1, failure = WithdrawalFailure.BalanceChanged, completedSells = 1,
            heldSales = WithdrawalHeldSales(1_700_000_000_000, listOf(1_000_000)),
        )
        val text = WithdrawalCodec.encode(listOf(result))
        val older = text.lines().filterNot { it.startsWith("held=") }.joinToString("\n")
        assertNotEquals(text, older)

        assertEquals(listOf(result.copy(heldSales = null)), WithdrawalCodec.results(older))
    }

    @Test
    fun `the tokens a result's sales sold are kept with it and read back`() {
        val held = WithdrawalHeldSales(
            releasedAtMillis = 1_700_000_000_000,
            dollarsBeforeUsdMicros = listOf(1_000_000, 2_500_000),
            soldTokens = listOf(WithdrawalHeldToken(moony, 24_903_966_599), WithdrawalHeldToken(bits, 35_289_000_000)),
        )
        val result = WithdrawalResult(
            attempt.authorization, 1, failure = WithdrawalFailure.BalanceChanged, completedSells = 2, heldSales = held,
        )

        assertEquals(listOf(result), WithdrawalCodec.results(WithdrawalCodec.encode(listOf(result))))
    }

    @Test
    fun `a held row written before the sold tokens were kept still reads, with no tokens`() {
        val result = WithdrawalResult(
            attempt.authorization, 1, failure = WithdrawalFailure.BalanceChanged, completedSells = 2,
            heldSales = WithdrawalHeldSales(1_700_000_000_000, listOf(1_000_000, 2_500_000)),
        )
        val text = WithdrawalCodec.encode(listOf(result))
        // The earlier row: the time, then only Dollars.
        val older = text.lines().joinToString("\n") { if (it.startsWith("held=")) "held=1700000000000|1000000|2500000" else it }

        assertEquals(listOf(result), WithdrawalCodec.results(older))
        assertEquals(emptyList(), WithdrawalCodec.results(older).single().heldSales?.soldTokens)
    }

    @Test
    fun `a result that released more than 32 sales still reads`() = runBlocking<Unit> {
        val mints = List(40) { Mint(List(32) { _ -> (it + 1).toByte() }) }
        val held = WithdrawalHeldSales(
            releasedAtMillis = 1_700_000_000_000,
            dollarsBeforeUsdMicros = List(40) { 1_000_000L + it },
            soldTokens = mints.mapIndexed { i, mint -> WithdrawalHeldToken(mint, 5_000_000L + i) },
        )
        val result = WithdrawalResult(
            attempt.authorization, 1, failure = WithdrawalFailure.BalanceChanged, completedSells = 40, heldSales = held,
        )

        assertEquals(listOf(result), WithdrawalCodec.results(WithdrawalCodec.encode(listOf(result))))

        assertTrue(store.finish(ACCOUNT, null, result))
        assertEquals(held, read().result("review-1")?.heldSales)
        assertIs<StoredWithdrawal.Available>(store.read(ACCOUNT))
    }

    @Test
    fun `sales over the same Dollars or the same token are kept once`() {
        val held = WithdrawalHeldSales(
            releasedAtMillis = 1_700_000_000_000,
            dollarsBeforeUsdMicros = List(40) { 1_000_000L },
            soldTokens = List(40) { WithdrawalHeldToken(moony, 7_000_000) },
        )
        val result = WithdrawalResult(
            attempt.authorization, 1, failure = WithdrawalFailure.BalanceChanged, completedSells = 40, heldSales = held,
        )
        val text = WithdrawalCodec.encode(listOf(result))

        assertEquals(1, text.lines().count { it.startsWith("held=") })
        val row = text.lines().single { it.startsWith("held=") }.substringAfter('=').split('|')
        assertEquals(3, row.size)
        assertEquals(
            held.copy(dollarsBeforeUsdMicros = listOf(1_000_000L), soldTokens = listOf(WithdrawalHeldToken(moony, 7_000_000))),
            WithdrawalCodec.results(text).single().heldSales,
        )
    }

    // region the credit-lag records and the Dollars a review was planned over

    private val sale = WithdrawalLagSale("sale-1", 1_700_000_000_000, 1_000_000, 4_000_000)

    @Test
    fun `credit-lag records read back exactly, with a missing figure as missing`() {
        val sales = listOf(
            sale,
            WithdrawalLagSale("sale-2", null, null, null, proven = true, void = true),
            WithdrawalLagSale("sale-3", 5, 0, 0),
        )

        assertEquals(sales, WithdrawalCodec.lagSales(WithdrawalCodec.encodeLag(sales)))
    }

    @Test
    fun `credit-lag records that can't be decoded make the account unreadable`() = runTest {
        dataStore.edit { it[DataStoreWithdrawalStore.lagKey(ACCOUNT)] = "v2\nlag=sale-1|1|2" }

        assertIs<StoredWithdrawal.Unreadable>(store.read(ACCOUNT))
        assertFalse(store.replace(ACCOUNT, null, attempt))
    }

    @Test
    fun `the records are replaced only from the records that were read`() = runTest {
        assertTrue(store.replaceLag(ACCOUNT, emptyList(), listOf(sale)))
        assertEquals(listOf(sale), read().lagSales)

        assertFalse(store.replaceLag(ACCOUNT, emptyList(), listOf(sale.copy(proven = true))))
        assertEquals(listOf(sale), read().lagSales)

        assertTrue(store.replaceLag(ACCOUNT, listOf(sale), emptyList()))
        assertEquals(emptyList(), read().lagSales)
    }

    @Test
    fun `a write of the attempt and its records lands together or not at all`() = runTest {
        assertTrue(store.replace(ACCOUNT, null, attempt) { it + sale })
        assertEquals(listOf(sale), read().lagSales)
        assertEquals(attempt, read().attempt)

        // Lost to another write: the attempt is not replaced and the records are not touched.
        assertFalse(store.replace(ACCOUNT, null, attempt.copy(withdrawal = null)) { it + sale.copy(id = "sale-2") })
        assertEquals(listOf(sale), read().lagSales)
        assertEquals(attempt, read().attempt)

        val result = WithdrawalResult(attempt.authorization, 1)
        assertTrue(store.finish(ACCOUNT, attempt, result) { it.map { s -> s.copy(proven = true) } })
        assertEquals(listOf(sale.copy(proven = true)), read().lagSales)
        assertEquals(null, read().attempt)
    }

    @Test
    fun `the Dollars a review was planned over are kept in a tagged record, and a record without them reads as none`() {
        val planned = attempt.copy(authorization = attempt.authorization.copy(plannedDollarsUsdMicros = 1_000_002))
        val text = WithdrawalCodec.encode(planned)

        assertEquals(13, text.lines().single { it.startsWith("authorization=") }.substringAfter('=').split('|').size)
        assertEquals(planned, WithdrawalCodec.attempt(text))

        val bare = WithdrawalCodec.encode(attempt)
        assertEquals(12, bare.lines().single { it.startsWith("authorization=") }.substringAfter('=').split('|').size)
        assertEquals(null, WithdrawalCodec.attempt(bare).authorization.plannedDollarsUsdMicros)
    }

    @Test
    fun `an authorization row of eleven fields is neither kind and does not decode`() {
        val text = WithdrawalCodec.encode(attempt).lines().joinToString("\n") { line ->
            if (line.startsWith("authorization=")) line.split('|').take(11).joinToString("|") else line
        }

        assertFailsWith<Exception> { WithdrawalCodec.attempt(text) }
    }

    // endregion

    private companion object {
        const val ACCOUNT = "aa01"
        const val OTHER = "bb02"
        const val MOONY = "US517G5965aydkZ46HS38QLi7UQiSojurfbQfKCELFx"
        const val BITS = "cGfHiC6Kgg3FpFZvgwGcswsCRtp4aBP2fzuXRQPizuN"
        const val DESTINATION = "2VDW9dFE1ZXz4zWAbaBDQFynNVdRpQ73HyfSHMzBSL6Z"
        const val OWNER = "2RJD1KnDRGEkvuFfAGrJ7PD28LRE9LRDjZznDywagzmr"
    }
}
