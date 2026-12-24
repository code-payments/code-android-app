package com.flipcash.shared.transactionhistory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * When Money drops the local placeholder for a withdrawal in flight. The local record and the feed
 * entry share no id, so the only evidence is the entry's kind, its swap's end and its time (the
 * iOS `MoneyActivityRowContent.isListed` rule): never the amount, and never a feed row removed.
 */
class ProcessingWithdrawalListedTest {

    private val started = Instant.fromEpochSeconds(1_700_000_000L)

    private fun entry(
        settlement: WithdrawalSettlement?,
        at: Instant,
        leavesAsUsdc: Boolean = true,
        id: String = "aa",
    ) = TransactionListItem(
        id = id,
        messageId = listOf<Byte>(1),
        title = "t",
        timestamp = at,
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "-",
        amount = null,
        fee = null,
        canCancel = false,
        settlement = settlement,
        leavesAsUsdc = leavesAsUsdc,
    )

    private val local = ProcessingWithdrawal(amount = null, startedAt = started)

    private fun listed(vararg rows: TransactionListItem, local: ProcessingWithdrawal = this.local) =
        local.isListedIn(rows.toList())

    // --- what counts as listed ---

    @Test
    fun `a pending USDC withdrawal stamped after the start lists it`() {
        assertTrue(listed(entry(WithdrawalSettlement.Pending, started + 5.seconds)))
    }

    @Test
    fun `a settled USDC withdrawal stamped after the start lists it`() {
        assertTrue(listed(entry(WithdrawalSettlement.Completed, started + 5.seconds)))
        assertTrue(listed(entry(WithdrawalSettlement.Unknown, started + 5.seconds)))
        assertTrue(listed(entry(WithdrawalSettlement.Failed, started + 5.seconds)))
    }

    @Test
    fun `an older settled withdrawal does not list it, whatever its amount`() {
        // Same amount in the local record: the amount is never consulted, so an earlier settled
        // withdrawal cannot hide the new placeholder.
        val sameAmount = ProcessingWithdrawal(amount = null, startedAt = started)
        assertFalse(listed(entry(WithdrawalSettlement.Completed, started - 1.seconds), local = sameAmount))
        assertFalse(listed(entry(WithdrawalSettlement.Completed, started - 2.hours)))
    }

    @Test
    fun `an older pending withdrawal outside the clock slack does not list it`() {
        assertFalse(listed(entry(WithdrawalSettlement.Pending, started - 5.minutes - 1.seconds)))
        assertFalse(listed(entry(WithdrawalSettlement.Pending, started - 3.hours)))
    }

    @Test
    fun `a pending withdrawal stamped inside the clock slack lists it, to the second`() {
        assertTrue(listed(entry(WithdrawalSettlement.Pending, started - 5.minutes)))
        assertTrue(listed(entry(WithdrawalSettlement.Pending, started - 1.minutes)))
    }

    @Test
    fun `the slack follows the swap, not the outer state, so a settled one gets none`() {
        // The outer entry reads completed while the swap is pending: the item's settlement is the
        // swap's, so it is Pending here and gets the slack.
        assertTrue(listed(entry(WithdrawalSettlement.Pending, started - 2.minutes)))
        assertFalse(listed(entry(WithdrawalSettlement.Completed, started - 2.minutes)))
    }

    @Test
    fun `a withdrawal that leaves as another currency does not list it`() {
        assertFalse(listed(entry(WithdrawalSettlement.Pending, started + 5.seconds, leavesAsUsdc = false)))
        assertFalse(listed(entry(WithdrawalSettlement.Completed, started + 5.seconds, leavesAsUsdc = false)))
    }

    @Test
    fun `an entry that is not a withdrawal does not list it`() {
        assertFalse(listed(entry(settlement = null, at = started + 5.seconds)))
    }

    @Test
    fun `an unrelated entry beside a listed withdrawal changes nothing`() {
        val other = entry(null, started + 1.seconds, id = "bb")
        assertFalse(listed(other))
        assertTrue(listed(other, entry(WithdrawalSettlement.Pending, started + 2.seconds)))
    }

    @Test
    fun `no feed rows list nothing`() {
        assertFalse(listed())
    }

    // --- a start time that cannot be read ---

