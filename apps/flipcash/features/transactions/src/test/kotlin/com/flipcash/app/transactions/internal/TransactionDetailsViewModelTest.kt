package com.flipcash.app.transactions.internal

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.viewModelScope
import com.flipcash.app.blocklist.DmDestinationResolver
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.models.BoostedReaction
import com.flipcash.services.models.RequestedPayment
import com.getcode.utils.base58
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Emoji
import com.flipcash.shared.transactionhistory.TransactionDetails
import com.flipcash.services.user.UserManager
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.shared.transactionhistory.ResolvedTransaction
import com.flipcash.shared.transactionhistory.TransactionStatus
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The counterpart action on the details screen follows [DmDestinationResolver]: the profile until a
 * DM with the person exists, the DM after. The screen picks "View Profile" or "View in Chat" from
 * [TransactionDetailsViewModel.State.viewsProfile], so that is what is pinned here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransactionDetailsViewModelTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val counterpartyId = List<Byte>(32) { it.toByte() }
    private val entryId = List<Byte>(32) { (it + 1).toByte() }
    private val dmChatId = ChatId(ByteArray(32) { (it + 2).toByte() })

    private val profile = AppRoute.Messaging.Profile(
        ProfileAddress.ById(counterpartyId),
        ProfileOrigin.Transaction,
    )
    private val chat = AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(dmChatId))

    private val feedCoordinator = mockk<ActivityFeedCoordinator>(relaxed = true)
    private val dmDestinations = mockk<DmDestinationResolver>()

    private fun TestScope.createViewModel(destinations: kotlinx.coroutines.flow.Flow<AppRoute>): TransactionDetailsViewModel {
        val transaction = mockk<ResolvedTransaction>(relaxed = true) {
            every { counterpartyId } returns this@TransactionDetailsViewModelTest.counterpartyId
        }
        every { feedCoordinator.transactionDetails(entryId) } returns flowOf(transaction)
        every {
            dmDestinations.observeDmDestination(counterpartyId, ProfileOrigin.Transaction)
        } returns destinations

        return TransactionDetailsViewModel(
            feedCoordinator = feedCoordinator,
            tokenCoordinator = mockk<TokenCoordinator>(relaxed = true),
            transactionController = mockk(relaxed = true),
            clipboardManager = mockk(relaxed = true),
            toastController = mockk(relaxed = true),
            userManager = mockk<UserManager>(relaxed = true),
            exchange = mockk(relaxed = true),
            resources = FakeResourceHelper(),
            dmDestinations = dmDestinations,
            dispatchers = TestDispatchers(testScheduler),
        )
    }

    @Test
    fun `a counterparty with no DM views the profile`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel(flowOf(profile))
        vm.dispatchEvent(TransactionDetailsViewModel.Event.OnIdProvided(entryId))
        advanceUntilIdle()

        assertEquals(profile, vm.stateFlow.value.counterpartDestination)
        assertTrue(vm.stateFlow.value.viewsProfile)
    }

    @Test
    fun `a counterparty with a DM views it in chat`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel(flowOf(chat))
        vm.dispatchEvent(TransactionDetailsViewModel.Event.OnIdProvided(entryId))
        advanceUntilIdle()

        assertEquals(chat, vm.stateFlow.value.counterpartDestination)
        assertFalse(vm.stateFlow.value.viewsProfile)
    }

    @Test
    fun `the action flips when the resolver re-emits`() = runTest(mainCoroutineRule.dispatcher) {
        val destinations = MutableSharedFlow<AppRoute>(replay = 1)
        destinations.emit(profile)
        val vm = createViewModel(destinations)
        vm.dispatchEvent(TransactionDetailsViewModel.Event.OnIdProvided(entryId))
        advanceUntilIdle()
        assertTrue(vm.stateFlow.value.viewsProfile)

        destinations.emit(chat)
        advanceUntilIdle()
        assertFalse(vm.stateFlow.value.viewsProfile)

        destinations.emit(profile)
        advanceUntilIdle()
        assertTrue(vm.stateFlow.value.viewsProfile)
    }

    @Test
    fun `an entry with no counterparty has no destination`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel(flowOf(chat))
        val none = mockk<ResolvedTransaction>(relaxed = true) { every { counterpartyId } returns null }
        every { feedCoordinator.transactionDetails(entryId) } returns flowOf(none)
        vm.dispatchEvent(TransactionDetailsViewModel.Event.OnIdProvided(entryId))
        advanceUntilIdle()

        assertNull(vm.stateFlow.value.counterpartDestination)
        assertFalse(vm.stateFlow.value.viewsProfile)
    }

    // --- "View Message": the route is read off the stored boost snapshot (D1-D3). ---

    private val boost = BoostedReaction(chatId = dmChatId, messageId = 77L, emoji = Emoji("\uD83D\uDD25"))
    private val boostRoute = AppRoute.Messaging.Chat(
        identifier = ChatIdentifier.ByChatId(dmChatId),
        jumpToMessageId = 77L,
    )

    private fun stateWith(boost: BoostedReaction?, canViewInChat: Boolean): TransactionDetailsViewModel.State {
        val details = mockk<TransactionDetails>(relaxed = true) {
            every { boostedReaction } returns boost
            every { this@mockk.canViewInChat } returns canViewInChat
        }
        val transaction = mockk<ResolvedTransaction>(relaxed = true) { every { this@mockk.details } returns details }
        return TransactionDetailsViewModel.State(transaction = transaction)
    }

    @Test
    fun `D1 a boost with a counterparty opens the boosted message in its chat`() {
        val state = stateWith(boost, canViewInChat = true)
        assertEquals(boostRoute, state.boostedMessageRoute)
    }

    @Test
    fun `D2 a split boost opens the same route with no counterparty`() {
        val state = stateWith(boost, canViewInChat = false)
        assertEquals(boostRoute, state.boostedMessageRoute)
    }

    @Test
    fun `D3 without a boost there is no message route and the chat button is as before`() {
        val state = stateWith(null, canViewInChat = true)
        assertNull(state.boostedMessageRoute)
        assertTrue(state.transaction!!.details.canViewInChat)
    }

    // --- "View Request": the route opens the request's details over its chat. ---

    private val requested = RequestedPayment(chatId = dmChatId, paymentRequestId = List(16) { it.toByte() })

    private fun stateWith(requested: RequestedPayment?, boost: BoostedReaction?): TransactionDetailsViewModel.State {
        val details = mockk<TransactionDetails>(relaxed = true) {
            every { requestedPayment } returns requested
            every { boostedReaction } returns boost
        }
        val transaction = mockk<ResolvedTransaction>(relaxed = true) { every { this@mockk.details } returns details }
        return TransactionDetailsViewModel.State(transaction = transaction)
    }

    @Test
    fun `R1 a requested payment opens its request in its chat`() {
        val route = stateWith(requested, boost = null).requestedPaymentRoute
        assertEquals(
            AppRoute.Messaging.Chat(
                identifier = ChatIdentifier.ByChatId(dmChatId),
                openRequestId = requested.paymentRequestId.base58,
            ),
            route,
        )
    }

    @Test
    fun `R2 a boost wins when both are set`() {
        val state = stateWith(requested, boost)
        assertNull(state.requestedPaymentRoute)
        assertEquals(boostRoute, state.boostedMessageRoute)
    }

    @Test
    fun `R3 a payment with no request has no request route`() {
        assertNull(stateWith(null, null).requestedPaymentRoute)
    }

    // --- E: a withdrawal still settling is re-read while its details stay visible. ---

    private val otherEntryId = List<Byte>(32) { (it + 9).toByte() }

    private fun entry(
        metadata: MessageMetadata?,
        status: TransactionStatus,
        id: List<Byte> = entryId,
    ): ResolvedTransaction {
        val message = mockk<ActivityFeedMessage>(relaxed = true) {
            every { this@mockk.id } returns id
            every { this@mockk.metadata } returns metadata
        }
        val details = mockk<TransactionDetails>(relaxed = true) { every { this@mockk.status } returns status }
        return mockk<ResolvedTransaction>(relaxed = true) {
            every { this@mockk.message } returns message
            every { this@mockk.details } returns details
            every { counterpartyId } returns null
        }
    }

    private class ScreenLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry

        fun start() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        /** The screen is covered by another, or the app goes to the background. */
        fun stop() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }

        fun resume() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        /**
         * A Nav3 overlay (a sheet over the details) pauses the screen under it but leaves it
         * STARTED: ON_PAUSE with no ON_STOP.
         */
        fun cover() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }

        fun uncover() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    /**
     * Opens the details of [shown] on a started screen and runs [block] against it, with the poll
     * driven the way the screen drives it ([pollWhileResumed]). The poll never ends on its own while an
     * entry stays pending, and a failed assertion would leave `runTest` draining it forever, so the
     * poll and the view model's scope are cancelled however [block] ends.
     */
    private suspend fun TestScope.withDetails(
        shown: MutableStateFlow<ResolvedTransaction?>,
        screen: ScreenLifecycle = ScreenLifecycle().also { it.start() },
        block: suspend (TransactionDetailsViewModel, ScreenLifecycle, Job) -> Unit,
    ) {
        val vm = createViewModel(flowOf(chat))
        every { feedCoordinator.transactionDetails(entryId) } returns shown
        every { feedCoordinator.transactionDetails(otherEntryId) } returns shown
        vm.dispatchEvent(TransactionDetailsViewModel.Event.OnIdProvided(entryId))
        val poll = launch { vm.pollWhileResumed(screen.lifecycle) }
        runCurrent()
        try {
            block(vm, screen, poll)
        } finally {
            poll.cancel()
            vm.viewModelScope.cancel()
        }
    }

    private val reads = mutableListOf<List<Byte>>()

    private fun answerReads() {
        reads.clear()
        coEvery { feedCoordinator.refreshEntry(any()) } coAnswers {
            reads += firstArg<List<Byte>>()
            Result.success(Unit)
        }
    }

    private val interval = TransactionDetailsViewModel.SettlementPollMillis

    @Test
    fun `E1 a pending withdrawal is read at once, then every ten seconds, and stops once it confirms`() = runTest(mainCoroutineRule.dispatcher) {
        val pending = entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending)
        val confirmed = entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Completed)
        val shown = MutableStateFlow<ResolvedTransaction?>(pending)
        answerReads()

        withDetails(shown) { vm, _, _ ->
            assertEquals(pending, vm.stateFlow.value.transaction)
            assertEquals(1, reads.size, "read as soon as the screen is visible and the entry is pending")

            advanceTimeBy(interval - 1)
            assertEquals(1, reads.size, "nothing between the ticks")
            advanceTimeBy(2)
            assertEquals(2, reads.size, "one more at ten seconds")
            advanceTimeBy(interval)
            assertEquals(3, reads.size, "and at twenty")

            // The cache write the read causes redraws the same open screen in place.
            shown.value = confirmed
            runCurrent()
            assertEquals(confirmed, vm.stateFlow.value.transaction)

            advanceTimeBy(interval * 3)
            assertEquals(3, reads.size, "settled: no further reads")
        }
    }

    @Test
    fun `E2 entries that are not a pending withdrawal are never read`() = runTest(mainCoroutineRule.dispatcher) {
        val shown = MutableStateFlow<ResolvedTransaction?>(null)
        answerReads()

        withDetails(shown) { _, _, _ ->
            // A completed withdrawal, a failed one, one whose swap is unreadable, and a pending
            // entry of another kind: none is waiting on the swap this poll exists for.
            listOf(
                entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Completed),
                entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Failed),
                entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Unknown),
                entry(MessageMetadata.Unknown, TransactionStatus.Pending),
            ).forEach { other ->
                shown.value = other
                runCurrent()
                advanceTimeBy(interval * 3)
            }

            assertEquals(0, reads.size)
        }
    }

    @Test
    fun `E3 a stopped or covered screen reads nothing, and resuming reads again at once`() = runTest(mainCoroutineRule.dispatcher) {
        val shown = MutableStateFlow<ResolvedTransaction?>(entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending))
        answerReads()

        withDetails(shown) { _, screen, _ ->
            assertEquals(1, reads.size)

            screen.stop()
            runCurrent()
            advanceTimeBy(interval * 5)
            assertEquals(1, reads.size, "covered or in the background: no reads")

            screen.resume()
            runCurrent()
            assertEquals(2, reads.size, "visible again: read straight away")
            advanceTimeBy(interval + 1)
            assertEquals(3, reads.size, "and the ten-second ticks carry on")
        }
    }

    @Test
    fun `E8 a screen paused under an overlay but never stopped reads nothing, and resuming reads again at once`() = runTest(mainCoroutineRule.dispatcher) {
        val pending = entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending)
        val confirmed = entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Completed)
        val shown = MutableStateFlow<ResolvedTransaction?>(pending)
        answerReads()

        withDetails(shown) { _, screen, _ ->
            assertEquals(1, reads.size)

            screen.cover()
            runCurrent()
            assertEquals(Lifecycle.State.STARTED, screen.lifecycle.currentState, "covered, not stopped")
            advanceTimeBy(interval * 5)
            assertEquals(1, reads.size, "covered by an overlay: no reads")

            screen.uncover()
            runCurrent()
            assertEquals(2, reads.size, "uncovered: read straight away")

            advanceTimeBy(interval - 1)
            assertEquals(2, reads.size, "no second loop reading between the ticks")
            advanceTimeBy(2)
            assertEquals(3, reads.size, "exactly one read per ten seconds")
            advanceTimeBy(interval)
            assertEquals(4, reads.size, "still one per ten seconds")

            shown.value = confirmed
            runCurrent()
            advanceTimeBy(interval * 3)
            assertEquals(4, reads.size, "settled: the loop ends")
        }
    }

    @Test
    fun `E4 a screen that is disposed reads nothing more`() = runTest(mainCoroutineRule.dispatcher) {
        val shown = MutableStateFlow<ResolvedTransaction?>(entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending))
        answerReads()

        withDetails(shown) { _, _, poll ->
            assertEquals(1, reads.size)

            poll.cancel()
            runCurrent()
            advanceTimeBy(interval * 5)

            assertEquals(1, reads.size)
        }
    }

    @Test
    fun `E5 a failed read is retried on the next tick, whether it fails or throws`() = runTest(mainCoroutineRule.dispatcher) {
        val shown = MutableStateFlow<ResolvedTransaction?>(entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending))
        var calls = 0
        reads.clear()
        coEvery { feedCoordinator.refreshEntry(any()) } coAnswers {
            reads += firstArg<List<Byte>>()
            when (++calls) {
                1 -> Result.failure(IllegalStateException("offline"))
                2 -> throw IllegalStateException("boom")
                else -> Result.success(Unit)
            }
        }

        withDetails(shown) { _, _, _ ->
            assertEquals(1, reads.size, "the first read fails")
            advanceTimeBy(interval + 1)
            assertEquals(2, reads.size, "retried, and this one throws")
            advanceTimeBy(interval)
            assertEquals(3, reads.size, "retried again and it lands")
        }
    }

    @Test
    fun `E6 only one read is in flight at a time`() = runTest(mainCoroutineRule.dispatcher) {
        val shown = MutableStateFlow<ResolvedTransaction?>(entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending))
        val release = CompletableDeferred<Unit>()
        var started = 0
        coEvery { feedCoordinator.refreshEntry(any()) } coAnswers {
            started++
            release.await()
            Result.success(Unit)
        }

        withDetails(shown) { _, _, _ ->
            assertEquals(1, started)

            advanceTimeBy(interval * 4)
            assertEquals(1, started, "a read that has not returned holds the next one back")

            release.complete(Unit)
            runCurrent()
            advanceTimeBy(interval + 1)
            assertEquals(2, started, "the next goes out only after the first returned")
        }
    }

    @Test
    fun `E7 a different open entry is read at once and the old one is dropped`() = runTest(mainCoroutineRule.dispatcher) {
        val first = entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending)
        val second = entry(MessageMetadata.WithdrewCrypto(), TransactionStatus.Pending, id = otherEntryId)
        val shown = MutableStateFlow<ResolvedTransaction?>(first)
        answerReads()

        withDetails(shown) { _, _, _ ->
            assertEquals(listOf(entryId), reads)

            shown.value = second
            runCurrent()
            assertEquals(listOf(entryId, otherEntryId), reads, "the new entry is read straight away")

            advanceTimeBy(interval * 2 + 1)
            assertEquals(listOf(entryId, otherEntryId, otherEntryId, otherEntryId), reads, "and only it from then on")
        }
    }
}
