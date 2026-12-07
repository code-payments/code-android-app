package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of iOS `DepositWaitTests`, one test for one, plus the owner scoping Android adds. */
@OptIn(ExperimentalCoroutinesApi::class)
class DepositWaitTest {

    private val swept = MutableSharedFlow<SweptDeposit>(extraBufferCapacity = 2)
    private val sweep: UsdcDepositSweep = mockk(relaxed = true) {
        every { this@mockk.swept } returns this@DepositWaitTest.swept
    }

    private val scope = TestScope()

    /** The clock the wait stamps arming with; tests move it to put a sweep before or after an arm. */
    private var now = 1_000L

    private fun newWait(scope: CoroutineScope = this.scope) = DepositWait(sweep, scope) { now }

    private fun rate(text: String) = requireNotNull(Rational.parse(text))

    /** A sweep that saw its USDC at [observedAt], by default the current time on the wait's clock. */
    private fun landed(usdcMicros: Long, owner: String = OWNER, observedAt: Long = now) =
        SweptDeposit(owner, usdcMicros, observedAt)

    @Test
    fun `a landed deposit is restated in the armed currency, 6_99 USDC at 1_4325 CAD is 10_01`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))

        wait.sweepLanded(landed(6_990_000L))

        val receipt = assertNotNull(wait.state.value.receipt)
        assertEquals(CurrencyCode.CAD, receipt.amount.currencyCode)
        assertEquals(10_010_000L, receipt.amount.quarks)
        assertNull(wait.state.value.armed)
    }

    @Test
    fun `a sweep with no wait armed shows no bill`() {
        val wait = newWait()

        wait.sweepLanded(landed(10_000_000L))

        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `the bill shows once, a second sweep after it adds no bill`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        wait.sweepLanded(landed(10_000_000L))
        assertEquals(10_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)

        wait.putInWallet()
        wait.sweepLanded(landed(5_000_000L))

        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `copying again re-arms the wait with the newer currency`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))

        assertEquals(CurrencyCode.CAD, wait.state.value.armed?.currency)
    }

    @Test
    fun `the newest host presents the bill, removing it hands the bill back`() {
        val wait = newWait()
        wait.addHost("root")
        wait.addHost("request")

        assertTrue(wait.isFrontHost("request"))
        assertFalse(wait.isFrontHost("root"))

        wait.removeHost("request")

        assertTrue(wait.isFrontHost("root"))
    }

    @Test
    fun `the global host stays behind a screen host whichever joined first`() {
        val wait = newWait()
        wait.addHost("deposit")
        wait.addHost("root", global = true)

        assertTrue(wait.isFrontHost("deposit"))
        assertFalse(wait.isFrontHost("root"))

        wait.removeHost("deposit")

        assertTrue(wait.isFrontHost("root"))
    }

    @Test
    fun `a deposit that cannot be restated ends the wait with no bill and keeps what it needs to try again`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))

        // Beyond Long once restated into minor units.
        wait.sweepLanded(landed(Long.MAX_VALUE))

        assertNull(wait.state.value.armed)
        assertNull(wait.state.value.receipt)
        val unrestated = assertNotNull(wait.state.value.unrestated)
        assertEquals(OWNER, unrestated.owner)
        assertEquals(CurrencyCode.CAD, unrestated.currency)
        assertEquals(Long.MAX_VALUE, unrestated.usdcMicros)
    }

    @Test
    fun `retrying a failed restatement at a rate that fits shows the bill and clears the failure`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(Long.MAX_VALUE))

        wait.retryRestatement(CurrencyCode.CAD, rate("0.001"))

        assertNull(wait.state.value.unrestated)
        val receipt = assertNotNull(wait.state.value.receipt)
        assertEquals(CurrencyCode.CAD, receipt.amount.currencyCode)
    }

    @Test
    fun `retrying a failed restatement that still overflows keeps the failure and shows no bill`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(Long.MAX_VALUE))
        val before = wait.state.value

        wait.retryRestatement(CurrencyCode.CAD, rate("1.4325"))

        assertEquals(before, wait.state.value)
    }

    @Test
    fun `a retry with nothing failed does nothing`() {
        val wait = newWait()

        wait.retryRestatement(CurrencyCode.CAD, rate("1.4325"))

        assertEquals(DepositWait.State(), wait.state.value)
    }

    @Test
    fun `copying the address again keeps a failed restatement until it is restated`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(Long.MAX_VALUE))

        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))

        assertEquals(Long.MAX_VALUE, assertNotNull(wait.state.value.unrestated).usdcMicros)
        assertNotNull(wait.state.value.armed)
    }

    @Test
    fun `the next deposit's bill covers the failed amount too and clears the failure`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        // 7e18 micros overflows at 1.4325 but not at 1:1.
        wait.sweepLanded(landed(7_000_000_000_000_000_000L))
        assertNotNull(wait.state.value.unrestated)

        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        wait.sweepLanded(landed(1_000_000_000_000_000_000L))

        val receipt = assertNotNull(wait.state.value.receipt)
        assertEquals(8_000_000_000_000_000_000L, receipt.amount.quarks)
        assertNull(wait.state.value.unrestated)
        assertNull(wait.state.value.armed)
    }

    @Test
    fun `a failed amount that cannot be added to the next one is dropped for the new bill`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(Long.MAX_VALUE))

        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(10_000_000L))

        val receipt = assertNotNull(wait.state.value.receipt)
        // 10 USDC at 1.4325 is 14.325 CAD, floored to the cent.
        assertEquals(14_320_000L, receipt.amount.quarks)
        assertNull(wait.state.value.unrestated)
    }

    @Test
    fun `a next deposit that also fails keeps the combined amount for the retry`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(7_000_000_000_000_000_000L))

        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(1_000_000_000_000_000_000L))

        assertEquals(8_000_000_000_000_000_000L, assertNotNull(wait.state.value.unrestated).usdcMicros)
        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `another account's failed restatement is not added to this account's bill`() {
        val wait = newWait()
        wait.arm("other", CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(Long.MAX_VALUE, owner = "other"))

        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(10_000_000L))

        assertEquals(14_320_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
        assertNull(wait.state.value.unrestated)
    }

    @Test
    fun `logging out clears a failed restatement`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        wait.sweepLanded(landed(Long.MAX_VALUE))

        wait.reset()

        assertNull(wait.state.value.unrestated)
    }

    @Test
    fun `the sweep's report reaches the wait for the whole session`() = runTest {
        val wait = DepositWait(sweep, backgroundScope) { now }
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        runCurrent()

        swept.emit(landed(10_000_000L))
        runCurrent()

        assertEquals(10_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
        assertNull(wait.state.value.armed)
    }

    @Test
    fun `the wait collects in the scope it is given and stops with it`() = runTest {
        val job = Job()
        val wait = DepositWait(sweep, CoroutineScope(job + coroutineContext.minusKey(Job))) { now }
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        runCurrent()
        job.cancel()
        runCurrent()

        swept.emit(landed(10_000_000L))
        runCurrent()

        assertNull(wait.state.value.receipt)
        assertEquals(OWNER, wait.state.value.armed?.owner)
    }

    @Test
    fun `a sweep for another owner leaves this owner's wait armed and shows no bill`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))

        wait.sweepLanded(landed(10_000_000L, owner = OTHER))

        assertNull(wait.state.value.receipt)
        assertEquals(OWNER, wait.state.value.armed?.owner)
    }

    @Test
    fun `a wait armed by one owner is not consumed by another owner's sweep, then lands for its own`() {
        val wait = newWait()
        wait.arm(OTHER, CurrencyCode.USD, rate("1"))

        wait.sweepLanded(landed(10_000_000L, owner = OWNER))
        assertNull(wait.state.value.receipt)

        wait.sweepLanded(landed(4_000_000L, owner = OTHER))
        assertEquals(4_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
    }

    @Test
    fun `logging out clears the armed wait and the pending bill`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        wait.sweepLanded(landed(10_000_000L))
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))
        assertNotNull(wait.state.value.receipt)
        assertNotNull(wait.state.value.armed)

        wait.reset()

        assertNull(wait.state.value.receipt)
        assertNull(wait.state.value.armed)
    }

    @Test
    fun `after an account switch the new owner's sweep does not pick up the old owner's wait`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))

        wait.reset()
        wait.sweepLanded(landed(10_000_000L, owner = OTHER))

        assertNull(wait.state.value.receipt)
        assertNull(wait.state.value.armed)
    }

    @Test
    fun `a sweep that saw its USDC before the wait was armed leaves the wait armed and shows no bill`() {
        val wait = newWait()
        now = 2_000L
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))

        wait.sweepLanded(landed(10_000_000L, observedAt = 1_999L))

        assertNull(wait.state.value.receipt)
        assertNotNull(wait.state.value.armed)
    }

    @Test
    fun `a pre-arm sweep does not consume the wait, the sweep that saw USDC after arming still does`() {
        val wait = newWait()
        now = 2_000L
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))

        wait.sweepLanded(landed(10_000_000L, observedAt = 500L))
        wait.sweepLanded(landed(4_000_000L, observedAt = 2_500L))

        assertEquals(4_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
        assertNull(wait.state.value.armed)
    }

    @Test
    fun `a sweep that saw its USDC at the instant of arming counts`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))

        wait.sweepLanded(landed(3_000_000L, observedAt = now))

        assertNotNull(wait.state.value.receipt)
    }

    @Test
    fun `copying again keeps the wait's start, so a sweep seen between the two copies still counts`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        val firstCopy = now
        now += 1_000L
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))

        wait.sweepLanded(landed(6_990_000L, observedAt = firstCopy + 500L))

        assertEquals(CurrencyCode.CAD, assertNotNull(wait.state.value.receipt).amount.currencyCode)
    }

    @Test
    fun `a wait armed again after its bill starts afresh, so an older sweep does not count for it`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        wait.sweepLanded(landed(1_000_000L))
        wait.putInWallet()
        now = 5_000L
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))

        wait.sweepLanded(landed(2_000_000L, observedAt = 4_000L))

        assertNull(wait.state.value.receipt)
        assertNotNull(wait.state.value.armed)
    }

    @Test
    fun `two transfers swept together give one bill for their sum`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.USD, rate("1"))

        // The sweep swaps the whole USDC balance in one swap, so both transfers are one deposit.
        wait.sweepLanded(landed(3_000_000L + 4_000_000L))

        assertEquals(7_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
        assertNull(wait.state.value.armed)
    }

    /** The sweep's watch for the credit keeps going exactly while the owner's wait is open. */
    @Test
    fun `the sweep keeps watching for the credit only while that owner's wait is armed`() {
        val live = slot<(String) -> Boolean>()
        val wait = newWait()
        verify { sweep.isWaitLive = capture(live) }

        assertFalse(live.captured(OWNER)) // nothing armed

        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        assertTrue(live.captured(OWNER))
        assertFalse(live.captured(OTHER)) // another account's wait doesn't keep this watch going

        wait.sweepLanded(landed(1_000_000L)) // the bill shows: the wait is over
        assertFalse(live.captured(OWNER))

        wait.arm(OWNER, CurrencyCode.USD, rate("1"))
        wait.reset() // a logout
        assertFalse(live.captured(OWNER))
    }

    private companion object {
        const val OWNER = "owner-a"
        const val OTHER = "owner-b"
    }
}
