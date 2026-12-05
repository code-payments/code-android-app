package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.every
import io.mockk.mockk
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

    private fun newWait(scope: CoroutineScope = this.scope) = DepositWait(sweep, scope)

    private fun rate(text: String) = requireNotNull(Rational.parse(text))

    private fun landed(usdcMicros: Long, owner: String = OWNER) = SweptDeposit(owner, usdcMicros)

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
    fun `a deposit that cannot be restated ends the wait with no bill`() {
        val wait = newWait()
        wait.arm(OWNER, CurrencyCode.CAD, rate("1.4325"))

        // Beyond Long once restated into minor units.
        wait.sweepLanded(landed(Long.MAX_VALUE))

        assertNull(wait.state.value.armed)
        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `the sweep's report reaches the wait for the whole session`() = runTest {
        val wait = DepositWait(sweep, backgroundScope)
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
        val wait = DepositWait(sweep, CoroutineScope(job + coroutineContext.minusKey(Job)))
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

    private companion object {
        const val OWNER = "owner-a"
        const val OTHER = "owner-b"
    }
}
