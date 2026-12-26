package com.flipcash.shared.payments.withdrawal

import com.codeinc.opencode.gen.common.v1.Model
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapRequest
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapResponse
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentRequest
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentResponse
import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Await
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.FakeSwap
import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.opencode.repositories.TransactionRepository
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.vendor.Base58
import com.google.protobuf.ByteString
import io.grpc.Status
import io.grpc.StatusException
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * A swap is created on one stream and paid for on a second. This is what happens to the second when the session
 * that swiped ends while the first is unanswered. Everything from the swipe to [TransactionApi] is the shipped
 * code, so what counts as paid is a signed funding intent that reached the server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawSessionFundingTest {
    private val fake = FakeWithdrawalTransport(owner.withdrawalAccount)
    private val server = SwapServer(fake)
    private val store = InMemoryWithdrawalStore()
    private val session = MutableStateFlow(UserManager.State(cluster = owner))
    private val userManager = mockk<UserManager> { every { state } returns session }
    private val events = mutableListOf<AnalyticsEvent>()
    private val analytics = mockk<FlipcashAnalytics>(relaxed = true) {
        every { track(any<AnalyticsEvent>()) } answers { events += firstArg<AnalyticsEvent>() }
    }
    private var accountRefreshes = 0

    /**
     * One process. Its network runs ahead of everything else in it, as another thread can: a request is out
     * as soon as it is asked for, and only what reaches the server is held. With [polls], it waits for a swap to
     * settle as the app does, looking at it on the server every second.
     */
    private inner class Process(test: TestScope, polls: Boolean = false) {
        private val network = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler) + SupervisorJob())
        val requests = Requests(transactionController(server.api, network) { accountRefreshes++ })
        val transport = SignedWithdrawalTransport(
            fake = fake,
            owner = owner,
            network = requests,
            session = { session.value.cluster },
            resolving = network,
            polls = polls,
        )
        private val authorizer = WithdrawalAuthorizer(transport, store)
        val submission = WithdrawSubmission(
            WithdrawalExecutor(transport, store, trust = { true }),
            analytics,
            userManager,
            CoroutineScope(StandardTestDispatcher(test.testScheduler) + SupervisorJob()),
        )

        suspend fun review(): WithdrawalFundingInputs = authorizer.review(owner, CurrencyCode.USD).getOrThrow()

        /** A swipe on [reviewed], or on a review made as it is authorized. */
        suspend fun swipe(
            reviewed: WithdrawalFundingInputs? = null,
            by: AccountCluster = owner,
            at: Long = SWIPE,
            afterAuthorize: () -> Unit = {},
            onAuthorized: (String) -> Unit = {},
        ): Result<WithdrawalOutcome> =
            submission.withdraw(by, Fiat(AMOUNT, CurrencyCode.USD), at, onAuthorized) {
                val inputs = reviewed ?: review()
                authorizer.authorize(by, inputs, AMOUNT, PublicKey(List(32) { 22 }), PublicKey(List(32) { 21 }))
                    .also { afterAuthorize() }
            }
    }

    private fun TestScope.screen(process: Process): Deferred<Result<WithdrawalOutcome>> =
        async(SupervisorJob()) { process.swipe() }

    /** What the swipe pays for first. */
    private enum class Swipe {
        Dollars {
            override fun hold(fake: FakeWithdrawalTransport) {
                fake.serverDollars = 10_000_000
            }
        },

        /** $1 in Dollars and $9 of another currency, so $5 needs a sale first. */
        Sale {
            override fun hold(fake: FakeWithdrawalTransport) {
                fake.serverDollars = 1_000_000
                fake.hold(token, 9_000_000)
            }
        }, ;

        abstract fun hold(fake: FakeWithdrawalTransport)
    }

    /** How the session ends. */
    private enum class End { Logout, Switch, SignBackIn }

    /** Ends the session as [UserManager] does. Nothing watching it has run by the time this returns. */
    private fun end(how: End) {
        session.value = UserManager.State(cluster = null)
        when (how) {
            End.Logout -> Unit
            End.Switch -> session.value = UserManager.State(cluster = other)
            End.SignBackIn -> {
                val again = cluster(1)
                session.value = UserManager.State(cluster = again)
                assertNotSame(owner, session.value.cluster)
                assertEquals(owner, session.value.cluster)
            }
        }
    }

    /** All a process has asked of the server and the wallet. A session that has ended adds nothing to it. */
    private data class Traffic(
        val created: List<SwapServer.Created>,
        val opened: List<List<Byte>>,
        val paid: List<List<Byte>>,
        val looks: List<SwapId>,
        val walletReloads: Int,
        val accountRefreshes: Int,
        val reads: List<String>,
    )

    private fun traffic(process: Process) = Traffic(
        created = server.created.toList(),
        opened = server.opened.toList(),
        paid = server.paid.toList(),
        looks = server.looks.toList(),
        walletReloads = process.transport.reads.count { it == SignedWithdrawalTransport.WALLET_RELOAD },
        accountRefreshes = accountRefreshes,
        reads = process.transport.reads.toList(),
    )

    /**
     * [end]s the session [process] swiped in, and returns what it had asked for. Until now it could pay for the
     * swap it created, unless that is a sale the record has moved on from.
     */
    private fun end(how: End, process: Process): Traffic {
        val inFlight = store.attempts[owner.withdrawalAccount]?.inFlight?.swapId
        val created = server.created.single().id
        assertEquals(listOf(created == inFlight), process.requests.mayFund.map { it() }.distinct(), "the session may pay")
        return traffic(process).also { end(how) }
    }

    /** The swipe asks for nothing after [before], pays for nothing, and says only that the account changed. */
    private suspend fun TestScope.assertStopped(
        process: Process,
        screen: Deferred<Result<WithdrawalOutcome>>,
        before: Traffic,
        during: String = "",
    ) {
        runCurrent()
        assertEquals(before, traffic(process), "asked for after the session ended $during")
        val stopped = assertIs<WithdrawalOutcome.Pending>(screen.await().getOrThrow()).cause
        assertIs<WithdrawalError.AccountChanged>(stopped, "stopped $during by $stopped")
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(before, traffic(process), "asked for later, after the session ended $during")
        assertEquals(listOf(false), process.requests.mayFund.map { it() }.distinct(), "the ended session may pay")
        assertEquals(emptyList(), events)
    }

    /** The one swap the swipe created is still the one kept, unpaid, and nothing was reported about it. */
    private fun assertUnpaid(created: SwapServer.Created) {
        assertEquals(listOf(created), server.created)
        assertEquals(emptyList(), server.paid)
        assertEquals(SwapState.CREATED, fake.swaps.getValue(created.id).view.state)
        assertKept(created)
        assertEquals(emptyList(), events)
        assertEquals(0, accountRefreshes)
    }

    private fun assertKept(created: SwapServer.Created) {
        val attempt = assertNotNull(store.attempts[owner.withdrawalAccount])
        val ids = attempt.withdrawal?.let { it.swapId to it.fundingIntentId }
            ?: attempt.sells.single().let { it.swapId to it.fundingIntentId }
        assertEquals(created.id to created.fundingIntentId, ids)
    }

    /** Signs [owner]'s account in again and looks, in the same process and in a new one. */
    private suspend fun TestScope.assertReopeningOnlyReads(process: Process, created: SwapServer.Created) {
        session.value = UserManager.State(cluster = null)
        runCurrent()
        val again = cluster(1)
        session.value = UserManager.State(cluster = again)
        runCurrent()
        val authorization = store.attempts.getValue(owner.withdrawalAccount).authorization.id
        for (opened in listOf(process, Process(this))) {
            assertIs<WithdrawalOutcome.Pending>(opened.submission.reconcile(again))
            assertIs<WithdrawalOutcome.Pending>(opened.submission.checkStatus(again, authorization))
            assertEquals(true, opened.submission.blocks(again))
            advanceTimeBy(60_000)
            runCurrent()
        }
        assertEquals(emptyList(), server.opened)
        assertUnpaid(created)
    }

    /** Swipes, and returns once the server has created the swap and is holding its reply. */
    private fun TestScope.swipeUntilCreated(swipe: Swipe): Triple<Process, Deferred<Result<WithdrawalOutcome>>, CompletableDeferred<Unit>> {
        swipe.hold(fake)
        val reply = CompletableDeferred<Unit>()
        server.beforeCreatedReply = { reply.await() }
        val process = Process(this)
        val screen = screen(process)
        runCurrent()
        assertEquals(1, server.created.size)
        assertEquals(emptyList(), server.opened)
        return Triple(process, screen, reply)
    }

    /** The session has ended and everything watching it knows before the server's reply arrives. */
    private fun replyAfter(swipe: Swipe, how: End) = runTest {
        val (process, screen, reply) = swipeUntilCreated(swipe)
        val before = end(how, process)
        runCurrent()
        reply.complete(Unit)

        assertPendingWithoutFunding(process, screen, before)
    }

    /** The reply is in, and the session ends before the swipe has been resumed with it. */
    private fun replyBefore(swipe: Swipe, how: End) = runTest {
        val (process, screen, reply) = swipeUntilCreated(swipe)
        reply.complete(Unit)
        val before = end(how, process)

        assertPendingWithoutFunding(process, screen, before)
    }

    private suspend fun TestScope.assertPendingWithoutFunding(
        process: Process,
        screen: Deferred<Result<WithdrawalOutcome>>,
        before: Traffic,
        during: String = "",
    ) {
        assertStopped(process, screen, before, during)
        assertEquals(emptyList(), server.opened, "funding intents opened")
        assertUnpaid(server.created.single())
        assertReopeningOnlyReads(process, server.created.single())
    }

    /** The funding intent is open, and the session ends before the server has asked for its signatures. */
    private fun beforeSignatures(swipe: Swipe, how: End, replyLost: Boolean = false) = runTest {
        swipe.hold(fake)
        if (replyLost) loseCreatedReply()
        val parameters = CompletableDeferred<Unit>()
        server.beforeParameters = { parameters.await() }
        val process = Process(this)
        val screen = screen(process)
        runCurrent()
        val created = server.created.single()
        assertEquals(listOf(created.fundingIntentId), server.opened)

        val before = end(how, process)
        parameters.complete(Unit)
        assertStopped(process, screen, before)
        // The other two endings are seen and the request is dropped. This one isn't, so the request is refused.
        if (how == End.SignBackIn) {
            assertIs<SubmitIntentError.Withheld>(process.requests.answers.last().exceptionOrNull())
        }
        assertUnpaid(created)
        server.opened.clear()
        assertReopeningOnlyReads(process, created)
    }

    @Test fun `Dollars - logout seen before the reply`() = replyAfter(Swipe.Dollars, End.Logout)
    @Test fun `Dollars - switch seen before the reply`() = replyAfter(Swipe.Dollars, End.Switch)
    @Test fun `Dollars - signing back in before the reply`() = replyAfter(Swipe.Dollars, End.SignBackIn)
    @Test fun `sale - logout seen before the reply`() = replyAfter(Swipe.Sale, End.Logout)
    @Test fun `sale - switch seen before the reply`() = replyAfter(Swipe.Sale, End.Switch)
    @Test fun `sale - signing back in before the reply`() = replyAfter(Swipe.Sale, End.SignBackIn)

    @Test fun `Dollars - logout as the reply lands`() = replyBefore(Swipe.Dollars, End.Logout)
    @Test fun `Dollars - switch as the reply lands`() = replyBefore(Swipe.Dollars, End.Switch)
    @Test fun `Dollars - signing back in as the reply lands`() = replyBefore(Swipe.Dollars, End.SignBackIn)
    @Test fun `sale - logout as the reply lands`() = replyBefore(Swipe.Sale, End.Logout)
    @Test fun `sale - switch as the reply lands`() = replyBefore(Swipe.Sale, End.Switch)
    @Test fun `sale - signing back in as the reply lands`() = replyBefore(Swipe.Sale, End.SignBackIn)

    /** The swipe never hears that its swap was created, so it looks the swap up and funds what it finds. */
    private fun loseCreatedReply() {
        server.beforeCreatedReply = { throw StatusException(Status.UNAVAILABLE) }
    }

    private fun paysAfterLostReply(swipe: Swipe) = runTest {
        swipe.hold(fake)
        loseCreatedReply()
        screen(Process(this))
        runCurrent()
        val created = server.created.first()
        assertEquals(1, server.opened.count { it == created.fundingIntentId })
        assertEquals(1, server.paid.count { it == created.fundingIntentId })
    }

    @Test fun `Dollars - a swap found after its reply was lost is paid once`() = paysAfterLostReply(Swipe.Dollars)
    @Test fun `sale - a swap found after its reply was lost is paid once`() = paysAfterLostReply(Swipe.Sale)
    @Test fun `Dollars - signing back in before a found swap's signatures`() =
        beforeSignatures(Swipe.Dollars, End.SignBackIn, replyLost = true)
    @Test fun `sale - signing back in before a found swap's signatures`() =
        beforeSignatures(Swipe.Sale, End.SignBackIn, replyLost = true)
    @Test fun `Dollars - switch before a found swap's signatures`() =
        beforeSignatures(Swipe.Dollars, End.Switch, replyLost = true)
    @Test fun `sale - switch before a found swap's signatures`() =
        beforeSignatures(Swipe.Sale, End.Switch, replyLost = true)
    @Test fun `Dollars - logout before a found swap's signatures`() =
        beforeSignatures(Swipe.Dollars, End.Logout, replyLost = true)
    @Test fun `sale - logout before a found swap's signatures`() =
        beforeSignatures(Swipe.Sale, End.Logout, replyLost = true)

    @Test fun `Dollars - logout before the signatures`() = beforeSignatures(Swipe.Dollars, End.Logout)
    @Test fun `Dollars - switch before the signatures`() = beforeSignatures(Swipe.Dollars, End.Switch)
    @Test fun `Dollars - signing back in before the signatures`() = beforeSignatures(Swipe.Dollars, End.SignBackIn)
    @Test fun `sale - logout before the signatures`() = beforeSignatures(Swipe.Sale, End.Logout)
    @Test fun `sale - switch before the signatures`() = beforeSignatures(Swipe.Sale, End.Switch)
    @Test fun `sale - signing back in before the signatures`() = beforeSignatures(Swipe.Sale, End.SignBackIn)

    /** The sale was paid for while the session lasted. Its Dollars must not be sent by the next one. */
    private fun afterPaidSale(how: End) = runTest {
        Swipe.Sale.hold(fake)
        val settling = CompletableDeferred<Unit>()
        fake.onAwait = { settling.await() }
        val process = Process(this)
        val screen = screen(process)
        runCurrent()
        val sale = server.created.single()
        assertEquals(listOf(sale.fundingIntentId), server.paid)

        val before = end(how, process)
        settling.complete(Unit)
        assertStopped(process, screen, before)
        assertKept(sale)
        assertReopeningSendsNothing(process, sale)
    }

    /** Signs [owner]'s account in again with [sale] paid for, which may have settled by now, and looks. */
    private suspend fun TestScope.assertReopeningSendsNothing(process: Process, sale: SwapServer.Created) {
        session.value = UserManager.State(cluster = null)
        runCurrent()
        val again = cluster(1)
        session.value = UserManager.State(cluster = again)
        runCurrent()
        for (opened in listOf(process, Process(this))) {
            opened.submission.reconcile(again)
            advanceTimeBy(60_000)
            runCurrent()
        }
        assertEquals(listOf(sale), server.created)
        assertEquals(listOf(sale.fundingIntentId), server.opened)
        assertEquals(listOf(sale.fundingIntentId), server.paid)
    }

    @Test fun `logout after the sale is paid sends nothing`() = afterPaidSale(End.Logout)
    @Test fun `switch after the sale is paid sends nothing`() = afterPaidSale(End.Switch)
    @Test fun `signing back in after the sale is paid sends nothing`() = afterPaidSale(End.SignBackIn)

    /** Money's row can still hold the cluster of the last session, since the new one is equal to it. */
    @Test fun `a lookup with the same account's previous cluster still finds what was sent`() = runTest {
        Swipe.Dollars.hold(fake)
        val settling = CompletableDeferred<Unit>()
        fake.onAwait = { settling.await() }
        val process = Process(this)
        val screen = screen(process)
        runCurrent()
        val before = end(End.SignBackIn, process)
        settling.complete(Unit)
        assertStopped(process, screen, before)

        assertIs<WithdrawalOutcome.Sent>(process.submission.reconcile(owner))
        assertEquals(1, server.created.size)
        assertEquals(server.created.map { it.fundingIntentId }, server.paid)
    }

    /** When a swipe has a swap on the server, money still to move, and reads to make before it moves any. */
    private enum class Gap(val isOpen: (SwapServer) -> Boolean) {
        /** Its swap was created, the reply was lost, and nothing has paid for it. */
        Created({ it.created.size == 1 && it.opened.isEmpty() }),

        /** Its sale is paid for, and the send isn't created. */
        SalePaid({ it.paid.size == 1 && it.created.size == 1 }),
    }

    /** What the active session reads in [gap], on its way to paying. */
    private fun readsIn(gap: Gap, swipe: Swipe): List<String> {
        val reads = mutableListOf<String>()
        runTest {
            swipe.hold(fake)
            if (gap == Gap.Created) loseCreatedReply()
            val process = Process(this)
            process.transport.onRead = { if (gap.isOpen(server)) reads += it }
            screen(process)
            runCurrent()
            assertEquals(server.created.first().fundingIntentId, server.paid.first())
        }
        return reads
    }

    /** The session ends while the read at [index] in [gap] is unanswered, and nothing has seen it end. */
    private fun endsDuring(read: String, index: Int, gap: Gap, swipe: Swipe, how: End) = runTest {
        swipe.hold(fake)
        if (gap == Gap.Created) loseCreatedReply()
        val answer = CompletableDeferred<Unit>()
        var reads = 0
        val process = Process(this)
        process.transport.onRead = { if (gap.isOpen(server) && reads++ == index) answer.await() }
        val screen = screen(process)
        runCurrent()
        assertEquals(read, process.transport.reads.last())
        val created = server.created.single()

        val before = end(how, process)
        answer.complete(Unit)
        val during = "during read $index of $gap, $read"
        if (gap == Gap.Created) {
            assertPendingWithoutFunding(process, screen, before, during)
        } else {
            assertStopped(process, screen, before, during)
            assertKept(created)
            assertReopeningSendsNothing(process, created)
        }
    }

    private fun endsDuringEveryRead(gap: Gap, swipe: Swipe, how: End) {
        val reads = WithdrawSessionFundingTest().readsIn(gap, swipe)
        assertTrue(SignedWithdrawalTransport.WALLET_RELOAD in reads, "$reads")
        reads.forEachIndexed { index, read -> WithdrawSessionFundingTest().endsDuring(read, index, gap, swipe, how) }
    }

    @Test fun `Dollars - logout during any read of a found swap`() =
        endsDuringEveryRead(Gap.Created, Swipe.Dollars, End.Logout)
    @Test fun `Dollars - switch during any read of a found swap`() =
        endsDuringEveryRead(Gap.Created, Swipe.Dollars, End.Switch)
    @Test fun `Dollars - signing back in during any read of a found swap`() =
        endsDuringEveryRead(Gap.Created, Swipe.Dollars, End.SignBackIn)
    @Test fun `sale - logout during any read of a found swap`() =
        endsDuringEveryRead(Gap.Created, Swipe.Sale, End.Logout)
    @Test fun `sale - switch during any read of a found swap`() =
        endsDuringEveryRead(Gap.Created, Swipe.Sale, End.Switch)
    @Test fun `sale - signing back in during any read of a found swap`() =
        endsDuringEveryRead(Gap.Created, Swipe.Sale, End.SignBackIn)
    @Test fun `logout during any read before the send`() = endsDuringEveryRead(Gap.SalePaid, Swipe.Sale, End.Logout)
    @Test fun `switch during any read before the send`() = endsDuringEveryRead(Gap.SalePaid, Swipe.Sale, End.Switch)
    @Test fun `signing back in during any read before the send`() =
        endsDuringEveryRead(Gap.SalePaid, Swipe.Sale, End.SignBackIn)

    private fun paysOnce(swipe: Swipe, leave: Boolean) = runTest {
        val (_, screen, reply) = swipeUntilCreated(swipe)
        if (leave) screen.cancel()
        runCurrent()
        reply.complete(Unit)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        val swaps = if (swipe == Swipe.Sale) 2 else 1
        assertEquals(swaps, server.created.size)
        assertEquals(server.created.map { it.fundingIntentId }, server.opened)
        assertEquals(server.created.map { it.fundingIntentId }, server.paid)
        if (!leave) assertIs<WithdrawalOutcome.Sent>(screen.await().getOrThrow())
        assertEquals(1, events.size)
        assertEquals(swaps, accountRefreshes)
    }

    @Test fun `Dollars - the active session pays once`() = paysOnce(Swipe.Dollars, leave = false)
    @Test fun `sale - the active session pays once`() = paysOnce(Swipe.Sale, leave = false)
    @Test fun `Dollars - leaving the screen still pays once`() = paysOnce(Swipe.Dollars, leave = true)
    @Test fun `sale - leaving the screen still pays once`() = paysOnce(Swipe.Sale, leave = true)

    // region Another withdrawal to the same owner is pending

    /**
     * Another withdrawal to this one's destination is pending, so the swipe pays nothing. Once it clears,
     * reopening the screen, reconciling and a restarted process still pay nothing: only the next swipe does,
     * once.
     */
    private fun foreignWithdrawal(state: SwapState) = SwapView(
        id = SwapId(List(32) { 3 }),
        state = state,
        withdrawalTo = PublicKey(List(32) { 21 }),
        from = Mint.usdf,
        to = Mint.usdc,
        swapQuarks = 4_500_000L,
        feeQuarks = 500_000L,
    )

    private fun pendingBlocksTheSwipe(listed: SwapState) = runTest {
        Swipe.Dollars.hold(fake)
        fake.foreignPending += foreignWithdrawal(listed)
        val process = Process(this)

        var blockedAuthorization: String? = null
        val blocked = async { process.swipe(at = SWIPE, onAuthorized = { blockedAuthorization = it }) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        val authorization = assertNotNull(blockedAuthorization, "the swipe was authorized")
        val failed = assertIs<WithdrawalOutcome.Failed>(blocked.await().getOrThrow())
        assertEquals(authorization, failed.authorizationId)
        assertEquals(WithdrawalFailure.PreSend, failed.failure)
        assertIs<WithdrawalError.OtherWithdrawalPending>(failed.cause)
        assertEquals(WithdrawalScreen.NothingSent, failed.screen)
        assertEquals(0, failed.completedSells)
        assertEquals(SWIPE, failed.startedAtMillis)
        assertEquals(emptyList(), server.created)
        assertEquals(emptyList(), server.opened)
        assertEquals(emptyList(), server.paid)
        assertEquals(emptyList(), server.looks)
        assertEquals(emptyMap(), fake.swaps)
        assertTrue(fake.pendingReaders.isNotEmpty(), "the list was read")
        assertEquals(listOf(owner.withdrawalAccount), fake.pendingReaders.distinct())

        fake.foreignPending.clear()
        for (opened in listOf(process, Process(this))) {
            // A kept result is replayed without its cause, and with the same screen.
            val replayed = assertIs<WithdrawalOutcome.Failed>(opened.submission.reconcile(owner))
            assertEquals(authorization, replayed.authorizationId)
            assertEquals(WithdrawalScreen.NothingSent, replayed.screen)
            advanceTimeBy(60_000)
            runCurrent()
        }
        assertEquals(emptyList(), server.created)
        assertEquals(emptyList(), server.opened)
        assertEquals(emptyList(), server.paid)

        var freshAuthorization: String? = null
        val fresh = async { process.swipe(at = SWIPE + 1, onAuthorized = { freshAuthorization = it }) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        val sent = assertIs<WithdrawalOutcome.Sent>(fresh.await().getOrThrow())
        assertEquals(freshAuthorization, sent.receipt.authorizationId)
        assertNotEquals(authorization, freshAuthorization)
        assertEquals(1, server.created.size)
        assertEquals(server.created.map { it.fundingIntentId }, server.opened)
        assertEquals(server.created.map { it.fundingIntentId }, server.paid)
    }

    @Test fun `a funded withdrawal to the same owner blocks the swipe, and only a fresh swipe pays once after it clears`() =
        pendingBlocksTheSwipe(SwapState.FUNDED)

    /** A listed CREATED one is as much a withdrawal in flight as a FUNDED one: the server has accepted it. */
    @Test fun `a created withdrawal to the same owner blocks the swipe, and only a fresh swipe pays once after it clears`() =
        pendingBlocksTheSwipe(SwapState.CREATED)

    /**
     * The block holds for a sale-first swipe too: nothing is sold or sent while another withdrawal to the owner
     * is listed, so the screen is NothingSent, not a partial conversion.
     */
    @Test fun `a pending withdrawal blocks a swipe that needs a sale first, before anything is sold`() = runTest {
        Swipe.Sale.hold(fake)
        fake.foreignPending += foreignWithdrawal(SwapState.CREATED)
        val process = Process(this)

        val blocked = async { process.swipe(at = SWIPE) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        val failed = assertIs<WithdrawalOutcome.Failed>(blocked.await().getOrThrow())
        assertEquals(WithdrawalFailure.PreSend, failed.failure)
        assertIs<WithdrawalError.OtherWithdrawalPending>(failed.cause)
        assertEquals(WithdrawalScreen.NothingSent, failed.screen)
        assertEquals(0, failed.completedSells)
        assertEquals(emptyList(), server.created)
        assertEquals(emptyList(), server.opened)
        assertEquals(emptyList(), server.paid)
    }

    /**
     * What a CREATED send of this account's own does once another withdrawal to the owner is listed after the
     * server accepted it, through the entry points the app has: [WithdrawSubmission.withdraw], `checkStatus` and
     * `reconcile`, with a new authorization for each swipe and a new [Process] for a relaunch.
     *
     * The send is created and not funded, so it is kept and the swipe is Pending with
     * [WithdrawalError.OtherWithdrawalPending]. The block is the swipe's own: clearing the other listing does not
     * fund it. Funding a recorded send takes the same authorization submitted again, which no entry point does:
     * a later swipe is refused as [WithdrawalError.EarlierUnresolved] before it is authorized, and status and
     * reconcile only read. So the hold ends when the server settles the swap, which it does by timing out or
     * cancelling a swap that was never funded; only then does a fresh swipe pay, once.
     */
    @Test fun `a created send held by a pending withdrawal stays held after it clears, until the swap ends`() = runTest {
        Swipe.Dollars.hold(fake)
        // The other withdrawal is listed once the server has accepted this one, so the check before the send passed.
        // The reply is lost, so the swipe finds its own swap CREATED and goes to fund it, which checks again.
        var firstReply = true
        server.beforeCreatedReply = {
            if (firstReply) {
                firstReply = false
                fake.foreignPending += foreignWithdrawal(SwapState.CREATED)
                throw StatusException(Status.UNAVAILABLE)
            }
        }
        val process = Process(this)

        var firstAuthorization: String? = null
        val held = async { process.swipe(at = SWIPE, onAuthorized = { firstAuthorization = it }) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        val authorization = assertNotNull(firstAuthorization, "the swipe was authorized")
        val pending = assertIs<WithdrawalOutcome.Pending>(held.await().getOrThrow())
        assertIs<WithdrawalError.OtherWithdrawalPending>(pending.cause)
        assertEquals(SWIPE, pending.startedAtMillis)
        val created = server.created.single()
        assertEquals(emptyList(), server.opened)
        assertEquals(emptyList(), server.paid)
        assertEquals(SwapState.CREATED, fake.swaps.getValue(created.id).view.state)
        assertKept(created)

        // The other withdrawal clears. Nothing has any reason to fund this one now, and nothing does.
        fake.foreignPending.clear()
        suspend fun assertStillHeld(opened: Process) {
            assertIs<WithdrawalOutcome.Pending>(opened.submission.reconcile(owner))
            assertIs<WithdrawalOutcome.Pending>(opened.submission.checkStatus(owner, authorization))
            assertEquals(true, opened.submission.blocks(owner))
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(listOf(created), server.created)
            assertEquals(emptyList(), server.opened)
            assertEquals(emptyList(), server.paid)
            assertEquals(SwapState.CREATED, fake.swaps.getValue(created.id).view.state)
            assertKept(created)
        }
        assertStillHeld(process)

        var secondAuthorization: String? = null
        val refused = async { process.swipe(at = SWIPE + 1, onAuthorized = { secondAuthorization = it }) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertIs<WithdrawalError.EarlierUnresolved>(refused.await().exceptionOrNull())
        assertEquals(null, secondAuthorization, "the refused swipe was never authorized")
        assertStillHeld(process)

        val relaunched = Process(this)
        assertStillHeld(relaunched)
        val refusedAgain = async { relaunched.swipe(at = SWIPE + 2, onAuthorized = { secondAuthorization = it }) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertIs<WithdrawalError.EarlierUnresolved>(refusedAgain.await().exceptionOrNull())
        assertEquals(null, secondAuthorization, "the swipe after a relaunch was never authorized")
        assertStillHeld(relaunched)

        // The server gives up on the swap it was never paid for. That is what ends the hold.
        fake.swaps.getValue(created.id).view = fake.swaps.getValue(created.id).view.copy(state = SwapState.CANCELLED)
        val ended = assertIs<WithdrawalOutcome.Failed>(relaunched.submission.reconcile(owner))
        assertEquals(authorization, ended.authorizationId)
        assertEquals(WithdrawalFailure.PostSend, ended.failure)
        assertIs<WithdrawalError.SendEnded>(ended.cause)
        assertEquals(emptyList(), server.paid)
        advanceTimeBy(60_000)
        runCurrent()

        val fresh = async { relaunched.swipe(at = SWIPE + 3, onAuthorized = { secondAuthorization = it }) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        val sent = assertIs<WithdrawalOutcome.Sent>(fresh.await().getOrThrow())
        assertEquals(secondAuthorization, sent.receipt.authorizationId)
        assertNotEquals(authorization, secondAuthorization)
        assertEquals(2, server.created.size)
        val second = server.created.last()
        assertEquals(listOf(second.fundingIntentId), server.opened)
        assertEquals(listOf(second.fundingIntentId), server.paid)
    }

    /** The list can't be read, so nothing is known about what is pending: the swipe pays nothing. */
    @Test fun `an unreadable pending list blocks the swipe, before anything is created`() = runTest {
        Swipe.Dollars.hold(fake)
        fake.pendingLookupError = IllegalStateException("list unreadable")
        val process = Process(this)

        val blocked = async { process.swipe(at = SWIPE) }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        val failed = assertIs<WithdrawalOutcome.Failed>(blocked.await().getOrThrow())
        assertEquals(WithdrawalFailure.PreSend, failed.failure)
        assertEquals("list unreadable", failed.cause?.message)
        assertEquals(WithdrawalScreen.NothingSent, failed.screen)
        assertEquals(emptyList(), server.created)
        assertEquals(emptyList(), server.opened)
        assertEquals(emptyList(), server.paid)
        assertTrue(fake.pendingReaders.isNotEmpty(), "the list was read")
    }

    // endregion

    // region An old run whose account signed back in, with nothing in between for it to see

    /** Signs [owner]'s account in again at once, and returns the new session's cluster. */
    private fun signBackIn(): AccountCluster {
        end(End.SignBackIn)
        return assertNotNull(session.value.cluster)
    }

    /** Swipes, and returns once the swap it paid for has been looked at [LOOKS] times and hasn't settled. */
    private fun TestScope.swipeUntilPolling(swipe: Swipe): Pair<Process, Deferred<Result<WithdrawalOutcome>>> {
        swipe.hold(fake)
        val process = Process(this, polls = true)
        val screen = screen(process)
        runCurrent()
        assertEquals(server.created.single().fundingIntentId, server.paid.single())
        advanceTimeBy((LOOKS - 1) * 1_000L + 500)
        assertEquals(List(LOOKS) { server.created.single().id }, server.looks)
        return process to screen
    }

    private fun endsWhilePolling(swipe: Swipe, how: End) = runTest {
        val (process, screen) = swipeUntilPolling(swipe)
        val paid = server.created.single()

        val before = end(how, process)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(LOOKS, server.looks.size, "looks at the swap, all of them made before the session ended")
        assertTrue(screen.isCompleted, "the swipe is over")
        assertStopped(process, screen, before)
        assertKept(paid)
    }

    @Test fun `Dollars - signing back in ends the poll`() = endsWhilePolling(Swipe.Dollars, End.SignBackIn)
    @Test fun `Dollars - logout ends the poll`() = endsWhilePolling(Swipe.Dollars, End.Logout)
    @Test fun `Dollars - switch ends the poll`() = endsWhilePolling(Swipe.Dollars, End.Switch)
    @Test fun `sale - signing back in ends the poll`() = endsWhilePolling(Swipe.Sale, End.SignBackIn)
    @Test fun `sale - logout ends the poll`() = endsWhilePolling(Swipe.Sale, End.Logout)
    @Test fun `sale - switch ends the poll`() = endsWhilePolling(Swipe.Sale, End.Switch)

    /** The old run let go of its lock, so the new session gets an answer. The answer is still no. */
    private fun swipeAfterTeardown(swipe: Swipe) = runTest {
        val (process, screen) = swipeUntilPolling(swipe)
        val paid = server.created.single()
        val again = signBackIn()
        advanceTimeBy(1_000)
        assertTrue(screen.isCompleted, "the swipe is over")

        assertEquals(true, process.submission.blocks(again))
        val authorized = mutableListOf<String>()
        val second = process.swipe(by = again, at = SWIPE + 1) { authorized += it }
        assertIs<WithdrawalError.EarlierUnresolved>(second.exceptionOrNull())
        assertEquals(emptyList(), authorized)
        assertEquals(listOf(paid), server.created)
        assertEquals(listOf(paid.fundingIntentId), server.opened)
        assertEquals(listOf(paid.fundingIntentId), server.paid)
        assertKept(paid)
        assertEquals(emptyList(), events)

        if (swipe == Swipe.Dollars) {
            fake.finalize(paid.id)
            assertIs<WithdrawalOutcome.Sent>(process.submission.reconcile(again))
            assertEquals(1, events.size)
        }
        assertReopeningSendsNothing(process, paid)
    }

    @Test fun `Dollars - a swipe after signing back in waits for the unresolved one`() =
        swipeAfterTeardown(Swipe.Dollars)
    @Test fun `sale - a swipe after signing back in waits for the unresolved one`() = swipeAfterTeardown(Swipe.Sale)

    private fun pollsUntilSettled(swipe: Swipe, leave: Boolean) = runTest {
        val (_, screen) = swipeUntilPolling(swipe)
        if (leave) screen.cancel()
        // The same session with something else about it changed.
        session.value = session.value.copy(pushToken = "token")
        server.settlesAt = LOOKS + 2
        advanceTimeBy(60_000)
        runCurrent()

        val swaps = if (swipe == Swipe.Sale) 2 else 1
        assertEquals(swaps, server.created.size)
        assertEquals(server.created.map { it.fundingIntentId }, server.paid)
        server.created.forEach { swap -> assertEquals(LOOKS + 2, server.looks.count { it == swap.id }) }
        if (!leave) assertIs<WithdrawalOutcome.Sent>(screen.await().getOrThrow())
        assertEquals(1, events.size)
    }

    @Test fun `Dollars - the active session polls until its swap settles`() =
        pollsUntilSettled(Swipe.Dollars, leave = false)
    @Test fun `sale - the active session polls until its swaps settle`() =
        pollsUntilSettled(Swipe.Sale, leave = false)
    @Test fun `Dollars - leaving the screen keeps polling`() = pollsUntilSettled(Swipe.Dollars, leave = true)
    @Test fun `sale - leaving the screen keeps polling`() = pollsUntilSettled(Swipe.Sale, leave = true)

    /** What authorizing a swipe on a finished review reads, in order. */
    private fun readsToAuthorize(swipe: Swipe): List<String> {
        val reads = mutableListOf<String>()
        runTest {
            swipe.hold(fake)
            val process = Process(this)
            val reviewed = process.review()
            process.transport.onRead = { reads += it }
            process.swipe(reviewed) { process.transport.onRead = {} }
        }
        return reads
    }

    /** The account signs back in while the read at [index] of the authorization is unanswered. */
    private fun signsBackInDuring(read: String, index: Int, swipe: Swipe) = runTest {
        swipe.hold(fake)
        val process = Process(this)
        val reviewed = process.review()
        val answer = CompletableDeferred<Unit>()
        var reads = 0
        process.transport.onRead = { if (reads++ == index) answer.await() }
        val authorized = mutableListOf<String>()
        val screen = async(SupervisorJob()) { process.swipe(reviewed) { authorized += it } }
        runCurrent()
        assertEquals(read, process.transport.reads.last())

        val before = traffic(process)
        signBackIn()
        answer.complete(Unit)
        advanceTimeBy(60_000)
        runCurrent()
        val during = "during read $index, $read"
        assertEquals(before, traffic(process), "asked for after the session ended $during")
        assertEquals(emptyList(), authorized, "authorized $during")
        assertIs<WithdrawalError.AccountChanged>(screen.await().exceptionOrNull(), during)
        assertEquals(emptyList(), server.created)
        assertEquals(emptyMap(), store.attempts)
        assertEquals(emptyList(), events)
    }

    private fun signsBackInDuringTheFirst(read: String, swipe: Swipe) {
        val index = WithdrawSessionFundingTest().readsToAuthorize(swipe).indexOf(read)
        assertTrue(index >= 0, "authorizing doesn't read the $read")
        signsBackInDuring(read, index, swipe)
    }

    @Test fun `Dollars - signing back in during the rate read authorizes nothing`() =
        signsBackInDuringTheFirst("rate", Swipe.Dollars)
    @Test fun `sale - signing back in during the rate read authorizes nothing`() =
        signsBackInDuringTheFirst("rate", Swipe.Sale)
    @Test fun `Dollars - signing back in during the fee read authorizes nothing`() =
        signsBackInDuringTheFirst("fee", Swipe.Dollars)
    @Test fun `sale - signing back in during the fee read authorizes nothing`() =
        signsBackInDuringTheFirst("fee", Swipe.Sale)

    @Test
    fun `signing back in during any read authorizes nothing`() {
        for (swipe in Swipe.entries) {
            val reads = WithdrawSessionFundingTest().readsToAuthorize(swipe)
            assertTrue(SignedWithdrawalTransport.WALLET_RELOAD in reads, "$reads")
            reads.forEachIndexed { index, read -> WithdrawSessionFundingTest().signsBackInDuring(read, index, swipe) }
        }
    }

    /** The new session differs from the old one in more than its cluster, so watching the state is enough. */
    @Test
    fun `a read that never answers ends once the new session is seen`() = runTest {
        Swipe.Dollars.hold(fake)
        val process = Process(this)
        val reviewed = process.review()
        process.transport.onRead = { CompletableDeferred<Unit>().await() }
        val screen = async(SupervisorJob()) { process.swipe(reviewed) }
        runCurrent()

        signBackIn()
        session.value = session.value.copy(pushToken = "token")
        runCurrent()
        assertTrue(screen.isCompleted, "the swipe is over")
        assertEquals(emptyList(), server.created)
        assertEquals(emptyList(), events)
    }

    /** The review can outlive its session, and so can the swipe on it. */
    @Test
    fun `a swipe with the last session's cluster sends nothing and keeps nothing`() = runTest {
        Swipe.Dollars.hold(fake)
        val process = Process(this)
        val reviewed = process.review()
        val before = traffic(process)
        signBackIn()

        assertIs<WithdrawalError.AccountChanged>(process.swipe(reviewed).exceptionOrNull())
        assertEquals(before, traffic(process))
        assertEquals(emptyMap(), store.attempts)
    }

    @Test
    fun `signing back in as the authorization is returned tells the screen nothing`() = runTest {
        Swipe.Dollars.hold(fake)
        val process = Process(this)
        val authorized = mutableListOf<String>()

        val result = process.swipe(afterAuthorize = { signBackIn() }) { authorized += it }

        assertIs<WithdrawalError.AccountChanged>(result.exceptionOrNull())
        assertEquals(emptyList(), authorized)
        assertEquals(emptyMap(), store.attempts)
    }

    /** A swipe looks for an earlier withdrawal first. What it finds after its session ended is the next one's to report. */
    @Test
    fun `an earlier withdrawal found after signing back in is reported by the new session`() = runTest {
        val (process, _) = swipeUntilPolling(Swipe.Dollars)
        val paid = server.created.single()
        val second = signBackIn()
        advanceTimeBy(1_000)
        fake.finalize(paid.id)
        val answer = CompletableDeferred<Unit>()
        process.transport.onRead = { answer.await() }
        val authorized = mutableListOf<String>()
        val screen = async(SupervisorJob()) { process.swipe(by = second, at = SWIPE + 1) { authorized += it } }
        runCurrent()

        val third = signBackIn()
        answer.complete(Unit)
        advanceTimeBy(60_000)
        runCurrent()
        assertIs<WithdrawalError.AccountChanged>(screen.await().exceptionOrNull())
        assertEquals(emptyList(), authorized)
        assertEquals(emptyList(), events, "reported by the ended session")
        assertEquals(listOf(paid), server.created)

        assertIs<WithdrawalOutcome.Sent>(process.submission.reconcile(third))
        assertEquals(1, events.size)
    }

    /** A swipe that ends an earlier one keeps two results, and the session ends as the [write]th is kept. */
    private fun signsBackInWhileReplacing(write: Int) = runTest {
        val (process, _) = swipeUntilPolling(Swipe.Dollars)
        val paid = server.created.single()
        val second = signBackIn()
        advanceTimeBy(1_000)
        fake.finalize(paid.id)
        val earlier = store.attempts.getValue(owner.withdrawalAccount).authorization
        var writes = 0
        store.afterFinish = { if (++writes == write) signBackIn() }

        val stopped = process.submission.submit(earlier.copy(id = "another"), second, SWIPE + 1)
        assertIs<WithdrawalError.AccountChanged>(assertIs<WithdrawalOutcome.Pending>(stopped).cause)
        assertEquals(2, writes)
        assertEquals(emptyList(), events, "reported by the ended session")
        assertEquals(listOf(paid), server.created)

        val third = assertNotNull(session.value.cluster)
        val sent = assertIs<WithdrawalOutcome.Sent>(process.submission.reconcile(third))
        assertEquals(earlier.id, sent.receipt.authorizationId)
        assertEquals(1, events.size)
        process.submission.seen(third, sent)
        val refused = assertIs<WithdrawalOutcome.Failed>(process.submission.reconcile(third))
        assertEquals("another", refused.authorizationId)
        assertEquals(2, events.size)
        process.submission.seen(third, refused)
        assertIs<WithdrawalOutcome.Idle>(process.submission.reconcile(third))
        assertEquals(listOf(paid), server.created)
    }

    @Test fun `signing back in as the earlier result is kept reports nothing`() = signsBackInWhileReplacing(1)
    @Test fun `signing back in as the refused swipe's result is kept reports nothing`() = signsBackInWhileReplacing(2)

    @Test
    fun `signing back in as the attempt fails to be kept reports nothing`() = runTest {
        Swipe.Dollars.hold(fake)
        val process = Process(this)
        val reviewed = process.review()
        store.failWrites = true
        store.onReplace = { signBackIn() }

        val stopped = assertIs<WithdrawalOutcome.Failed>(process.swipe(reviewed).getOrThrow())
        assertIs<WithdrawalError.AccountChanged>(stopped.cause)
        assertEquals(emptyList(), events)
        assertEquals(emptyList(), server.created)
    }

    // endregion

    private companion object {
        const val LOOKS = 4
        const val SWIPE = 1_000L
        const val AMOUNT = 5_000_000L
        val token = Mint(List(32) { 7 })
        val owner = cluster(1)
        val other = cluster(2)

        /** A new instance every time, as signing in makes. */
        fun cluster(seed: Byte): AccountCluster =
            AccountCluster.newInstance(DerivedKey(DerivePath.primary, Ed25519.createKeyPair(ByteArray(32) { seed })))
    }
}

/** The money requests a transport makes of [server], keeping the `mayFund` each one was given. */
private class Requests(private val server: TransactionOperations) : TransactionOperations by server {
    val mayFund = mutableListOf<() -> Boolean>()
    val answers = mutableListOf<Result<*>>()

    override suspend fun sell(
        owner: AccountCluster,
        amount: VerifiedFiat,
        of: Token,
        swapId: SwapId?,
        source: SwapFundingSource,
        mayFund: () -> Boolean,
    ): Result<SwapId> {
        this.mayFund += mayFund
        return server.sell(owner, amount, of, swapId, source, mayFund).also { answers += it }
    }

    override suspend fun withdrawUsdf(
        amount: VerifiedFiat,
        owner: AccountCluster,
        destination: PublicKey,
        destinationOwner: PublicKey,
        fee: LocalFiat,
        swapId: SwapId?,
        source: SwapFundingSource.SubmitIntent?,
        mayFund: () -> Boolean,
    ): Result<SwapId> {
        this.mayFund += mayFund
        return server.withdrawUsdf(amount, owner, destination, destinationOwner, fee, swapId, source, mayFund)
            .also { answers += it }
    }

    override suspend fun fundSwap(
        owner: AccountCluster,
        from: Token,
        amount: VerifiedFiat,
        fundingId: List<Byte>,
        mayFund: () -> Boolean,
    ): Result<Unit> {
        this.mayFund += mayFund
        return server.fundSwap(owner, from, amount, fundingId, mayFund).also { answers += it }
    }
}

/** The transaction service's two streams, keeping its swaps in [fake]. */
private class SwapServer(private val fake: FakeWithdrawalTransport) {
    data class Created(val id: SwapId, val fundingIntentId: List<Byte>)

    val created = mutableListOf<Created>()

    /** Funding intents whose actions arrived, and those whose signatures did. Only the second moves money. */
    val opened = mutableListOf<List<Byte>>()
    val paid = mutableListOf<List<Byte>>()

    /** Every look a poll took at a swap. A paid one settles at its look number [settlesAt], and until then it doesn't. */
    val looks = mutableListOf<SwapId>()
    var settlesAt = Int.MAX_VALUE
    private val terms = mutableMapOf<SwapId, OcpTransactionService.VerifiedSwapMetadata>()

    /** Runs once the swap exists, before the client hears of it. */
    var beforeCreatedReply: suspend () -> Unit = {}

    /** Runs once a funding intent's actions are in, before the client is asked to sign. */
    var beforeParameters: suspend () -> Unit = {}

    val api = mockk<TransactionApi> {
        every { swap(any()) } answers { open(firstArg<Flow<StatefulSwapRequest>>()) }
        every { submitIntent(any()) } answers { fund(firstArg<Flow<SubmitIntentRequest>>()) }
        coEvery { getSwap(any(), any()) } answers { look(firstArg()) }
    }

    private fun look(id: SwapId): OcpTransactionService.GetSwapResponse {
        looks += id
        val swap = fake.swaps.getValue(id)
        if (swap.view.state == SwapState.FUNDED && looks.count { it == id } >= settlesAt) fake.finalize(id)
        return OcpTransactionService.GetSwapResponse.newBuilder()
            .setResult(OcpTransactionService.GetSwapResponse.Result.OK)
            .setSwap(
                OcpTransactionService.SwapMetadata.newBuilder()
                    .setVerifiedMetadata(terms.getValue(id))
                    .setStateValue(swap.view.state.ordinal),
            ).build()
    }

    private fun open(requests: Flow<StatefulSwapRequest>): Flow<StatefulSwapResponse> = channelFlow {
        requests.collect { request ->
            create(request.initiate)
            beforeCreatedReply()
            send(
                StatefulSwapResponse.newBuilder()
                    .setSuccess(StatefulSwapResponse.Success.newBuilder().setCode(StatefulSwapResponse.Success.Code.OK))
                    .build(),
            )
        }
    }

    private fun create(initiate: StatefulSwapRequest.Initiate) {
        val swap = if (initiate.hasReserve()) {
            val sale = initiate.reserve
            val from = Mint(sale.fromMint.value.toByteArray().toList())
            val net = WithdrawalSellSizing.netUsdMicros(sale.swapAmount, fake.pools.getValue(from).market)!!
            val id = SwapId(sale.id.value.toByteArray().toList())
            val funding = Base58.decode(sale.fundingId).toList()
            FakeSwap(
                SwapView(id, SwapState.CREATED, null, from, Mint.usdf, funding, sale.swapAmount, 0, reserve = true),
                net,
                Await.Finalize,
            )
        } else {
            val send = initiate.stablecoin
            val id = SwapId(send.id.value.toByteArray().toList())
            val funding = Base58.decode(send.fundingId).toList()
            val to = PublicKey(send.destinationOwner.value.toByteArray().toList())
            FakeSwap(
                SwapView(id, SwapState.CREATED, to, Mint.usdf, Mint.usdc, funding, send.swapAmount, send.feeAmount),
                send.swapAmount + send.feeAmount,
                Await.Finalize,
            )
        }
        check(fake.swaps.put(swap.view.id, swap) == null) { "swap created twice" }
        created += Created(swap.view.id, swap.view.fundingIntentId!!)
        terms[swap.view.id] = OcpTransactionService.VerifiedSwapMetadata.newBuilder().apply {
            if (initiate.hasReserve()) {
                setReserve(
                    OcpTransactionService.VerifiedReserveSwapMetadata.newBuilder().setClientParameters(initiate.reserve),
                )
            } else {
                setStablecoin(
                    OcpTransactionService.VerifiedCoinbaseStableSwapperSwapMetadata.newBuilder()
                        .setClientParameters(initiate.stablecoin),
                )
            }
        }.build()
    }

    private fun fund(requests: Flow<SubmitIntentRequest>): Flow<SubmitIntentResponse> = channelFlow {
        var intent: List<Byte>? = null
        requests.collect { request ->
            if (request.hasSubmitActions()) {
                intent = request.submitActions.id.value.toByteArray().toList().also { opened += it }
                beforeParameters()
                send(parameters())
            } else {
                val id = checkNotNull(intent) { "signatures before actions" }
                check(request.submitSignatures.signaturesCount > 0) { "nothing signed" }
                val swap = fake.swaps.values.single { it.view.fundingIntentId == id }
                check(swap.view.state == SwapState.CREATED) { "funded a ${swap.view.state} swap" }
                swap.view = swap.view.copy(state = SwapState.FUNDED)
                paid += id
                send(
                    SubmitIntentResponse.newBuilder()
                        .setSuccess(
                            SubmitIntentResponse.Success.newBuilder().setCode(SubmitIntentResponse.Success.Code.OK),
                        ).build(),
                )
            }
        }
    }

    private fun parameters(): SubmitIntentResponse {
        fun bytes(value: Byte) = ByteString.copyFrom(ByteArray(32) { value })
        val nonce = OcpTransactionService.NoncedTransactionMetadata.newBuilder()
            .setNonce(Model.SolanaAccountId.newBuilder().setValue(bytes(30)))
            .setBlockhash(Model.Blockhash.newBuilder().setValue(bytes(31)))
        return SubmitIntentResponse.newBuilder()
            .setServerParameters(
                SubmitIntentResponse.ServerParameters.newBuilder().addServerParameters(
                    OcpTransactionService.ServerParameter.newBuilder().setActionId(0).addNonces(nonce),
                ),
            ).build()
    }
}

/**
 * The shipped controller over [api], with its requests on [network] and [onRefresh] for each account refresh.
 * What sits between is internal to :services:opencode.
 */
private fun transactionController(
    api: TransactionApi,
    network: CoroutineScope,
    onRefresh: () -> Unit,
): TransactionController {
    fun internal(name: String, vararg arguments: Any): Any =
        Class.forName("com.getcode.opencode.internal.$name").declaredConstructors.single()
            .apply { isAccessible = true }
            .newInstance(*arguments)

    val service = internal(
        "network.services.TransactionService",
        api,
        internal("domain.mapping.TransactionMetadataMapper"),
        internal("network.funding.SwapFunding", api),
    )
    val swaps = internal("network.services.SwapService", api, internal("domain.mapping.SwapMetadataMapper"))
    val accounts = mockk<AccountController> { coEvery { refreshAccountState() } answers { onRefresh() } }
    val controller = TransactionController(
        internal("domain.repositories.InternalTransactionRepository", service) as TransactionRepository,
        internal(
            "domain.repositories.InternalSwapRepository",
            swaps,
            internal("network.pollers.SwapPoller", swaps),
        ) as SwapRepository,
        accounts,
    )
    TransactionController::class.java.getDeclaredField("scope").apply { isAccessible = true }.set(controller, network)
    return controller
}
