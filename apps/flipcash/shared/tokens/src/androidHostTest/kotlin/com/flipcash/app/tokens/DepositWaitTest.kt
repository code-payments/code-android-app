package com.flipcash.app.tokens

import com.flipcash.app.core.dispatchers.TestDispatchers
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of iOS `DepositWaitTests`, one test for one. */
@OptIn(ExperimentalCoroutinesApi::class)
class DepositWaitTest {

    private val swept = MutableSharedFlow<Long>(extraBufferCapacity = 2)
    private val sweep: UsdcDepositSweep = mockk(relaxed = true) {
        every { this@mockk.swept } returns this@DepositWaitTest.swept
    }

    private fun newWait() = DepositWait(sweep, TestDispatchers(TestCoroutineScheduler()))

    private fun rate(text: String) = requireNotNull(Rational.parse(text))

    @Test
    fun `a landed deposit is restated in the armed currency, 6_99 USDC at 1_4325 CAD is 10_01`() {
        val wait = newWait()
        wait.arm(CurrencyCode.CAD, rate("1.4325"))

        wait.sweepLanded(6_990_000L)

        val receipt = assertNotNull(wait.state.value.receipt)
        assertEquals(CurrencyCode.CAD, receipt.amount.currencyCode)
        assertEquals(10_010_000L, receipt.amount.quarks)
        assertNull(wait.state.value.armed)
    }

    @Test
    fun `a sweep with no wait armed shows no bill`() {
        val wait = newWait()

        wait.sweepLanded(10_000_000L)

        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `the bill shows once, a second sweep after it adds no bill`() {
        val wait = newWait()
        wait.arm(CurrencyCode.USD, rate("1"))
        wait.sweepLanded(10_000_000L)
        assertEquals(10_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)

        wait.putInWallet()
        wait.sweepLanded(5_000_000L)

        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `copying again re-arms the wait with the newer currency`() {
        val wait = newWait()
        wait.arm(CurrencyCode.USD, rate("1"))
        wait.arm(CurrencyCode.CAD, rate("1.4325"))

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
        wait.arm(CurrencyCode.CAD, rate("1.4325"))

        // Beyond Long once restated into minor units.
        wait.sweepLanded(Long.MAX_VALUE)

        assertNull(wait.state.value.armed)
        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `the sweep's report reaches the wait for the whole session`() = runTest {
        val wait = DepositWait(sweep, TestDispatchers(testScheduler))
        wait.arm(CurrencyCode.USD, rate("1"))
        runCurrent()

        swept.emit(10_000_000L)
        runCurrent()

        assertEquals(10_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
        assertNull(wait.state.value.armed)
    }
}