    @Test
    fun `with no readable start only a pending withdrawal lists it`() {
        val unknownStart = ProcessingWithdrawal(amount = null, startedAt = null)
        assertTrue(listed(entry(WithdrawalSettlement.Pending, started), local = unknownStart))
        // A settled one may be any older withdrawal: the placeholder stays.
        assertFalse(listed(entry(WithdrawalSettlement.Completed, started), local = unknownStart))
        assertFalse(listed(entry(WithdrawalSettlement.Failed, started), local = unknownStart))
        assertFalse(listed(entry(WithdrawalSettlement.Unknown, started), local = unknownStart))
        assertFalse(listed(entry(WithdrawalSettlement.Pending, started, leavesAsUsdc = false), local = unknownStart))
        assertFalse(listed(entry(null, started), local = unknownStart))
    }

    // --- the visible window ---

    private fun rows(count: Int, settlement: WithdrawalSettlement? = null, from: Int = 0) =
        (from until from + count).map { entry(settlement, started - (it + 1).hours, leavesAsUsdc = false, id = "r$it") }

    @Test
    fun `with no placeholder every slot is a row`() {
        val window = moneyActivityWindow(rows(11), processing = null, limit = 10)
        assertNull(window.processing)
        assertEquals(10, window.rows.size)
        assertTrue(window.hasMore)
    }

    @Test
    fun `a placeholder takes one slot of the limit`() {
        val window = moneyActivityWindow(rows(11), processing = local, limit = 10)
        assertEquals(local, window.processing)
        assertEquals(9, window.rows.size)
        assertEquals((0 until 9).map { "r$it" }, window.rows.map { it.id })
        assertTrue(window.hasMore)
    }

    @Test
    fun `See More is offered at the boundary only when a row is cut`() {
        // 9 rows and a placeholder fill 10 slots exactly: nothing is cut.
        val exact = moneyActivityWindow(rows(9), processing = local, limit = 10)
        assertEquals(9, exact.rows.size)
        assertFalse(exact.hasMore)
        // A tenth row has no slot beside the placeholder.
        val over = moneyActivityWindow(rows(10), processing = local, limit = 10)
        assertEquals(9, over.rows.size)
        assertTrue(over.hasMore)
        // Without a placeholder those ten rows all fit.
        val bare = moneyActivityWindow(rows(10), processing = null, limit = 10)
        assertEquals(10, bare.rows.size)
        assertFalse(bare.hasMore)
    }

    @Test
    fun `a listed withdrawal gives its slot back and keeps every feed row`() {
        val withdrawal = entry(WithdrawalSettlement.Pending, started + 1.seconds, id = "w")
        val feed = listOf(withdrawal) + rows(10)
        val window = moneyActivityWindow(feed, processing = local, limit = 10)
        assertNull(window.processing)
        assertEquals(feed.take(10), window.rows)
        assertTrue(window.hasMore)
    }

    @Test
    fun `a withdrawal listed in the last slot still hides the placeholder`() {
        val withdrawal = entry(WithdrawalSettlement.Pending, started + 1.seconds, id = "w")
        val feed = rows(9) + withdrawal
        val window = moneyActivityWindow(feed, processing = local, limit = 10)
        assertNull(window.processing)
        assertEquals(feed, window.rows)
        assertFalse(window.hasMore)
    }

    @Test
    fun `a withdrawal past the limit does not hide the placeholder`() {
        val withdrawal = entry(WithdrawalSettlement.Pending, started + 1.seconds, id = "w")
        val feed = rows(10) + withdrawal
        val window = moneyActivityWindow(feed, processing = local, limit = 10)
        assertEquals(local, window.processing)
        assertEquals(9, window.rows.size)
        assertTrue(window.hasMore)
    }

    @Test
    fun `a limit of one leaves the placeholder alone, a limit of zero shows nothing`() {
        val one = moneyActivityWindow(rows(2), processing = local, limit = 1)
        assertEquals(local, one.processing)
        assertTrue(one.rows.isEmpty())
        assertTrue(one.hasMore)
        assertTrue(moneyActivityWindow(rows(2), processing = local, limit = 0).rows.isEmpty())
    }

    @Test
    fun `the feed rows are returned in their own order and untouched`() {
        val a = entry(WithdrawalSettlement.Completed, started - 1.hours, id = "a")
        val b = entry(null, started - 2.hours, id = "b")
        val c = entry(WithdrawalSettlement.Pending, started - 3.hours, id = "c")
        val window = moneyActivityWindow(listOf(a, b, c), processing = local, limit = 10)
        assertEquals(local, window.processing)
        assertEquals(listOf(a, b, c), window.rows)
    }
}
