package com.flipcash.app.tokens

import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.opencode.model.accounts.AccountType
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.flipcash.app.core.dispatchers.TestDispatchers
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class UsdcDepositSweepTest {

    private val transactionOperations: TransactionOperations = mockk(relaxed = true)
    private val accountController: AccountController = mockk(relaxed = true)
    private val balancePoller: BalancePoller = mockk(relaxed = true)

    private val owner: AccountCluster = mockk(relaxed = true)
    private val ownerKey = PublicKey(ByteArray(32) { 7 }.toList())

    private val testDispatchers = TestDispatchers(TestCoroutineScheduler())

    private lateinit var sweep: UsdcDepositSweep

    /** The clock the sweep stamps the moment it sees USDC with. */
    private var clockNow = 4_200L

    @Before
    fun setUp() {
        every { owner.authorityPublicKey } returns ownerKey
        coEvery { balancePoller.refreshedBalance(any()) } returns Fiat.Zero
        coEvery {
            balancePoller.awaitBalanceChange(any(), any(), any(), any(), any())
        } returns Result.success(Fiat.Zero)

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
            clock = { clockNow },
        )
    }

    @After
    fun tearDown() {
        sweep.cancel()
    }

    private fun stubUsdcAccount(balance: Long, type: AccountType = AccountType.AssociatedToken) {
        val accountInfo = mockk<AccountInfo> {
            every { accountType } returns type
            every { this@mockk.balance } returns balance
            every { address } returns mockk<PublicKey>(relaxed = true)
        }
        coEvery {
            accountController.getAccount(any(), any(), any())
        } returns Result.success(accountInfo)
    }

    private fun stubNoUsdcAccount() {
        coEvery {
            accountController.getAccount(any(), any(), any())
        } returns Result.failure(RuntimeException("not found"))
    }

    @Test
    fun `gives up after max retries when USDC account is not found`() = runTest(testDispatchers.dispatcher) {
        stubNoUsdcAccount()

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify(exactly = 0) {
            transactionOperations.swapUsdc(any(), any())
        }
    }

    @Test
    fun `gives up after max retries when account type is not AssociatedToken`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 1_000_000L, type = AccountType.Primary)

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify(exactly = 0) {
            transactionOperations.swapUsdc(any(), any())
        }
    }

    @Test
    fun `gives up after max retries when USDC balance stays zero`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 0L)

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify(exactly = 0) {
            transactionOperations.swapUsdc(any(), any())
        }
    }

    /** A foreground screen's poll asks once per tick, so its cadence is its own and not the backoff's. */
    @Test
    fun `a single check reads the account once and gives up without backing off`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 0L)

        sweep.execute(owner, retry = false)
        advanceUntilIdle()

        coVerify(exactly = 1) { accountController.getAccount(any(), any(), any()) }
        coVerify(exactly = 0) { transactionOperations.swapUsdc(any(), any()) }
    }

    @Test
    fun `a single check that finds USDC sweeps it`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 2_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner, retry = false)
        advanceUntilIdle()

        coVerify(exactly = 1) { transactionOperations.swapUsdc(owner, 2_000_000L) }
    }

    @Test
    fun `retries until balance appears then sweeps`() = runTest(testDispatchers.dispatcher) {
        var callCount = 0
        coEvery {
            accountController.getAccount(any(), any(), any())
        } coAnswers {
            callCount++
            val balance = if (callCount >= 3) 2_000_000L else 0L
            val accountInfo = mockk<AccountInfo> {
                every { accountType } returns AccountType.AssociatedToken
                every { this@mockk.balance } returns balance
                every { address } returns mockk<PublicKey>(relaxed = true)
            }
            Result.success(accountInfo)
        }
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify {
            transactionOperations.swapUsdc(owner, 2_000_000L)
        }
    }

    @Test
    fun `calls swapUsdc with correct amount when balance is positive`() = runTest(testDispatchers.dispatcher) {
        val amount = 5_000_000L
        stubUsdcAccount(balance = amount)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify {
            transactionOperations.swapUsdc(owner, amount)
        }
    }

    @Test
    fun `reports USDC seen once a balance appears, then the swap`() = runTest(testDispatchers.dispatcher) {
        var callCount = 0
        coEvery {
            accountController.getAccount(any(), any(), any())
        } coAnswers {
            callCount++
            val balance = if (callCount >= 2) 1_000_000L else 0L
            val accountInfo = mockk<AccountInfo> {
                every { accountType } returns AccountType.AssociatedToken
                every { this@mockk.balance } returns balance
                every { address } returns mockk<PublicKey>(relaxed = true)
            }
            Result.success(accountInfo)
        }
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        val seen = collectMilestones()

        sweep.execute(owner)
        // A second caller finds this sweep in flight and still sees its milestones.
        sweep.execute(owner)
        advanceUntilIdle()

        assertEquals(listOf(UsdcSweepMilestone.UsdcSeen, UsdcSweepMilestone.Swapped), seen)
    }

    @Test
    fun `reports neither when no USDC appears, and no swap when it fails`() = runTest(testDispatchers.dispatcher) {
        val seen = collectMilestones()
        stubUsdcAccount(balance = 0L)

        sweep.execute(owner)
        advanceUntilIdle()
        assertEquals(emptyList(), seen)

        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.failure(RuntimeException("boom"))

        sweep.execute(owner)
        advanceUntilIdle()
        assertEquals(listOf(UsdcSweepMilestone.UsdcSeen), seen)
    }

    @Test
    fun `reports the USDC a swap turned into Dollars with its owner, and none when it fails`() = runTest(testDispatchers.dispatcher) {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }

        stubUsdcAccount(balance = 10_010_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.failure(RuntimeException("boom"))
        sweep.execute(owner)
        advanceUntilIdle()
        assertEquals(emptyList(), swept)

        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        sweep.execute(owner)
        advanceUntilIdle()
        assertEquals(
            listOf(SweptDeposit(owner = ownerKey.base58(), usdcMicros = 10_010_000L, observedAt = 4_200L)),
            swept,
        )
    }

    @Test
    fun `stamps a deposit with when its USDC was seen, not when the swap or the poll finished`() = runTest(testDispatchers.dispatcher) {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        stubUsdcAccount(balance = 2_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } coAnswers {
            clockNow = 9_000L
            Result.success(Unit)
        }

        sweep.execute(owner)
        advanceUntilIdle()

        assertEquals(listOf(4_200L), swept.map { it.observedAt })
    }

    @Test
    fun `two transfers waiting in the account go out as one swap and one report for their sum`() = runTest(testDispatchers.dispatcher) {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        stubUsdcAccount(balance = 3_000_000L + 4_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify(exactly = 1) { transactionOperations.swapUsdc(owner, 7_000_000L) }
        assertEquals(listOf(7_000_000L), swept.map { it.usdcMicros })
    }

    private fun TestScope.collectMilestones(): List<UsdcSweepMilestone> {
        val seen = mutableListOf<UsdcSweepMilestone>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.milestones.collect { seen += it }
        }
        return seen
    }

    @Test
    fun `polls for USDF balance above the pre-sweep balance on successful swap`() = runTest(testDispatchers.dispatcher) {
        val preSweep = Fiat(5_000_000L, CurrencyCode.USD)
        coEvery { balancePoller.refreshedBalance(Mint.usdf) } returns preSweep
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        val predicate = slot<(Fiat, Fiat) -> Boolean>()
        coEvery {
            balancePoller.awaitBalanceChange(any(), any(), capture(predicate), any(), any())
        } returns Result.success(Fiat(6_000_000L, CurrencyCode.USD))

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify {
            balancePoller.awaitBalanceChange(
                mint = Mint.usdf,
                baseline = preSweep,
                predicate = any(),
                interval = 10.milliseconds,
                maxAttempts = 2,
            )
        }
        // A Dollars balance that was already there is not the deposit: only a rise past it counts.
        assertEquals(false, predicate.captured(preSweep, preSweep))
        assertEquals(false, predicate.captured(preSweep, Fiat(4_000_000L, CurrencyCode.USD)))
        assertEquals(true, predicate.captured(preSweep, Fiat(5_000_001L, CurrencyCode.USD)))
    }

    @Test
    fun `reads the pre-sweep balance before the swap`() = runTest(testDispatchers.dispatcher) {
        val order = mutableListOf<String>()
        coEvery { balancePoller.refreshedBalance(Mint.usdf) } coAnswers {
            order += "balance"
            Fiat.Zero
        }
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } coAnswers {
            order += "swap"
            Result.success(Unit)
        }

        sweep.execute(owner)
        advanceUntilIdle()

        assertEquals(listOf("balance", "swap"), order)
    }

    @Test
    fun `reports the bill only once the Dollars balance has risen, after the Swapped milestone`() = runTest(testDispatchers.dispatcher) {
        val events = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.milestones.collect { events += "milestone:$it" }
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { events += "swept:${it.usdcMicros}" }
        }
        stubUsdcAccount(balance = 3_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        coEvery {
            balancePoller.awaitBalanceChange(any(), any(), any(), any(), any())
        } coAnswers {
            kotlinx.coroutines.delay(500)
            Result.success(Fiat(3_000_000L, CurrencyCode.USD))
        }

        sweep.execute(owner)
        testScheduler.advanceTimeBy(250)
        testScheduler.runCurrent()
        assertEquals(listOf("milestone:UsdcSeen", "milestone:Swapped"), events)

        advanceUntilIdle()
        assertEquals(listOf("milestone:UsdcSeen", "milestone:Swapped", "swept:3000000"), events)
    }

    @Test
    fun `reports no bill when the Dollars balance never rises`() = runTest(testDispatchers.dispatcher) {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        coEvery {
            balancePoller.awaitBalanceChange(any(), any(), any(), any(), any())
        } returns Result.failure(BalancePollError.Timeout(Mint.usdf, 2))

        sweep.execute(owner)
        advanceUntilIdle()

        assertEquals(emptyList(), swept)
    }

    @Test
    fun `does not poll for USDF balance when swap fails`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 1_000_000L)
        coEvery {
            transactionOperations.swapUsdc(any(), any())
        } returns Result.failure(RuntimeException("swap failed"))

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify(exactly = 0) {
            balancePoller.awaitBalanceChange(any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `completes gracefully when USDF balance poll times out`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        coEvery {
            balancePoller.awaitBalanceChange(any(), any(), any(), any(), any())
        } returns Result.failure(BalancePollError.Timeout(Mint.usdf, 2))

        sweep.execute(owner)
        advanceUntilIdle()

        coVerify {
            balancePoller.awaitBalanceChange(any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `does not execute concurrently when job is active`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } coAnswers {
            kotlinx.coroutines.delay(500)
            Result.success(Unit)
        }

        sweep.execute(owner)
        sweep.execute(owner)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            transactionOperations.swapUsdc(any(), any())
        }
    }

    @Test
    fun `cancel stops active job`() = runTest(testDispatchers.dispatcher) {
        coEvery {
            accountController.getAccount(any(), any(), any())
        } coAnswers {
            kotlinx.coroutines.delay(5000)
            val accountInfo = mockk<AccountInfo> {
                every { accountType } returns AccountType.AssociatedToken
                every { balance } returns 1_000_000L
                every { address } returns mockk<PublicKey>(relaxed = true)
            }
            Result.success(accountInfo)
        }
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        sweep.cancel()
        advanceUntilIdle()

        coVerify(exactly = 0) {
            transactionOperations.swapUsdc(any(), any())
        }
    }

    @Test
    fun `sweep timers are tightened and keep their budgets`() {
        assertEquals(1.seconds, UsdcDepositSweep.INITIAL_DELAY)
        assertEquals(2.0, UsdcDepositSweep.BACKOFF_FACTOR)
        assertEquals(7, UsdcDepositSweep.MAX_RETRIES)
        // 1s + 2s + ... + 32s of waiting between the 7 attempts
        assertEquals(63, (0 until UsdcDepositSweep.MAX_RETRIES - 1).sumOf { 1 shl it })
        assertEquals(1.seconds, UsdcDepositSweep.POLL_INTERVAL)
        assertEquals(60.seconds, UsdcDepositSweep.POLL_INTERVAL * UsdcDepositSweep.POLL_MAX_ATTEMPTS)
    }
}
