package com.flipcash.shared.payments.withdrawal

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How long a swipe lives: past its screen, and no further than its process and its account. Runs the real
 * executor on a server in memory, so a second send would show up in the server's own lists.
 */
class WithdrawLifetimeTest {
    private val transport = FakeWithdrawalTransport(owner.withdrawalAccount)
    private val store = InMemoryWithdrawalStore()
    private val session = MutableStateFlow(UserManager.State(cluster = owner))
    private val userManager = mockk<UserManager> {
        every { state } returns session
        every { accountCluster } answers { session.value.cluster }
    }
    private val events = mutableListOf<AnalyticsEvent>()
    private val analytics = mockk<FlipcashAnalytics>(relaxed = true) {
        every { track(any<AnalyticsEvent>()) } answers { events += firstArg<AnalyticsEvent>() }
    }

    /** One process: the executor and everything it remembers, and the scope that ends with it. */
    private inner class Process(test: TestScope, attested: Boolean = true) {
        private val scope = CoroutineScope(StandardTestDispatcher(test.testScheduler) + SupervisorJob())
        val submission = WithdrawSubmission(
            WithdrawalExecutor(transport, store, trust = { attested }), analytics, userManager, scope,
        )

        fun kill() = scope.cancel()
    }

    private suspend fun authorize(amount: Long): Result<WithdrawalAuthorization> {
        val authorizer = WithdrawalAuthorizer(transport, store)
        val inputs = authorizer.review(owner, CurrencyCode.USD).getOrThrow()
        return authorizer.authorize(owner, inputs, amount, PublicKey(List(32) { 22 }), PublicKey(List(32) { 21 }))
    }

    private suspend fun WithdrawSubmission.swipe(amount: Long = AMOUNT, at: Long = SWIPE, onAuthorized: (String) -> Unit = {}) =
        withdraw(owner, Fiat(amount, CurrencyCode.USD), at, onAuthorized) { authorize(amount) }

    /** The swipe as its screen starts it: cancelling the result is leaving. */
    private fun TestScope.screen(process: Process, amount: Long = AMOUNT): Deferred<Result<WithdrawalOutcome>> =
        async(SupervisorJob()) { process.submission.swipe(amount) }

    private fun TestScope.money(process: Process): List<UnresolvedWithdrawal?> {
        val shown = mutableListOf<UnresolvedWithdrawal?>()
        backgroundScope.launch { process.submission.unresolved.collect { shown += it } }
        return shown
    }

    private fun holdDollars() {
        transport.serverDollars = 10_000_000
    }

    /** $1 in Dollars and $9 of another currency, so $5 needs a sale first. */
    private fun holdMixed() {
        transport.serverDollars = 1_000_000
        transport.hold(token, 9_000_000)
    }

    private fun signIn(cluster: AccountCluster?) {
        transport.account = cluster?.withdrawalAccount
        session.value = UserManager.State(cluster = cluster)
    }

