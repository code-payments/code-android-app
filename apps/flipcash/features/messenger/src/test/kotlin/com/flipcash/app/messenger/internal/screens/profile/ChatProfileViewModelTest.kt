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
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.opencode.model.financial.Fiat
import app.cash.turbine.test
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertIs
import com.flipcash.services.models.UserProfile
import com.flipcash.services.user.UserManager
import com.getcode.util.resources.ResourceHelper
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
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Instant

/** A person's profile, DM state and actions. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatProfileViewModelTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val theirId: List<Byte> = List(16) { 2 }
    private val cachedJoin = Instant.fromEpochSeconds(1_700_000_000)
    private val serverJoin = Instant.fromEpochSeconds(1_710_000_000)

    private val profiles = mockk<ProfileController>()
    private val e2eePolicy = mockk<E2eePolicy>()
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
        every { claim(any()) } returns true
        every { observeHeld() } returns flowOf(emptySet())
    }

    private val analytics = RecordingAnalytics()

    private fun viewModel() = ChatProfileViewModel(
        contactCoordinator = mockk<ContactCoordinator>(relaxed = true),
        userManager = userManager,
        featureFlags = mockk<FeatureFlagController>(relaxed = true),
        blocklist = blocklist,
        profiles = profiles,
        dispatchers = TestDispatcherProvider(mainCoroutineRule.dispatcher),
        resources = mockk<ResourceHelper>(relaxed = true),
        chatCoordinator = chatCoordinator,
        tipPaymentDelegate = tipPaymentDelegate,
        e2eePolicy = e2eePolicy,
        startChattingPayer = payer,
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

    /** Slides the fee sheet as a person would: it opens if it is down, then the offer it drew is confirmed. */
    private fun ChatProfileViewModel.confirm() {
        if (!stateFlow.value.paymentSheetVisible) dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        stateFlow.value.paymentOffer?.let { dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(it)) }
    }

    @Test
    fun `a slide for the person the profile has since left pays no one`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        val sallys = assertNotNull(model.stateFlow.value.paymentOffer)

        // Bob's profile, with his own sheet up, takes the slide that was made on Sally's.
        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(
                participant(serverJoin, displayName = "Bob", id = List(16) { 3 }),
                isFullProfile = true,
            )
        )
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        assertTrue(model.stateFlow.value.paymentSheetVisible)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(sallys))
        advanceTimeBy(1_000)
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }

        // Back on Sally at the same fee: her sheet is a new opening, so the old slide still pays no one.
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        assertTrue(model.stateFlow.value.paymentSheetVisible)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(sallys))
        advanceTimeBy(1_000)

        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
        assertFalse(model.stateFlow.value.paymentInProgress)
    }

    @Test
    fun `a slide on a fee that has since changed pays nothing`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        val atOneDollar = assertNotNull(model.stateFlow.value.paymentOffer)

        fee.value = Fiat(2, CurrencyCode.USD)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(atOneDollar))
        advanceTimeBy(1_000)
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }

        // The sheet redrawn at the new fee pays that fee.
        val atTwoDollars = assertNotNull(model.stateFlow.value.paymentOffer)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(atTwoDollars))
        advanceTimeBy(1_000)
        coVerify(exactly = 1) { payer.pay(theirId, Fiat(2, CurrencyCode.USD), any(), any()) }
        coVerify(exactly = 1) { payer.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a slide on a dismissed sheet pays nothing, even once the sheet reopens`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.success(dmChatId)
        val model = viewModel()
        openFull(model)
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        val offer = assertNotNull(model.stateFlow.value.paymentOffer)

        // The slide lands while the sheet is sliding away.
        model.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(offer))
        advanceTimeBy(1_000)
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }

        // Same person, same fee, but a new opening of the sheet.
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        assertTrue(model.stateFlow.value.paymentSheetVisible)
        model.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(offer))
        advanceTimeBy(1_000)
        coVerify(exactly = 0) { payer.pay(any(), any(), any(), any()) }
        assertFalse(model.stateFlow.value.paymentInProgress)
    }

    @Test
    fun `a chat's cached participant is refreshed once`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns
            Result.success(participant(serverJoin).profile)
        val model = viewModel()

        model.dispatchEvent(ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin)))

        assertEquals(serverJoin, (model.stateFlow.value.participant as ChatParticipant.TipUser).profile.joinedAt)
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

    @Test
    fun `only an existing unblocked DM offers mute and only an encrypted one offers encryption`() = runTest {
        val deadline = MuteState.Until(Instant.fromEpochSeconds(2_000_000_000))
        val dm = ChatMetadata(
            chatId = dmChatId,
            type = ChatType.TIP_DM,
            members = emptyList(),
            lastMessage = null,
            lastActivity = serverJoin,
            viewerState = ViewerState(mute = deadline),
        )
        val metadata = MutableStateFlow(ChatMembership(dm, isMember = true))
        every { chatCoordinator.observeMetadata(dmChatId) } returns metadata
        every { e2eePolicy.shouldEncrypt(dm) } returns true
        val model = viewModel()
        openFull(model)

        // The id and metadata can arrive before membership confirms the DM.
        val basic = listOf(ChatProfileAction.Report, ChatProfileAction.Block)
        assertNull(model.stateFlow.value.muteChatId)
        assertEquals(basic, model.stateFlow.value.menuItems())

        members.value = listOf(mockk<ChatMember>())
        assertEquals(dmChatId, model.stateFlow.value.muteChatId)
        assertTrue(model.stateFlow.value.viewerStateResolved)
        assertEquals(deadline, model.stateFlow.value.viewerState?.mute)
        assertEquals(listOf(ChatProfileAction.Encryption) + basic, model.stateFlow.value.menuItems())

        blocked.value = true
        assertNull(model.stateFlow.value.muteChatId)
        assertEquals(listOf(ChatProfileAction.Report, ChatProfileAction.Unblock), model.stateFlow.value.menuItems())

        blocked.value = false
        val unmuted = dm.copy(viewerState = null)
        every { e2eePolicy.shouldEncrypt(unmuted) } returns false
        metadata.value = ChatMembership(unmuted, isMember = true)
        assertEquals(dmChatId, model.stateFlow.value.muteChatId)
        assertNull(model.stateFlow.value.viewerState)
        assertTrue(model.stateFlow.value.viewerStateResolved)
        assertEquals(basic, model.stateFlow.value.menuItems())
    }

    @Test
    fun `a failed fetch keeps the cached participant`() = runTest {
        coEvery { profiles.getProfileForUser(theirId) } returns Result.failure(Exception("offline"))
        val model = viewModel()

        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(cachedJoin, displayName = "Cached"))
        )

        assertEquals("Cached", model.stateFlow.value.participant?.name)
        assertEquals(cachedJoin, (model.stateFlow.value.participant as ChatParticipant.TipUser).profile.joinedAt)
    }

    @Test
    fun `a freshly fetched profile keeps its join date without fetching again`() = runTest {
        val model = viewModel()

        model.dispatchEvent(
            ChatProfileViewModel.Event.OnParticipantSet(participant(serverJoin), isFullProfile = true)
        )

        assertEquals(serverJoin, (model.stateFlow.value.participant as ChatParticipant.TipUser).profile.joinedAt)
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
            model.confirm()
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

        model.confirm()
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

        model.confirm()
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

        model.confirm()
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

        model.confirm()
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

        model.confirm()
        advanceTimeBy(1_000)
        // The sheet's own show and dismiss both reset the sheet's progress; neither may reopen payment.
        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        model.confirm()
        model.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)
        model.confirm()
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

        model.confirm()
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
        model.confirm()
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
        model.confirm()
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

        model.confirm()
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

        model.confirm()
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

        model.confirm()
        model.confirm()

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
        model.confirm()
        assertTrue(com.getcode.manager.BottomBarManager.messages.value.isEmpty())

        coEvery { payer.pay(any(), any(), any(), any()) } returns Result.failure(Exception("nope"))
        model.confirm()
        assertEquals(1, com.getcode.manager.BottomBarManager.messages.value.size)
        com.getcode.manager.BottomBarManager.clear()
    }

    // A flow-shared view model can move to another person while a tap is still resolving.

    private fun openOther(model: ChatProfileViewModel) = model.dispatchEvent(
        ChatProfileViewModel.Event.OnParticipantSet(
            participant(serverJoin, displayName = "Bob", id = otherId),
            isFullProfile = true,
        ),
    )

    @Test
    fun `a gate that clears after moving to someone else opens nothing for them`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val gate = CompletableDeferred<Unit>()
        coEvery { payer.mayProceed(any(), any(), any()) } coAnswers {
            gate.await()
            firstArg<() -> Unit>().invoke()
            true
        }
        val model = viewModel()
        openFull(model)
        val seen = mutableListOf<ChatProfileViewModel.Event>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { model.eventFlow.toList(seen) }

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)
        openOther(model)
        gate.complete(Unit)

        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertTrue(seen.none { it is ChatProfileViewModel.Event.PresentDepositOptions })
        coVerify(exactly = 0) { payer.depositRoute() }
        job.cancel()
    }

    @Test
    fun `a payment that lands after moving to someone else leaves their sheet alone`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val paid = CompletableDeferred<Unit>()
        coEvery { payer.pay(any(), any(), any(), any()) } coAnswers {
            paid.await()
            Result.success(dmChatId)
        }
        val model = viewModel()
        openFull(model)
        model.confirm()

        openOther(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        paid.complete(Unit)
        advanceTimeBy(11_000)

        val state = model.stateFlow.value
        assertTrue(state.paymentSheetVisible)
        assertTrue(state.sendProgress.isIdle)
        assertTrue(state.pinnedAction is ProfilePinnedAction.StartChatting)
        coVerify(exactly = 1) { payer.pay(theirId, any(), any(), any()) }
    }

    @Test
    fun `a failed payment for the last person does not unlock the next person's payment`() = runTest {
        fee.value = Fiat(1, CurrencyCode.USD)
        val firstFails = CompletableDeferred<Unit>()
        val secondLands = CompletableDeferred<Unit>()
        coEvery { payer.pay(any(), any(), any(), any()) } coAnswers {
            if (firstArg<List<Byte>>() == theirId) {
                firstFails.await()
                Result.failure(Exception("nope"))
            } else {
                secondLands.await()
                Result.success(dmChatId)
            }
        }
        val model = viewModel()
        openFull(model)
        com.getcode.manager.BottomBarManager.clear()
        model.confirm()

        openOther(model)
        model.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        model.confirm()
        firstFails.complete(Unit)
        model.dispatchEvent(ChatProfileViewModel.Event.DismissPaymentSheet)

        val state = model.stateFlow.value
        assertTrue(state.paymentInProgress)
        assertTrue(state.paymentSheetVisible)
        assertTrue(state.sendProgress.loading)
        // The failed one may be tried again once its profile is back.
        assertFalse(theirId in state.paidRecipients)
        assertTrue(otherId in state.paidRecipients)
        secondLands.complete(Unit)
        advanceTimeBy(11_000)
        com.getcode.manager.BottomBarManager.clear()
    }

    @Test
    fun `a fee that arrives for the person who was left does not price the next`() {
        val bob = participant(serverJoin, displayName = "Bob", id = otherId)
        val state = ChatProfileViewModel.State(participant = bob, profileSettled = true)

        val stale = reduce(state, ChatProfileViewModel.Event.FeeLoaded(Fiat(5, CurrencyCode.USD), theirId))
        val current = reduce(state, ChatProfileViewModel.Event.FeeLoaded(Fiat(1, CurrencyCode.USD), otherId))

        assertNull(stale.fee)
        assertEquals(Fiat(1, CurrencyCode.USD), current.fee)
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
            isFullProfileLoaded = true,
            profileSettled = true,
            dmChatId = dmChatId,
            dmExists = true,
            isBlocked = true,
            viewerStateResolved = true,
            viewerState = ViewerState(mute = MuteState.Forever),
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
        assertFalse(next.isFullProfileLoaded)
        assertFalse(next.profileSettled)
        assertNull(next.dmChatId)
        assertFalse(next.dmExists)
        assertFalse(next.isBlocked)
        assertFalse(next.viewerStateResolved)
        assertNull(next.viewerState)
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
        model.confirm()
        advanceTimeBy(1_000)
        assertEquals(ProfilePinnedAction.OpeningChat, model.stateFlow.value.pinnedAction)

        model.dispatchEvent(ChatProfileViewModel.Event.PinnedActionTapped)

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
    }

    @Test
    fun `menu Report, Block and Unblock each send Menu Action`() = runTest {
        val model = viewModel()
        openFull(model)

        listOf(
            ChatProfileAction.Report,
            ChatProfileAction.Block,
            ChatProfileAction.Unblock,
        ).forEach { model.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(it)) }

        assertEquals(
            listOf<AnalyticsEvent>(
                ProfileEvents.menuAction(ProfileMenuAction.REPORT),
                ProfileEvents.menuAction(ProfileMenuAction.BLOCK),
                ProfileEvents.menuAction(ProfileMenuAction.UNBLOCK),
            ),
            analytics.events,
        )
    }

    @Test
    fun `menu Encryption, Silence and Remove send nothing`() = runTest {
        val model = viewModel()
        openFull(model)

        model.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(ChatProfileAction.Encryption))
        model.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(ChatProfileAction.Silence))
        model.dispatchEvent(ChatProfileViewModel.Event.MenuActionPicked(ChatProfileAction.Remove))

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
    }

    // endregion
}
