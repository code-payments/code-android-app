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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
import kotlin.test.assertTrue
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

    /** Whether the app is in the foreground, as the sweep's watch for the credit sees it. */
    private val appForeground = MutableStateFlow(true)

    /** Whether the wait for the deposit is still open, as the sweep's watch for the credit sees it. */
    private var waitLive = false

    /** The Dollars balance before the swap (the sweep's first read) and after it (every read since). */
    private var preSweepBalance = Fiat.Zero
    private var balanceNow = Fiat(1_000_000L, CurrencyCode.USD)

    /** How many times the sweep has read the Dollars balance, the pre-sweep read included. */
    private var balanceReads = 0

    @Before
    fun setUp() {
        every { owner.authorityPublicKey } returns ownerKey
        coEvery { balancePoller.refreshedBalance(any()) } coAnswers {
            balanceReads++
            if (balanceReads == 1) preSweepBalance else balanceNow
        }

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
            foreground = appForeground,
            clock = { clockNow },
        )
        sweep.isWaitLive = { waitLive }
    }

    @After
    fun tearDown() {
        sweep.cancel()
    }

    /**
     * A test of the watch for the credit, which has no end while the wait is live: `runTest` runs the
     * scheduler to idle when the body returns, so the sweep is cancelled first, pass or fail.
     */
    private fun runWatchTest(body: suspend TestScope.() -> Unit) = runTest(testDispatchers.dispatcher) {
        try {
            body()
        } finally {
            sweep.cancel()
        }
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

        balanceNow = Fiat(10_010_000L, CurrencyCode.USD)
        stubUsdcAccount(balance = 10_010_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.failure(RuntimeException("boom"))
        sweep.execute(owner)
        advanceUntilIdle()
        assertEquals(emptyList(), swept)

        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        balanceReads = 0 // the second sweep reads its own pre-sweep balance first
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
        balanceNow = Fiat(2_000_000L, CurrencyCode.USD)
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
    fun `stamps a deposit before the account read starts, so a copy during the read does not count`() = runTest(testDispatchers.dispatcher) {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        balanceNow = Fiat(2_000_000L, CurrencyCode.USD)
        val before = clockNow
        coEvery { accountController.getAccount(any(), any(), any()) } coAnswers {
            clockNow = before + 3_000L // the read takes a while; the payer copies the address meanwhile
            Result.success(
                mockk<AccountInfo> {
                    every { accountType } returns AccountType.AssociatedToken
                    every { balance } returns 2_000_000L
                    every { address } returns mockk<PublicKey>(relaxed = true)
                },
            )
        }
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advanceUntilIdle()

        assertEquals(listOf(before), swept.map { it.observedAt })
    }

    @Test
    fun `two transfers waiting in the account go out as one swap and one report for their sum`() = runTest(testDispatchers.dispatcher) {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        balanceNow = Fiat(7_000_000L, CurrencyCode.USD)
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
    fun `a Dollars balance that was already there is not the deposit, only a rise past it is`() = runWatchTest {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        waitLive = true
        preSweepBalance = Fiat(5_000_000L, CurrencyCode.USD)
        balanceNow = Fiat(5_000_000L, CurrencyCode.USD) // as much as before: no deposit yet
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        assertEquals(emptyList(), swept)

        balanceNow = Fiat(4_000_000L, CurrencyCode.USD) // lower: still none
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        assertEquals(emptyList(), swept)

        balanceNow = Fiat(5_999_999L, CurrencyCode.USD) // a rise, but short of the 1_000_000 swept
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        assertEquals(emptyList(), swept)

        balanceNow = Fiat(6_000_000L, CurrencyCode.USD)
        testScheduler.advanceTimeBy(500)
        testScheduler.runCurrent()
        assertEquals(listOf(1_000_000L), swept.map { it.usdcMicros })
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

        // The watch for the credit that follows reads the balance again; the order up to the swap is what counts.
        assertEquals(listOf("balance", "swap"), order.take(2))
    }

    @Test
    fun `reports the bill only once the Dollars balance has risen, after the Swapped milestone`() = runWatchTest {
        val events = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.milestones.collect { events += "milestone:$it" }
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { events += "swept:${it.usdcMicros}" }
        }
        waitLive = true
        stubUsdcAccount(balance = 3_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)
        balanceNow = Fiat.Zero // the Dollars have not shown yet

        sweep.execute(owner)
        testScheduler.advanceTimeBy(250)
        testScheduler.runCurrent()
        assertEquals(listOf("milestone:UsdcSeen", "milestone:Swapped"), events)

        balanceNow = Fiat(3_000_000L, CurrencyCode.USD)
        testScheduler.advanceTimeBy(250)
        testScheduler.runCurrent()
        assertEquals(listOf("milestone:UsdcSeen", "milestone:Swapped", "swept:3000000"), events)
    }

    @Test
    fun `with nobody waiting the watch ends after its first looks and reports no bill`() = runTest(testDispatchers.dispatcher) {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        waitLive = false
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advanceUntilIdle()

        assertEquals(emptyList(), swept)
        // The pre-sweep read plus the two fast looks (`pollMaxAttempts`), then it stops.
        assertEquals(3, balanceReads)
    }

    @Test
    fun `does not watch the USDF balance when swap fails`() = runTest(testDispatchers.dispatcher) {
        stubUsdcAccount(balance = 1_000_000L)
        coEvery {
            transactionOperations.swapUsdc(any(), any())
        } returns Result.failure(RuntimeException("swap failed"))

        sweep.execute(owner)
        advanceUntilIdle()

        // Only the pre-sweep read.
        assertEquals(1, balanceReads)
    }

    @Test
    fun `keeps watching long past the old cap while the wait is live, then reports the credit`() = runWatchTest {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        waitLive = true
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        // The old cap was `pollMaxAttempts` (2 here) looks; a minute of looks later it is still waiting.
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertEquals(emptyList(), swept)
        assertTrue(balanceReads > 100, "looked well past the old cap: $balanceReads reads")

        balanceNow = Fiat(1_000_000L, CurrencyCode.USD)
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        assertEquals(listOf(1_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `stops watching once the credit lands`() = runWatchTest {
        waitLive = true
        balanceNow = Fiat(1_000_000L, CurrencyCode.USD)
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        val readsAtCredit = balanceReads

        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()

        assertEquals(readsAtCredit, balanceReads)
    }

    @Test
    fun `stops watching when the wait is no longer live`() = runWatchTest {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        waitLive = true
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
        assertTrue(balanceReads > 3)

        waitLive = false // the user left the flow: a logout, an account switch, or a bill already shown
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        val readsAfterLeaving = balanceReads
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()

        assertEquals(readsAfterLeaving, balanceReads)
        assertEquals(emptyList(), swept)
    }

    @Test
    fun `asks nothing while the app is in the background and picks up on return`() = runWatchTest {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        waitLive = true
        balanceNow = Fiat(1_000_000L, CurrencyCode.USD) // the credit is already there
        appForeground.value = false
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        // Only the pre-sweep read: the watch is paused and the credit is not reported yet.
        assertEquals(1, balanceReads)
        assertEquals(emptyList(), swept)

        appForeground.value = true
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent()
        assertEquals(listOf(1_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `pauses mid-watch in the background and goes on in the foreground`() = runWatchTest {
        waitLive = true
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()

        appForeground.value = false
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        val readsWhenHidden = balanceReads
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertEquals(readsWhenHidden, balanceReads)

        appForeground.value = true
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertTrue(balanceReads > readsWhenHidden)
    }

    @Test
    fun `a look that fails keeps the wait going silently`() = runWatchTest {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        waitLive = true
        var offline = true
        coEvery { balancePoller.refreshedBalance(any()) } coAnswers {
            balanceReads++
            when {
                balanceReads == 1 -> Fiat.Zero
                offline -> throw java.io.IOException("offline")
                else -> Fiat(1_000_000L, CurrencyCode.USD)
            }
        }
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
        assertEquals(emptyList(), swept)
        assertTrue(balanceReads > 3)

        offline = false
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertEquals(listOf(1_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `cancel stops the watch for the credit`() = runWatchTest {
        waitLive = true
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        sweep.cancel()
        val readsAtCancel = balanceReads
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()

        assertEquals(readsAtCancel, balanceReads)
    }

    @Test
    fun `pausing for the background keeps the owed credit, and the watch reports it on return`() = runWatchTest {
        val swept = collectSwept()
        waitLive = true
        readBalanceLive()
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advance(100) // swept; the credit has not shown

        appForeground.value = false
        sweep.pause()
        advance(5_000)
        balanceNow = Fiat(1_000_000L, CurrencyCode.USD) // the credit lands while the app is hidden
        advance(5_000)
        assertEquals(emptyList(), swept) // nothing is asked while hidden

        appForeground.value = true
        advance(100)

        assertEquals(listOf(1_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `pausing stops a sweep that is still looking for USDC`() = runWatchTest {
        stubNoUsdcAccount()
        sweep.execute(owner)
        advance(5)
        sweep.pause()
        val looks = 3
        advance(1_000)

        coVerify(atMost = looks) { accountController.getAccount(any(), any(), any()) }
        coVerify(exactly = 0) { transactionOperations.swapUsdc(any(), any()) }
    }

    @Test
    fun `a watch for the credit does not keep the next sweep from running`() = runWatchTest {
        waitLive = true
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        sweep.execute(owner)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()

        coVerify(exactly = 2) { transactionOperations.swapUsdc(any(), any()) }
    }

    /** Reads the Dollars balance as [balanceNow] at the moment of every read, the pre-sweep ones included. */
    private fun readBalanceLive() {
        coEvery { balancePoller.refreshedBalance(any()) } coAnswers {
            balanceReads++
            balanceNow
        }
    }

    private fun TestScope.collectSwept(): List<SweptDeposit> {
        val swept = mutableListOf<SweptDeposit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sweep.swept.collect { swept += it }
        }
        return swept
    }

    private fun TestScope.advance(millis: Long) {
        testScheduler.advanceTimeBy(millis)
        testScheduler.runCurrent()
    }

    @Test
    fun `two sweeps before the first credit are reported once, for their total, when the balance has risen by it`() = runWatchTest {
        val swept = collectSwept()
        waitLive = true
        readBalanceLive()
        balanceNow = Fiat.Zero
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        stubUsdcAccount(balance = 10_000_000L)
        sweep.execute(owner)
        advance(100)
        // The first deposit has not shown in Dollars when the second one is swept.
        stubUsdcAccount(balance = 10_000_000L)
        sweep.execute(owner)
        advance(100)
        coVerify(exactly = 2) { transactionOperations.swapUsdc(owner, 10_000_000L) }
        assertEquals(emptyList(), swept)

        // One of the two has landed: a partial rise reports nothing.
        balanceNow = Fiat(10_000_000L, CurrencyCode.USD)
        advance(1_000)
        assertEquals(emptyList(), swept)

        balanceNow = Fiat(20_000_000L, CurrencyCode.USD)
        advance(100)
        assertEquals(listOf(20_000_000L), swept.map { it.usdcMicros })

        // Reported once: the watch is over and nothing more follows.
        advance(5_000)
        assertEquals(listOf(20_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `two credits that land between two looks are reported once, from that one look`() = runWatchTest {
        val swept = collectSwept()
        waitLive = true
        readBalanceLive()
        balanceNow = Fiat.Zero
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        stubUsdcAccount(balance = 10_000_000L)
        sweep.execute(owner)
        advance(100)
        stubUsdcAccount(balance = 1_000_000L)
        sweep.execute(owner)
        advance(100)
        assertEquals(emptyList(), swept)

        // Both landed before the next look, which sees the sum.
        balanceNow = Fiat(11_000_000L, CurrencyCode.USD)
        advance(100)

        assertEquals(listOf(11_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `the first credit of two lands a hair over its USDC and still does not stand in for both`() = runWatchTest {
        val swept = collectSwept()
        waitLive = true
        readBalanceLive()
        balanceNow = Fiat.Zero
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        stubUsdcAccount(balance = 10_000_000L)
        sweep.execute(owner)
        advance(100)
        stubUsdcAccount(balance = 10_000_000L)
        sweep.execute(owner)
        advance(100)

        balanceNow = Fiat(10_010_000L, CurrencyCode.USD)
        advance(1_000)

        assertEquals(emptyList(), swept)
    }

    @Test
    fun `a single credit that lands a little over reports what was swept, not the size of the rise`() = runWatchTest {
        val swept = collectSwept()
        waitLive = true
        readBalanceLive()
        balanceNow = Fiat.Zero
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        stubUsdcAccount(balance = 10_000_000L)
        sweep.execute(owner)
        advance(100)

        balanceNow = Fiat(15_000_000L, CurrencyCode.USD)
        advance(200)

        assertEquals(listOf(10_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `a pre-sweep balance read that throws loses nothing, and the next execute sweeps the USDC`() = runWatchTest {
        val swept = collectSwept()
        waitLive = true
        balanceNow = Fiat.Zero
        var failNext = true
        coEvery { balancePoller.refreshedBalance(any()) } coAnswers {
            balanceReads++
            if (failNext) {
                failNext = false
                throw RuntimeException("offline")
            }
            balanceNow
        }
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advance(100)
        coVerify(exactly = 0) { transactionOperations.swapUsdc(any(), any()) }

        sweep.execute(owner)
        advance(100)
        coVerify(exactly = 1) { transactionOperations.swapUsdc(owner, 1_000_000L) }

        balanceNow = Fiat(1_000_000L, CurrencyCode.USD)
        advance(100)
        assertEquals(listOf(1_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `a second sweep joins the watch that is running, so only one looks at the balance`() = runWatchTest {
        waitLive = true
        readBalanceLive()
        balanceNow = Fiat.Zero
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        stubUsdcAccount(balance = 1_000_000L)
        sweep.execute(owner)
        advance(100)
        stubUsdcAccount(balance = 2_000_000L)
        sweep.execute(owner)
        // Past the second deposit's fast looks, so both are on the slow cadence (50 ms here).
        advance(1_000)

        val before = balanceReads
        advance(1_000)

        // Two watches would look 40 times in that second; one looks 20.
        assertTrue(balanceReads - before in 19..21, "looked ${balanceReads - before} times in a second")
    }

    @Test
    fun `a sweep after the last credit landed starts a fresh watch and still reports`() = runWatchTest {
        val swept = collectSwept()
        waitLive = true
        readBalanceLive()
        balanceNow = Fiat.Zero
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        stubUsdcAccount(balance = 1_000_000L)
        sweep.execute(owner)
        advance(100)
        balanceNow = Fiat(1_000_000L, CurrencyCode.USD)
        advance(100)
        assertEquals(listOf(1_000_000L), swept.map { it.usdcMicros })
        val readsWhenDone = balanceReads
        advance(1_000)
        assertEquals(readsWhenDone, balanceReads) // the watch ended with its last deposit

        stubUsdcAccount(balance = 4_000_000L)
        sweep.execute(owner)
        advance(100)
        balanceNow = Fiat(5_000_000L, CurrencyCode.USD)
        advance(100)

        assertEquals(listOf(1_000_000L, 4_000_000L), swept.map { it.usdcMicros })
    }

    @Test
    fun `a sweep before the wait was armed reports nothing for a credit that shows after it`() = runWatchTest {
        val swept = collectSwept()
        waitLive = false // nobody has copied the address yet
        readBalanceLive()
        balanceNow = Fiat.Zero
        stubUsdcAccount(balance = 1_000_000L)
        coEvery { transactionOperations.swapUsdc(any(), any()) } returns Result.success(Unit)

        sweep.execute(owner)
        advance(1_000) // the fast looks are over and the watch has ended
        val reads = balanceReads

        waitLive = true // the wait is armed after the sweep saw its USDC
        balanceNow = Fiat(1_000_000L, CurrencyCode.USD)
        advance(60_000)

        assertEquals(emptyList(), swept)
        assertEquals(reads, balanceReads)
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
        // The first minute of looks is a second apart; after it the watch goes on, ten seconds apart.
        assertEquals(60.seconds, UsdcDepositSweep.POLL_INTERVAL * UsdcDepositSweep.POLL_MAX_ATTEMPTS)
        assertEquals(10.seconds, UsdcDepositSweep.SLOW_POLL_INTERVAL)
    }
}