    @Test
    fun `the end of the visible Money row is seen`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val entries = money(process)
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe().getOrThrow())
        runCurrent()
        process.submission.showingProcessing(assertNotNull(entries.last()).startedAtMillis).use {
            transport.finalize(transport.withdrawals.single().swapId)
            advanceTimeBy(10_001)
            assertTrue(store.results.getValue(owner.withdrawalAccount).single().seen)
        }
        process.kill()
    }

    @Test
    fun `leaving Money during the status read keeps the result unseen`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val entries = money(process)
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe().getOrThrow())
        runCurrent()
        val row = process.submission.showingProcessing(assertNotNull(entries.last()).startedAtMillis)
        transport.onSwapRead = { row.close() }
        transport.fail(transport.withdrawals.single().swapId)
        advanceTimeBy(10_001)
        assertFalse(store.results.getValue(owner.withdrawalAccount).single().seen)
        process.kill()
    }

    @Test
    fun `polling from Dollars without a visible Processing row leaves the outcome unseen`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val entry = money(process)
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe().getOrThrow())
        runCurrent()
        assertNotNull(entry.last())
        transport.finalize(transport.withdrawals.single().swapId)
        advanceTimeBy(10_001)
        assertNull(entry.last())
        val result = store.results.getValue(owner.withdrawalAccount).single()
        assertTrue(result.reported)
        assertFalse(result.seen)
        process.kill()
    }

    @Test
    fun `while v2 is open only Check Status can read the failure and its cause`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val shown = money(process)
        money(process)
        val flow = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        process.submission.pauseEntryPolling(owner, flow)
        var id = ""
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe { id = it }.getOrThrow())
        runCurrent()
        transport.events.clear()
        transport.fail(transport.withdrawals.single().swapId)
        advanceTimeBy(30_001)
        assertNotNull(shown.last())
        assertFalse("swap" in transport.events)
        assertTrue(events.isEmpty())
        val failed = assertIs<WithdrawalOutcome.Failed>(process.submission.checkStatus(owner, id))
        assertNotNull(failed.cause)
        flow.cancel()
        process.kill()
    }

    @Test
    fun `a closing flow resumes entry polling only after the last overlapping flow leaves`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val shown = money(process)
        val flows = List(2) { CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)) }
        flows.forEach { process.submission.pauseEntryPolling(owner, it) }
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe().getOrThrow())
        transport.finalize(transport.withdrawals.single().swapId)
        flows.first().cancel()
        advanceTimeBy(30_001)
        assertNotNull(shown.last())
        flows.last().cancel()
        runCurrent()
        assertNull(shown.last())
        assertEquals(1, events.size)
        process.kill()
    }

    @Test
    fun `signing out drops the old flow pause even before its view model clears`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val shown = money(process)
        process.submission.pauseEntryPolling(owner, backgroundScope)
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe().getOrThrow())
        runCurrent()
        assertNotNull(shown.last())
        signIn(null)
        runCurrent()
        assertNull(shown.last())
        transport.finalize(transport.withdrawals.single().swapId)
        signIn(owner)
        runCurrent()
        assertNull(shown.last())
        assertEquals(1, events.size)
        process.kill()
    }

    @Test
    fun `Money and Dollars share one lookup per interval for the same pending withdrawal`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe().getOrThrow())
        val first = money(process)
        runCurrent()
        val second = money(process)
        runCurrent()
        assertNotNull(first.last())
        assertEquals(first.last(), second.last())
        transport.events.clear()
        advanceTimeBy(10_001)
        assertEquals(1, transport.events.count { it == "swap" })
        process.kill()
    }

    @Test
    fun `leaving during the sale lets the approved send go out once, and Money follows it to its end`() = runTest {
        holdMixed()
        val sale = CompletableDeferred<Unit>()
        transport.onSell = { sale.await() }
        val process = Process(this)
        val shown = money(process)
        val screen = screen(process)
        runCurrent()
        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)

        screen.cancel()
        runCurrent()
        assertEquals(AMOUNT, shown.last()?.amount?.quarks)
        assertEquals(SWIPE, shown.last()?.startedAtMillis)

        sale.complete(Unit)
        runCurrent()
        assertEquals(1, transport.sells.size)
        assertEquals(AMOUNT, transport.withdrawals.single().grossUsdMicros)
        assertNull(shown.last())
        assertEquals(1, events.size)
        // Its row is what Money showed, so nothing is left to bring back.
        assertIs<WithdrawalOutcome.Idle>(process.submission.reconcile(owner))
        advanceTimeBy(60_000)
        assertEquals(1, transport.withdrawals.size)
        assertEquals(1, events.size)
    }

    @Test
    fun `leaving before the authorization returns still sends it once`() = runTest {
        holdDollars()
        val authorizing = CompletableDeferred<Unit>()
        val process = Process(this)
        val shown = money(process)
        val screen = async(SupervisorJob()) {
            process.submission.withdraw(owner, Fiat(AMOUNT, CurrencyCode.USD), SWIPE) {
                authorizing.await()
                authorize(AMOUNT)
            }
        }
        runCurrent()
        screen.cancel()
        runCurrent()
        assertNotNull(shown.last())
        assertTrue(process.submission.blocks(owner))
        var authorizedAgain = false
        val again = async {
            process.submission.withdraw(owner, Fiat(AMOUNT, CurrencyCode.USD), SWIPE + 1) {
                authorizedAgain = true
                authorize(AMOUNT)
            }
        }
        runCurrent()
        assertFalse(authorizedAgain)
        assertIs<WithdrawalError.EarlierUnresolved>(again.await().exceptionOrNull())

        authorizing.complete(Unit)
        runCurrent()
        assertEquals(1, transport.withdrawals.size)
        assertEquals(1, events.size)
        assertNull(shown.last())
        assertFalse(process.submission.blocks(owner))
    }

    @Test
    fun `a failed authorization sends nothing and leaves nothing processing`() = runTest {
        holdDollars()
        val process = Process(this)
        val shown = money(process)
        val refused = process.submission.withdraw(owner, Fiat(AMOUNT, CurrencyCode.USD), SWIPE) {
            Result.failure(WithdrawalError.FeeUnavailable())
        }
        runCurrent()
        assertIs<WithdrawalError.FeeUnavailable>(refused.exceptionOrNull())
        assertNull(shown.last())
        assertIs<WithdrawalOutcome.Sent>(process.submission.swipe().getOrThrow())
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `another account signing in during the sale stops the send, for both accounts`() = runTest {
        holdMixed()
        val sale = CompletableDeferred<Unit>()
        transport.onSell = { sale.await() }
        val process = Process(this)
        val shown = money(process)
        val screen = screen(process)
        runCurrent()

        signIn(other)
        runCurrent()
        val outcome = assertIs<WithdrawalOutcome.Pending>(screen.await().getOrThrow())
        assertIs<WithdrawalError.AccountChanged>(outcome.cause)
        assertNull(shown.last())
        sale.complete(Unit)
        advanceTimeBy(60_000)
        assertEquals(emptyList(), transport.withdrawals)
        assertFalse(process.submission.blocks(other))

        // Back on the first account it is still Processing there, and coming back doesn't send either.
        signIn(owner)
        advanceTimeBy(60_000)
        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)
    }

    @Test
    fun `logging out before the authorization returns sends nothing`() = runTest {
        holdDollars()
        val authorizing = CompletableDeferred<Unit>()
        val process = Process(this)
        val screen = async(SupervisorJob()) {
            process.submission.withdraw(owner, Fiat(AMOUNT, CurrencyCode.USD), SWIPE) {
                authorizing.await()
                authorize(AMOUNT)
            }
        }
        runCurrent()
        screen.cancel()
        signIn(null)
        runCurrent()
        // The same account coming straight back doesn't revive it.
        signIn(owner)
        authorizing.complete(Unit)
        advanceTimeBy(60_000)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(emptyList(), events)
        assertFalse(process.submission.blocks(owner))
    }

    @Test
    fun `a second swipe while one is unresolved authorizes nothing and sends nothing`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val sending = CompletableDeferred<Unit>()
        transport.onWithdraw = { sending.await() }
        val screen = screen(process)
        runCurrent()

        var authorized = 0
        suspend fun again() = process.submission.withdraw(owner, Fiat(AMOUNT, CurrencyCode.USD), SWIPE + 1) {
            authorized++
            authorize(AMOUNT)
        }
        assertIs<WithdrawalError.EarlierUnresolved>(again().exceptionOrNull())

        // The same once the first swipe has returned without an end.
        sending.complete(Unit)
        assertIs<WithdrawalOutcome.Pending>(screen.await().getOrThrow())
        assertTrue(process.submission.blocks(owner))
        assertIs<WithdrawalError.EarlierUnresolved>(again().exceptionOrNull())
        assertEquals(0, authorized)
        assertEquals(1, transport.withdrawals.size)

        transport.finalize(transport.withdrawals.single().swapId)
        assertIs<WithdrawalOutcome.Sent>(again().getOrThrow())
        assertEquals(1, authorized)
        assertEquals(2, transport.withdrawals.size)
    }

    @Test
    fun `Money looks up an unresolved withdrawal until it ends, and reports the end once`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val process = Process(this)
        val shown = money(process)
        var id: String? = null
        assertIs<WithdrawalOutcome.Pending>(process.submission.swipe { id = it }.getOrThrow())
        advanceTimeBy(25_000)
        // One row from the start, with no gap when the swipe itself returns.
        assertEquals<List<Long?>>(listOf(AMOUNT), shown.map { it?.amount?.quarks })
        assertEquals(emptyList(), events)

        transport.finalize(transport.withdrawals.single().swapId)
        advanceTimeBy(10_001)
        assertNull(shown.last())
        // A Check Status answer that lands after that shows the end without reporting it again.
        assertIs<WithdrawalOutcome.Sent>(process.submission.checkStatus(owner, assertNotNull(id)))
        assertEquals(1, events.size)
        assertEquals(1, transport.withdrawals.size)
    }

    @Test
    fun `a new process shows a sale the old one left, and never sends what was to follow it`() = runTest {
        holdMixed()
        transport.sellScripts += Submit.Accept(Await.Hang)
        transport.onAwait = { CompletableDeferred<Unit>().await() }
        val first = Process(this)
        screen(first)
        runCurrent()
        first.kill()
        transport.onAwait = {}
        transport.events.clear()

        val second = Process(this)
        val shown = money(second)
        advanceTimeBy(25_000)
        assertEquals(AMOUNT, shown.last()?.amount?.quarks)

        transport.finalize(transport.sells.single().swapId)
        advanceTimeBy(60_000)
        assertNull(shown.last())
        assertEquals(1, transport.sells.size)
        assertEquals(emptyList(), transport.withdrawals)
        assertEquals(emptyList(), transport.events.filter { it == "sell" || it == "withdraw" || it == "fund" })
        assertEquals(1, events.size)
    }

    @Test
    fun `a new process blocks a second withdrawal until the kept send ends`() = runTest {
        holdDollars()
        transport.withdrawScripts += Submit.Accept(Await.Hang)
        val first = Process(this)
        assertIs<WithdrawalOutcome.Pending>(first.submission.swipe().getOrThrow())
        first.kill()

        val second = Process(this)
        val shown = money(second)
        runCurrent()
        assertEquals(AMOUNT, shown.last()?.amount?.quarks)
        assertTrue(second.submission.blocks(owner))
        assertIs<WithdrawalError.EarlierUnresolved>(second.submission.swipe(at = SWIPE + 1).exceptionOrNull())

        transport.finalize(transport.withdrawals.single().swapId)
        advanceTimeBy(10_001)
        assertNull(shown.last())
        assertFalse(second.submission.blocks(owner))
        assertEquals(1, transport.withdrawals.size)
        assertEquals(1, events.size)
    }

    @Test
    fun `a record that can't be read blocks a new withdrawal`() = runTest {
        holdDollars()
        store.unreadable = IllegalStateException("scripted")
        val process = Process(this)
        val shown = money(process)
        runCurrent()
        assertNotNull(shown.last())
        assertNull(shown.last()?.amount)
        assertTrue(process.submission.blocks(owner))
        assertIs<WithdrawalError.EarlierUnresolved>(process.submission.swipe().exceptionOrNull())
        assertEquals(emptyList(), transport.withdrawals)
    }

    @Test
    fun `with conversions paused Dollars still go and a mixed amount moves nothing`() = runTest {
        holdMixed()
        val process = Process(this, attested = false)
        assertIs<WithdrawalOutcome.Failed>(process.submission.swipe().getOrThrow())
        assertEquals(emptyList(), transport.sells)
        assertEquals(emptyList(), transport.withdrawals)
        assertFalse(process.submission.blocks(owner))

        val dollars = screen(process, amount = 900_000)
        runCurrent()
        assertIs<WithdrawalOutcome.Sent>(dollars.await().getOrThrow())
        assertEquals(emptyList(), transport.sells)
        assertEquals(900_000, transport.withdrawals.single().grossUsdMicros)
    }

    private companion object {
        const val SWIPE = 1_000L
        const val AMOUNT = 5_000_000L
        val token = Mint(List(32) { 7 })
        val owner = cluster(1)
        val other = cluster(2)

        fun cluster(byte: Byte) = mockk<AccountCluster>(relaxed = true) {
            val key = PublicKey(List(32) { byte })
            every { authorityPublicKey } returns key
        }
    }
}
