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
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapState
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
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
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
     * as soon as it is asked for, and only what reaches the server is held.
     */
    private inner class Process(test: TestScope) {
        private val network = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler) + SupervisorJob())
        private val transport = SignedWithdrawalTransport(
            fake = fake,
            owner = owner,
            network = transactionController(server.api, network) { accountRefreshes++ },
            session = { session.value.cluster },
            resolving = network,
        )
        private val authorizer = WithdrawalAuthorizer(transport)
        val submission = WithdrawSubmission(
            WithdrawalExecutor(transport, store, trust = { true }),
            analytics,
            userManager,
            CoroutineScope(StandardTestDispatcher(test.testScheduler) + SupervisorJob()),
        )

        suspend fun swipe(): Result<WithdrawalOutcome> =
            submission.withdraw(owner, Fiat(AMOUNT, CurrencyCode.USD), SWIPE) {
                val inputs = authorizer.review(owner, CurrencyCode.USD).getOrThrow()
                authorizer.authorize(owner, inputs, AMOUNT, PublicKey(List(32) { 22 }), PublicKey(List(32) { 21 }))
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
        end(how)
        runCurrent()
        reply.complete(Unit)
        runCurrent()

        assertPendingWithoutFunding(process, screen)
    }

    /** The reply is in, and the session ends before the swipe has been resumed with it. */
    private fun replyBefore(swipe: Swipe, how: End) = runTest {
        val (process, screen, reply) = swipeUntilCreated(swipe)
        reply.complete(Unit)
        end(how)
        runCurrent()

        // Signed out there is no fee to read either, and the swipe finds that first.
        val cause = if (how == End.Logout) WithdrawalError.FeeUnavailable::class else WithdrawalError.AccountChanged::class
        assertPendingWithoutFunding(process, screen, cause)
    }

    private suspend fun TestScope.assertPendingWithoutFunding(
        process: Process,
        screen: Deferred<Result<WithdrawalOutcome>>,
        cause: KClass<out WithdrawalError> = WithdrawalError.AccountChanged::class,
    ) {
        assertEquals(emptyList(), server.opened, "funding intents opened")
        assertUnpaid(server.created.single())
        val stopped = assertIs<WithdrawalOutcome.Pending>(screen.await().getOrThrow()).cause
        assertTrue(cause.isInstance(stopped), "stopped by $stopped")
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

        end(how)
        parameters.complete(Unit)
        runCurrent()
        assertUnpaid(created)
        assertIs<WithdrawalOutcome.Pending>(screen.await().getOrThrow())
        assertEquals(listOf(created.fundingIntentId), server.opened)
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
    @Test
    fun `signing back in after the sale is paid sends nothing`() = runTest {
        Swipe.Sale.hold(fake)
        val settling = CompletableDeferred<Unit>()
        fake.onAwait = { settling.await() }
        val process = Process(this)
        val screen = screen(process)
        runCurrent()
        val sale = server.created.single()
        assertEquals(listOf(sale.fundingIntentId), server.paid)

        end(End.SignBackIn)
        settling.complete(Unit)
        runCurrent()
        assertEquals(listOf(sale), server.created)
        assertEquals(listOf(sale.fundingIntentId), server.paid)
        assertIs<WithdrawalOutcome.Pending>(screen.await().getOrThrow())
        assertKept(sale)
        assertEquals(emptyList(), events)
        assertIs<WithdrawalOutcome>(process.submission.reconcile(session.value.cluster!!))
        assertEquals(listOf(sale), server.created)
    }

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

    private companion object {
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

/** The transaction service's two streams, keeping its swaps in [fake]. */
private class SwapServer(private val fake: FakeWithdrawalTransport) {
    data class Created(val id: SwapId, val fundingIntentId: List<Byte>)

    val created = mutableListOf<Created>()

    /** Funding intents whose actions arrived, and those whose signatures did. Only the second moves money. */
    val opened = mutableListOf<List<Byte>>()
    val paid = mutableListOf<List<Byte>>()

    /** Runs once the swap exists, before the client hears of it. */
    var beforeCreatedReply: suspend () -> Unit = {}

    /** Runs once a funding intent's actions are in, before the client is asked to sign. */
    var beforeParameters: suspend () -> Unit = {}

    val api = mockk<TransactionApi> {
        every { swap(any()) } answers { open(firstArg<Flow<StatefulSwapRequest>>()) }
        every { submitIntent(any()) } answers { fund(firstArg<Flow<SubmitIntentRequest>>()) }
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
    val accounts = mockk<AccountController> { coEvery { refreshAccountState() } answers { onRefresh() } }
    val controller = TransactionController(
        internal("domain.repositories.InternalTransactionRepository", service) as TransactionRepository,
        mockk(),
        accounts,
    )
    TransactionController::class.java.getDeclaredField("scope").apply { isAccessible = true }.set(controller, network)
    return controller
}
