package com.flipcash.app.tokens

import com.flipcash.app.core.dispatchers.TestDispatchers
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.opencode.model.accounts.AccountType
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * The bill the payer sees, with the real [UsdcDepositSweep] feeding the real [DepositWait]: what
 * the receipt consumer shows is the assertion, not the sweep's events. Two deposits swept before the
 * first one credits are one bill for their total, shown once the Dollars balance has risen by at
 * least that total; a partial rise shows nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DepositBillFromSweepTest {

    private val transactionOperations: TransactionOperations = mockk(relaxed = true)
    private val accountController: AccountController = mockk(relaxed = true)
    private val balancePoller: BalancePoller = mockk(relaxed = true)
    private val owner: AccountCluster = mockk(relaxed = true)
    private val ownerKey = PublicKey(ByteArray(32) { 7 }.toList())
    private val ownerId get() = ownerKey.base58()

    private val testDispatchers = TestDispatchers(TestCoroutineScheduler())
    private var clockNow = 1_000L
    private var balanceNow = Fiat.Zero

    private lateinit var sweep: UsdcDepositSweep

    private fun usd(micros: Long) = Fiat(micros, CurrencyCode.USD)

    private fun runBillTest(body: suspend TestScope.(DepositWait) -> Unit) = runTest(testDispatchers.dispatcher) {
        every { owner.authorityPublicKey } returns ownerKey
        coEvery { balancePoller.refreshedBalance(any()) } coAnswers { balanceNow }
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        sweep = UsdcDepositSweep(
            transactionOperations = transactionOperations,
            accountController = accountController,
            balancePoller = balancePoller,
            dispatchers = testDispatchers,
            maxRetries = 3,
            initialDelay = 10.milliseconds,
            backoffFactor = 1.0,
            pollInterval = 10.milliseconds,
            pollMaxAttempts = 2,
            slowPollInterval = 50.milliseconds,
            foreground = MutableStateFlow(true),
            clock = { clockNow },
        )
        val collector = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val wait = DepositWait(sweep, collector) { clockNow }
        try {
            body(wait)
        } finally {
            sweep.cancel()
        }
    }

    @After
    fun tearDown() {
        if (this::sweep.isInitialized) sweep.cancel()
    }

    private fun stubUsdc(micros: Long) {
        val info = mockk<AccountInfo> {
            every { accountType } returns AccountType.AssociatedToken
            every { balance } returns micros
            every { address } returns mockk<PublicKey>(relaxed = true)
        }
        coEvery { accountController.getAccount(any(), any(), any()) } returns Result.success(info)
    }

    private fun TestScope.advance(millis: Long) {
        testScheduler.advanceTimeBy(millis)
        testScheduler.runCurrent()
    }

    private fun DepositWait.armUsd() = arm(ownerId, CurrencyCode.USD, requireNotNull(Rational.parse("1")))

    @Test
    fun `two deposits swept before the first credit are one bill for the total, none on a partial rise`() =
        runBillTest { wait ->
            wait.armUsd()
            stubUsdc(10_000_000L)
            sweep.execute(owner)
            advance(100)
            stubUsdc(10_000_000L)
            sweep.execute(owner)
            advance(100)

            balanceNow = usd(10_000_000L) // only the first credit has landed
            advance(2_000)
            assertNull(wait.state.value.receipt)
            assertNotNull(wait.state.value.armed)

            balanceNow = usd(20_000_000L)
            advance(200)

            val receipt = assertNotNull(wait.state.value.receipt)
            assertEquals(20_000_000L, receipt.amount.quarks)
            assertNull(wait.state.value.armed)

            // Settled once: the receipt is not replaced by a second one.
            val id = receipt.id
            advance(5_000)
            assertEquals(id, wait.state.value.receipt?.id)
        }

    @Test
    fun `a 10 deposit and a 1 deposit swept before the credit are one bill for 11 on one rise of 11`() =
        runBillTest { wait ->
            wait.armUsd()
            stubUsdc(10_000_000L)
            sweep.execute(owner)
            advance(100)
            stubUsdc(1_000_000L)
            sweep.execute(owner)
            advance(100)

            balanceNow = usd(11_000_000L)
            advance(200)

            assertEquals(11_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
        }

    @Test
    fun `a single deposit credited a little over shows one bill for what was swept`() = runBillTest { wait ->
        wait.armUsd()
        stubUsdc(10_000_000L)
        sweep.execute(owner)
        advance(100)

        balanceNow = usd(15_000_000L)
        advance(200)

        // The bill restates the swept USDC, not the size of the rise.
        assertEquals(10_000_000L, assertNotNull(wait.state.value.receipt).amount.quarks)
    }

    @Test
    fun `a rise short of the swept total shows nothing while the wait is live`() = runBillTest { wait ->
        wait.armUsd()
        stubUsdc(10_000_000L)
        sweep.execute(owner)
        advance(100)

        balanceNow = usd(9_999_999L)
        advance(10_000)

        assertNull(wait.state.value.receipt)
        assertNotNull(wait.state.value.armed)
    }

    @Test
    fun `a copy that lands while the account is being read does not claim funds that were already there`() =
        runBillTest { wait ->
            stubUsdc(10_000_000L)
            // The read is in flight when the payer copies the address.
            coEvery { accountController.getAccount(any(), any(), any()) } coAnswers {
                delay(50)
                Result.success(
                    mockk<AccountInfo> {
                        every { accountType } returns AccountType.AssociatedToken
                        every { balance } returns 10_000_000L
                        every { address } returns mockk<PublicKey>(relaxed = true)
                    },
                )
            }
            sweep.execute(owner)
            advance(10)
            clockNow = 2_000L
            wait.armUsd()
            advance(100)

            balanceNow = usd(10_000_000L)
            advance(2_000)

            assertNull(wait.state.value.receipt)
            assertNotNull(wait.state.value.armed)
        }
}
