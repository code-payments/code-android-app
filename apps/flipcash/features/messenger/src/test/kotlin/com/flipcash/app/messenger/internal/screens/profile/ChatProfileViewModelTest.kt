package com.flipcash.app.messenger.internal.screens.profile

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.ProfileMenuAction
import com.flipcash.analytics.ProfilePinnedAction as PinnedButton
import com.flipcash.analytics.events.ProfileEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.FeaturedGroupsStore
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.opencode.model.financial.Fiat
import app.cash.turbine.test
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertIs
import com.flipcash.services.models.UserProfile
import com.flipcash.services.user.UserManager
import com.getcode.util.resources.ResourceHelper
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import com.getcode.opencode.model.financial.CurrencyCode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlin.time.Instant

/** Where a person's profile gets its name and join date from. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatProfileViewModelTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val theirId: List<Byte> = List(16) { 2 }
    private val cachedJoin = Instant.fromEpochSeconds(1_700_000_000)
    private val serverJoin = Instant.fromEpochSeconds(1_710_000_000)

    private val profiles = mockk<ProfileController>()
    private val featuredGroupsStore = FeaturedGroupsStore(
        mockk { coEvery { getChat(any(), any()) } returns Result.failure(Throwable("not stubbed")) }
    )

    private val chatController = mockk<ChatController> {
        coEvery { getFeaturedGroups(any()) } returns Result.success(emptyList())
    }
    private val userManager = mockk<UserManager> { every { accountId } returns List(16) { 1 } }

    private val dmChatId = ChatId(ByteArray(32) { 7 })
    private val members = MutableStateFlow<List<ChatMember>>(emptyList())
    private val blocked = MutableStateFlow(false)
    private val fee = MutableStateFlow<Fiat?>(null)

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        coEvery { generateChatId(any()) } returns Result.success(dmChatId)
        every { observeMembers(any()) } returns members
        every { observeMetadata(any()) } returns flowOf(null)
    }
    private val blocklist = mockk<BlocklistCoordinator>(relaxed = true) {
        every { observeIsBlocked(any()) } returns blocked
    }
    private val tipPaymentDelegate = mockk<TipPaymentDelegate>(relaxed = true) {
        every { startChattingFee(any()) } returns fee
    }
    private val payer = mockk<StartChattingPayer>(relaxed = true) {
        every { observeSelectedToken() } returns emptyFlow()
        coEvery { mayProceed(any(), any()) } returns true
    }

    private val analytics = RecordingAnalytics()

    private fun viewModel(
        dispatcher: kotlinx.coroutines.test.TestDispatcher = mainCoroutineRule.dispatcher,
    ) = ChatProfileViewModel(
        contactCoordinator = mockk<ContactCoordinator>(relaxed = true),
        userManager = userManager,
        featureFlags = mockk<FeatureFlagController>(relaxed = true),
        blocklist = blocklist,
        profiles = profiles,
        dispatchers = TestDispatcherProvider(dispatcher),
        resources = mockk<ResourceHelper>(relaxed = true),
        chatCoordinator = chatCoordinator,
        tipPaymentDelegate = tipPaymentDelegate,
        e2eePolicy = mockk<E2eePolicy>(relaxed = true),
        startChattingPayer = payer,
        chatController = chatController,
        featuredGroupsStore = featuredGroupsStore,
        analytics = analytics,
    )

    private fun openFull(model: ChatProfileViewModel) =
        model.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant(serverJoin), isFullProfile = true))

    private fun participant(
        joinedAt: Instant?,
        displayName: String = "Sally",
        id: List<Byte> = theirId,
    ) = ChatParticipant.TipUser(
        userId = id,
        profile = UserProfile(
            displayName = displayName,
            socialAccounts = emptyList(),
            phoneNumber = null,
            email = null,
            joinedAt = joinedAt,
            userId = id,
            username = "sally_streamer",
        ),
    )

    @Test
    fun `a chat's cached participant fetches the join date`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns
            Result.success(participant(serverJoin).profile)
        val model = viewModel()

        model.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin)))

        assertEquals(serverJoin, model.stateFlow.value.joinDate)
        coVerify(exactly = 1) { profiles.getProfileForUser(theirId) }
    }

    @Test
    fun `a cached participant with no name takes the server's`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns
            Result.success(participant(serverJoin).profile)
        val model = viewModel()

        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin, displayName = ""))
        )

        assertEquals("Sally", model.stateFlow.value.participant?.name)
    }

    private fun featured(hex: String) = ChatMetadata(
        chatId = ChatId(hex),
        type = ChatType.GROUP,
        members = emptyList(),
        lastMessage = null,
        lastActivity = Instant.fromEpochSeconds(0),
    )

    @Test
    fun `a person's featured groups are read by their handle`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns
            Result.success(participant(serverJoin).profile)
        val groups = listOf(featured("aa"), featured("bb"))
        coEvery { chatController.getFeaturedGroups("sally_streamer") } returns Result.success(groups)
        val model = viewModel()

        model.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin)))

        assertEquals(groups, model.stateFlow.value.featuredGroups)
    }

    @Test
    fun `a failed featured groups read leaves the section hidden`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns
            Result.success(participant(serverJoin).profile)
        coEvery { chatController.getFeaturedGroups(any()) } returns Result.failure(Exception("offline"))
        val model = viewModel()

        model.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin)))

        assertEquals(emptyList(), model.stateFlow.value.featuredGroups)
    }

    @Test
    fun `a failed fetch keeps the cached participant`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns Result.failure(Exception("offline"))
        val model = viewModel()

        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin, displayName = "Cached"))
        )

        assertEquals("Cached", model.stateFlow.value.participant?.name)
        assertEquals(cachedJoin, model.stateFlow.value.joinDate)
    }

    @Test
    fun `a freshly fetched profile keeps its join date without fetching again`() = runTest {
        val model = viewModel()

        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(serverJoin), isFullProfile = true)
        )

        assertEquals(serverJoin, model.stateFlow.value.joinDate)
        coVerify(exactly = 0) { profiles.getProfileForUser(any()) }
    }

    @Test
    fun `a partial participant fetches the full profile and marks it loaded`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns
            Result.success(participant(serverJoin).profile)
        val model = viewModel()

        model.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin)))

        assertTrue(model.stateFlow.value.isFullProfileLoaded)
    }

    @Test
    fun `opening the same person again from the same flow settles again`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns
            Result.success(participant(serverJoin).profile)
        val model = viewModel()
        val cached = ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin))

        // The chat's flow keeps one view model, so a second tap on the same avatar re-sets the
        // same participant. The reducer resets the settled flag; the fetch has to run again.
        model.dispatchEvent(cached)
        model.dispatchEvent(cached)

        assertTrue(model.stateFlow.value.profileSettled)
        assertTrue(model.stateFlow.value.isFullProfileLoaded)
        coVerify(exactly = 2) { profiles.getProfileForUser(theirId) }
    }

    @Test
    fun `a partial participant is not full until the fetch lands`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns Result.failure(Exception("offline"))
        val model = viewModel()

        model.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin)))

        assertFalse(model.stateFlow.value.isFullProfileLoaded)
    }

    @Test
    fun `pinned action goes from start chatting to open chat once members appear`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel()
        assertNull(model.stateFlow.value.pinnedAction)

        openFull(model)
        assertEquals(ProfilePinnedAction.StartChatting(Fiat(1, CurrencyCode.USD)), model.stateFlow.value.pinnedAction)

        members.value = listOf(mockk<ChatMember>())
        assertEquals(ProfilePinnedAction.OpenChat, model.stateFlow.value.pinnedAction)
    }

    @Test
    fun `blocked beats an existing dm`() = runTest {
        members.value = listOf(mockk<ChatMember>())
        blocked.value = true
        val model = viewModel()

        openFull(model)

        assertEquals(ProfilePinnedAction.Unblock, model.stateFlow.value.pinnedAction)
    }

    @Test
    fun `no fee yet pins no button, and a tap does nothing`() = runTest {
        val model = viewModel()
        openFull(model)
        assertNull(model.stateFlow.value.pinnedAction)

        model.eventFlow.test {
            model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
            assertIs<ChatProfileViewModel.Event.PinnedActionTapped>(awaitItem())
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
        assertFalse(model.stateFlow.value.paymentSheetVisible)
    }

    @Test
    fun `tapping start chatting with a fee opens the sheet`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)

        assertTrue(model.stateFlow.value.paymentSheetVisible)
    }

    @Test
    fun `a payment whose dm appears opens the chat`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)

        model.eventFlow.test {
            model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
            members.value = listOf(mockk<ChatMember>())
            var item = awaitItem()
            while (item !is ChatProfileViewModel.Event.OpenChat) item = awaitItem()
            assertEquals(dmChatId, item.chatId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a payment whose dm never appears stays on the profile`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        val seen = mutableListOf<ChatProfileViewModel.Event>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { model.eventFlow.toList(seen) }

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(11_000)

        assertTrue(seen.none { it is ChatProfileViewModel.Event.OpenChat })
        job.cancel()
    }

    @Test
    fun `a profile reached by scan pays with the scan origin`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(
                participant(serverJoin),
                isFullProfile = true,
                origin = ProfileOrigin.Scan,
            )
        )

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(1_000)

        coVerify(exactly = 1) { payer.pay(theirId, any(), ProfileOrigin.Scan, any()) }
    }

    @Test
    fun `a profile reached by username lookup pays with that origin`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(
                participant(serverJoin),
                isFullProfile = true,
                origin = ProfileOrigin.UsernameLookup,
            )
        )

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(1_000)

        coVerify(exactly = 1) { payer.pay(theirId, any(), ProfileOrigin.UsernameLookup, any()) }
    }

    @Test
    fun `unblock failing calls through to the blocklist`() = runTest {
        coEvery { blocklist.unblock(any()) } returns Result.failure(Exception("nope"))
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.Unblock)

        coVerify(exactly = 1) { blocklist.unblock(theirId) }
    }

    @Test
    fun `other events are not stalled while a paid chat waits for its members`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        coEvery { blocklist.unblock(any()) } returns Result.success(Unit)
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(1_000)
        model.dispatchEvent(ChatProfileViewModel.Event.Unblock)

        coVerify(exactly = 1) { blocklist.unblock(theirId) }
    }

    @Test
    fun `a paid chat waiting for its members cannot be paid for again`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(1_000)
        // The sheet's own show and dismiss both reset the sheet's progress; neither may reopen payment.
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        model.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(11_000)

        coVerify(exactly = 1) { payer.pay(any(), any(), any(), any()) }
        assertEquals(ProfilePinnedAction.OpeningChat, model.stateFlow.value.pinnedAction)
    }

    @Test
    fun `the sheet stays up and locked after a successful payment until the members arrive`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(5_000)

        assertTrue(model.stateFlow.value.paymentSheetVisible)
        assertTrue(model.stateFlow.value.paymentInProgress)
        assertTrue(model.stateFlow.value.sendProgress.success)
    }

    @Test
    fun `dismissing the sheet is ignored while a payment is out`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(1_000)

        model.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)

        assertTrue(model.stateFlow.value.paymentSheetVisible)
        assertTrue(model.stateFlow.value.sendProgress.success)
    }

    @Test
    fun `members arriving hides the sheet and opens the chat`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        val seen = mutableListOf<ChatProfileViewModel.Event>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { model.eventFlow.toList(seen) }
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(2_000)
        assertTrue(model.stateFlow.value.paymentSheetVisible)

        members.value = listOf(mockk<ChatMember>())
        advanceTimeBy(1_000)

        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertFalse(model.stateFlow.value.paymentInProgress)
        assertTrue(seen.any { it is ChatProfileViewModel.Event.OpenChat })
        job.cancel()
    }

    @Test
    fun `members never arriving releases the sheet and stays on the profile`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(11_000)

        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertFalse(model.stateFlow.value.paymentInProgress)
        assertEquals(ProfilePinnedAction.OpeningChat, model.stateFlow.value.pinnedAction)
    }

    @Test
    fun `a failed payment leaves the sheet dismissable`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.failure(Exception("nope"))
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        assertFalse(model.stateFlow.value.paymentInProgress)
        model.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)

        assertFalse(model.stateFlow.value.paymentSheetVisible)
    }

    @Test
    fun `a failed payment can be tried again`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.failure(Exception("nope"))
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)

        coVerify(exactly = 2) { payer.pay(any(), any(), any(), any()) }
        assertTrue(model.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
    }

    @Test
    fun `a generic payment failure is reported, a blocked one is not`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel()
        openFull(model)
        com.getcode.manager.BottomBarManager.clear()

        coEvery { payer.pay(any(), any(), any(), any()) } returns
            Result.failure(StartChattingPayer.PaymentBlocked())
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        assertTrue(com.getcode.manager.BottomBarManager.messages.value.isEmpty())

        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.failure(Exception("nope"))
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        assertEquals(1, com.getcode.manager.BottomBarManager.messages.value.size)
        com.getcode.manager.BottomBarManager.clear()
    }

    // The reducer, for the flow-shared view model that is reused across people.

    private fun reduce(state: ChatProfileViewModel.State, event: ChatProfileViewModel.Event) =
        ChatProfileViewModel.updateStateForEvent(event)(state)

    private val otherId: List<Byte> = List(16) { 3 }

    @Test
    fun `opening a different person clears everything that was the last one's`() {
        val dirty = ChatProfileViewModel.State(
            selfId = List(16) { 1 },
            participant = participant(serverJoin),
            joinDate = serverJoin,
            isFullProfileLoaded = true,
            profileSettled = true,
            dmChatId = dmChatId,
            dmExists = true,
            isBlocked = true,
            isMuted = true,
            fee = Fiat(1, CurrencyCode.USD),
            isEncrypted = true,
            paymentSheetVisible = true,
            sendProgress = com.getcode.view.LoadingSuccessState(loading = true),
        )

        val next = reduce(
            dirty,
            ChatProfileViewModel.Event.OnParticipantSet(participant(null, "Bo", otherId)),
        )

        assertEquals(otherId, (next.participant as ChatParticipant.TipUser).userId)
        assertNull(next.joinDate)
        assertFalse(next.isFullProfileLoaded)
        assertFalse(next.profileSettled)
        assertNull(next.dmChatId)
        assertFalse(next.dmExists)
        assertFalse(next.isBlocked)
        assertFalse(next.isMuted)
        assertNull(next.fee)
        assertFalse(next.isEncrypted)
        assertFalse(next.paymentSheetVisible)
        assertTrue(next.sendProgress.isIdle)
        assertEquals(dirty.selfId, next.selfId)
    }

    @Test
    fun `opening a different person keeps what they have paid for`() {
        val paid = ChatProfileViewModel.State(
            participant = participant(serverJoin),
            paidRecipients = setOf(theirId),
        )

        val next = reduce(
            paid,
            ChatProfileViewModel.Event.OnParticipantSet(participant(null, "Bo", otherId)),
        )

        assertEquals(setOf(theirId), next.paidRecipients)
    }

    @Test
    fun `opening the same person again keeps the profile settled`() {
        val settled = ChatProfileViewModel.State(
            participant = participant(serverJoin),
            joinDate = serverJoin,
            isFullProfileLoaded = true,
            profileSettled = true,
            dmExists = true,
            fee = Fiat(1, CurrencyCode.USD),
        )

        val next = reduce(
            settled,
            ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin)),
        )

        assertTrue(next.isFullProfileLoaded)
        assertTrue(next.profileSettled)
        assertEquals(serverJoin, next.joinDate)
        assertTrue(next.dmExists)
        // The server's profile is not swapped back for the cached one the host handed over.
        assertEquals(serverJoin, (next.participant as ChatParticipant.TipUser).profile.joinedAt)
    }

    @Test
    fun `a profile that arrives for the person who was left is ignored`() {
        val onBo = ChatProfileViewModel.State(participant = participant(null, "Bo", otherId))

        val next = reduce(
            onBo,
            ChatProfileViewModel.Event.ProfileLoaded(participant(serverJoin)),
        )

        assertEquals(onBo, next)
    }

    // region analytics

    private fun pinnedTapSends(expected: PinnedButton) {
        assertEquals(listOf<AnalyticsEvent>(ProfileEvents.pinnedButtonTapped(expected)), analytics.events)
    }

    @Test
    fun `tapping start chatting sends Pinned Button Tapped`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)

        pinnedTapSends(PinnedButton.START_CHATTING)
    }

    @Test
    fun `tapping open chat sends Pinned Button Tapped`() = runTest {
        members.value = listOf(mockk<ChatMember>())
        val model = viewModel()
        openFull(model)
        assertEquals(ProfilePinnedAction.OpenChat, model.stateFlow.value.pinnedAction)

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)

        pinnedTapSends(PinnedButton.OPEN_CHAT)
    }

    @Test
    fun `tapping the pinned unblock sends Pinned Button Tapped and no menu action`() = runTest {
        blocked.value = true
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)

        pinnedTapSends(PinnedButton.UNBLOCK)
    }

    @Test
    fun `tapping with no pinned button sends nothing`() = runTest {
        val model = viewModel()
        openFull(model)
        assertNull(model.stateFlow.value.pinnedAction)

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
    }

    @Test
    fun `tapping while the chat is opening sends nothing`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(1_000)
        assertEquals(ProfilePinnedAction.OpeningChat, model.stateFlow.value.pinnedAction)

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
    }

    @Test
    fun `menu Mute, Report, Block and Unblock each send Menu Action`() = runTest {
        val model = viewModel()
        openFull(model)

        listOf(
            ChatProfileAction.Mute,
            ChatProfileAction.Report,
            ChatProfileAction.Block,
            ChatProfileAction.Unblock,
        ).forEach { model.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(it)) }

        assertEquals(
            listOf<AnalyticsEvent>(
                ProfileEvents.menuAction(ProfileMenuAction.MUTE),
                ProfileEvents.menuAction(ProfileMenuAction.REPORT),
                ProfileEvents.menuAction(ProfileMenuAction.BLOCK),
                ProfileEvents.menuAction(ProfileMenuAction.UNBLOCK),
            ),
            analytics.events,
        )
    }

    @Test
    fun `menu Silence and Remove send nothing`() = runTest {
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(ChatProfileAction.Silence))
        model.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(ChatProfileAction.Remove))

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
    }

    // endregion

    // -- Message from the group tray: bound to the member it was tapped for --

    private val other: List<Byte> = List(16) { 9 }

    private fun tray(model: ChatProfileViewModel, recipient: List<Byte> = theirId) =
        model.dispatchEvent(ChatProfileViewModel.Event.MessageTapped(recipient))

    @Test
    fun `a block that lands before the tap is handled does not unblock`() = runTest {
        members.value = listOf(mockk<ChatMember>())
        // Events reach their handlers only when the scheduler runs, as on a device; state moves at once.
        val model = viewModel(StandardTestDispatcher(testScheduler))
        openFull(model)
        advanceUntilIdle()
        assertEquals(ProfilePinnedAction.OpenChat, model.stateFlow.value.pinnedAction)

        tray(model)
        blocked.value = true
        advanceUntilIdle()

        coVerify(exactly = 0) { blocklist.unblock(any()) }
        assertEquals(ProfilePinnedAction.Unblock, model.stateFlow.value.pinnedAction)
        assertNull(model.stateFlow.value.messageRecipient)
    }

    @Test
    fun `a blocked person is never unblocked by the tray`() = runTest {
        blocked.value = true
        val model = viewModel()
        openFull(model)
        assertEquals(ProfilePinnedAction.Unblock, model.stateFlow.value.pinnedAction)

        tray(model)

        coVerify(exactly = 0) { blocklist.unblock(any()) }
        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
        assertNull(model.stateFlow.value.messageRecipient)
    }

    @Test
    fun `a tap for someone else is ignored`() = runTest {
        members.value = listOf(mockk<ChatMember>())
        val model = viewModel()
        openFull(model)

        tray(model, recipient = other)

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
        assertNull(model.stateFlow.value.messageRecipient)
        coVerify(exactly = 0) { payer.mayProceed(any(), any()) }
    }

    @Test
    fun `a tap handled after the participant changed is ignored`() = runTest {
        members.value = listOf(mockk<ChatMember>())
        val model = viewModel(StandardTestDispatcher(testScheduler))
        openFull(model)
        advanceUntilIdle()

        tray(model)
        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(serverJoin, id = other), isFullProfile = true),
        )
        advanceUntilIdle()

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
        assertNull(model.stateFlow.value.messageRecipient)
        coVerify(exactly = 0) { blocklist.unblock(any()) }
    }

    @Test
    fun `an accept for another participant does not bind`() = runTest {
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.MessageAccepted(other))

        assertNull(model.stateFlow.value.messageRecipient)
    }

    @Test
    fun `an existing chat opens for the recipient and sends Pinned Button Tapped`() = runTest {
        members.value = listOf(mockk<ChatMember>())
        val model = viewModel()
        openFull(model)
        val opened = mutableListOf<ChatProfileViewModel.Event>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            model.eventFlow.collect { opened += it }
        }

        tray(model)

        pinnedTapSends(PinnedButton.OPEN_CHAT)
        assertEquals(theirId, (model.stateFlow.value.participant as ChatParticipant.TipUser).userId)
        assertTrue(opened.any { it is ChatProfileViewModel.Event.OpenChat && it.chatId == dmChatId })
        job.cancel()
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a new chat shows the fee sheet once and binds the recipient`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel()
        openFull(model)

        tray(model)

        pinnedTapSends(PinnedButton.START_CHATTING)
        assertTrue(model.stateFlow.value.paymentSheetVisible)
        assertEquals(theirId, model.stateFlow.value.messageRecipient)
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a declined gate shows no sheet and takes no payment`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.mayProceed(any(), any()) } returns false
        val model = viewModel()
        openFull(model)

        tray(model)

        assertFalse(model.stateFlow.value.paymentSheetVisible)
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
        assertTrue(model.stateFlow.value.paidRecipients.isEmpty())
    }

    @Test
    fun `rapid repeated taps open one fee sheet and pay nothing`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel(StandardTestDispatcher(testScheduler))
        openFull(model)
        advanceUntilIdle()

        repeat(5) { tray(model) }
        advanceUntilIdle()

        coVerify(exactly = 1) { payer.mayProceed(any(), any()) }
        assertEquals(1, analytics.events.size)
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `cancelling the fee sheet pays nothing and leaves the paid set alone`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel()
        openFull(model)
        tray(model)
        assertTrue(model.stateFlow.value.paymentSheetVisible)

        model.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)
        model.dispatchEvent(ChatProfileViewModel.Event.MessageHandled)

        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertNull(model.stateFlow.value.messageRecipient)
        assertTrue(model.stateFlow.value.paidRecipients.isEmpty())
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a tap while a payment is running is ignored and the paid set is kept`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } coAnswers {
            kotlinx.coroutines.awaitCancellation()
        }
        val model = viewModel()
        openFull(model)
        tray(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        assertTrue(model.stateFlow.value.paymentInProgress)
        val paid = model.stateFlow.value.paidRecipients
        val before = analytics.events.size

        tray(model)

        assertEquals(before, analytics.events.size)
        assertEquals(paid, model.stateFlow.value.paidRecipients)
        coVerify(exactly = 1) { payer.pay(any(), any(), any(), any()) }
        coVerify(exactly = 1) { payer.mayProceed(any(), any()) }
    }

    @Test
    fun `a paid chat that never shows members releases the recipient after the wait`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        tray(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting)
        advanceTimeBy(5_000)
        assertTrue(model.stateFlow.value.paymentInProgress)
        assertEquals(theirId, model.stateFlow.value.messageRecipient)

        advanceTimeBy(6_000)

        assertFalse(model.stateFlow.value.paymentInProgress)
        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertNull(model.stateFlow.value.messageRecipient)
        assertTrue(theirId in model.stateFlow.value.paidRecipients)
    }

    @Test
    fun `a gate that declines without a route releases the recipient`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.mayProceed(any(), any()) } returns false
        val model = viewModel()
        openFull(model)

        tray(model)

        assertNull(model.stateFlow.value.messageRecipient)
        assertFalse(model.stateFlow.value.paymentSheetVisible)
    }

    @Test
    fun `a gate that routes keeps the recipient for the group to hand the route over`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.mayProceed(any(), any()) } coAnswers {
            firstArg<() -> Unit>().invoke()
            false
        }
        coEvery { payer.depositRoute() } returns AppRoute.Token.Discovery
        val model = viewModel()
        openFull(model)
        val seen = mutableListOf<ChatProfileViewModel.Event>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            model.eventFlow.collect { seen += it }
        }

        tray(model)

        assertEquals(theirId, model.stateFlow.value.messageRecipient)
        val route = seen.filterIsInstance<ChatProfileViewModel.Event.OpenScreen>().single()
        assertEquals(AppRoute.Token.Discovery, route.route)
        assertEquals(AppRoute.Token.Discovery, groupMessageRoute(route, model.stateFlow.value))
        job.cancel()
    }

    @Test
    fun `an add money gate with no route to show releases the recipient`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.mayProceed(any(), any()) } coAnswers {
            firstArg<() -> Unit>().invoke()
            false
        }
        coEvery { payer.depositRoute() } returns null
        val model = viewModel()
        openFull(model)

        tray(model)

        assertNull(model.stateFlow.value.messageRecipient)
    }

    @Test
    fun `after a silent decline the same person's profile events are not the group's`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.mayProceed(any(), any()) } returns false
        val model = viewModel()
        openFull(model)
        tray(model)

        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(serverJoin), isFullProfile = true),
        )

        val state = model.stateFlow.value
        assertNull(groupMessageRoute(ChatProfileViewModel.Event.OpenChat(dmChatId), state))
        assertNull(groupMessageRoute(ChatProfileViewModel.Event.OpenScreen(AppRoute.Token.Discovery), state))
        assertFalse(groupMessageSheetState(state).paymentSheetVisible)
    }

    @Test
    fun `a route is the group's only for the person the recipient names`() {
        val base = ChatProfileViewModel.State(participant = participant(serverJoin), profileSettled = true)
        val open = ChatProfileViewModel.Event.OpenChat(dmChatId)

        assertEquals(
            AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(dmChatId)),
            groupMessageRoute(open, base.copy(messageRecipient = theirId)),
        )
        assertNull(groupMessageRoute(open, base.copy(messageRecipient = other)))
        assertNull(groupMessageRoute(open, base))
        assertTrue(groupMessageSheetState(base.copy(paymentSheetVisible = true, messageRecipient = theirId)).paymentSheetVisible)
        assertFalse(groupMessageSheetState(base.copy(paymentSheetVisible = true, messageRecipient = other)).paymentSheetVisible)
    }

    @Test
    fun `a fee confirmed for someone the screen no longer holds pays nothing`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel(StandardTestDispatcher(testScheduler))
        openFull(model)
        advanceUntilIdle()
        tray(model)
        advanceUntilIdle()
        assertTrue(model.stateFlow.value.paymentSheetVisible)

        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(serverJoin, id = other), isFullProfile = true),
        )
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmMessage(theirId))
        advanceUntilIdle()

        assertNull(model.stateFlow.value.messageRecipient)
        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertTrue(model.stateFlow.value.paidRecipients.isEmpty())
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a block that lands after the sheet opened closes it and pays nothing`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val model = viewModel(StandardTestDispatcher(testScheduler))
        openFull(model)
        advanceUntilIdle()
        tray(model)
        advanceUntilIdle()
        assertTrue(model.stateFlow.value.paymentSheetVisible)

        blocked.value = true
        advanceUntilIdle()
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmMessage(theirId))
        advanceUntilIdle()

        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertNull(model.stateFlow.value.messageRecipient)
        assertTrue(model.stateFlow.value.paidRecipients.isEmpty())
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
        coVerify(exactly = 0) { blocklist.unblock(any()) }
    }

    @Test
    fun `a late block does not cut a payment that is already out`() {
        val state = ChatProfileViewModel.State(
            participant = participant(serverJoin),
            profileSettled = true,
            fee = Fiat(1, CurrencyCode.USD),
            paymentSheetVisible = true,
            paymentInProgress = true,
            messageRecipient = theirId,
            paidRecipients = setOf(theirId),
        )

        val next = reduce(state, ChatProfileViewModel.Event.BlockedChanged(true))

        assertTrue(next.paymentSheetVisible)
        assertTrue(next.paymentInProgress)
        assertEquals(theirId, next.messageRecipient)
    }

    @Test
    fun `a fee confirmed for the person the sheet was opened for pays once`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val model = viewModel()
        openFull(model)
        tray(model)

        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmMessage(theirId))
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmMessage(theirId))

        coVerify(exactly = 1) { payer.pay(any(), any(), any(), any()) }
        assertTrue(theirId in model.stateFlow.value.paidRecipients)
    }

    @Test
    fun `message intent follows the pinned action and nothing else`() {
        val base = ChatProfileViewModel.State(participant = participant(serverJoin), profileSettled = true)
        val open = base.copy(dmExists = true)
        val start = base.copy(fee = Fiat(1, CurrencyCode.USD))
        assertEquals(ProfilePinnedAction.OpenChat, open.pinnedAction)
        assertIs<ProfilePinnedAction.StartChatting>(start.pinnedAction)

        assertEquals(MessageIntent.OpenChat, messageIntent(theirId, open))
        assertEquals(MessageIntent.StartChatting, messageIntent(theirId, start))
        // Not the person the tap was for.
        assertNull(messageIntent(other, open))
        // Blocked: the pinned action is Unblock, which Message never runs.
        assertNull(messageIntent(theirId, open.copy(isBlocked = true)))
        // Unresolved, or the chat is opening.
        assertNull(messageIntent(theirId, base))
        assertNull(messageIntent(theirId, base.copy(paidRecipients = setOf(theirId))))
        // Something already in flight.
        assertNull(messageIntent(theirId, start.copy(paymentSheetVisible = true)))
        assertNull(messageIntent(theirId, start.copy(paymentInProgress = true)))
    }
}
