package com.flipcash.app.messenger.internal

import android.content.ClipboardManager
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.GroupGateFunding
import com.flipcash.analytics.GroupInviteSheetSource
import com.flipcash.analytics.PropertyValue
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.persistence.sources.UserProfileDataSource
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.messenger.internal.link.LinkCardClassifier
import com.flipcash.app.messenger.internal.link.LinkCardResolver
import com.flipcash.app.session.CashLinkClaims
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.features.messenger.R
import com.flipcash.services.models.JoinChatError
import com.flipcash.services.models.AdmitLobbyMemberError
import com.flipcash.services.models.DenyLobbyMemberError
import com.flipcash.services.models.LeaveChatError
import com.flipcash.services.models.chat.LobbyMember
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.ChatRules
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraftStore
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.chat.GroupAccess
import com.flipcash.shared.chat.HostLobbies
import com.flipcash.shared.payments.ContactPaymentDelegate
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.libs.emojis.reactions.EmojiCatalogLoader
import com.getcode.libs.emojis.reactions.RecentReactionsStore
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The group events the transcript sends. The member count is the roster the screen held before the
 * action, the gate is reported once per visit rather than on every re-decision, and a failed join
 * or leave carries the RPC's result name rather than the throwable's message.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatGroupAnalyticsTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("no pins in this test"))
        coEvery { sampleChatters(any()) } returns Result.failure(IllegalStateException("not sampled"))
        every { observeMediaSendProgress() } returns kotlinx.coroutines.flow.emptyFlow()
    }
    private val contactCoordinator = mockk<ContactCoordinator>(relaxed = true)
    private val contactPaymentDelegate = mockk<ContactPaymentDelegate>(relaxed = true)
    private val tipPaymentDelegate = mockk<TipPaymentDelegate>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true)
    private val startChattingPayer = mockk<StartChattingPayer>(relaxed = true) {
        // The gate is the payer's now; these tests exercise what follows it.
        coEvery { mayProceed(any(), any()) } returns true
    }
    private val userManager = mockk<UserManager>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true)
    private val analytics = RecordingAnalytics()
    private val clipboardManager = mockk<ClipboardManager>(relaxed = true)
    private val userFlags = mockk<UserFlagsCoordinator>(relaxed = true)
    private val linkCardClassifier = mockk<LinkCardClassifier>(relaxed = true)
    private val linkCardResolver = mockk<LinkCardResolver>(relaxed = true)
    private val cashLinkClaims = mockk<CashLinkClaims>(relaxed = true) {
        every { claimInFlight } returns MutableStateFlow(null)
    }
    private val chatDraftStore = mockk<ChatDraftStore>(relaxed = true)
    private val recentReactionsStore = mockk<RecentReactionsStore>(relaxed = true)
    private val emojiCatalogLoader = mockk<EmojiCatalogLoader>(relaxed = true)
    private val userProfileDataSource = mockk<UserProfileDataSource>(relaxed = true)
    private val hostLobbies = mockk<HostLobbies>(relaxed = true) { every { state } returns MutableStateFlow(emptyMap()) }

    private val chatId = ChatId(UUID.randomUUID().bytes)
    private val mint = Mint("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAaaaaaaaaaaa")
    private val gatedRules = ChatRules(
        listener = listOf(ChatRuleRequirement.MinimumBalance(Fiat(10.0), listOf(mint))),
        speaker = emptyList(),
    )

    @Before
    fun setUp() {
        BottomBarManager.clear()

        every { resources.getString(R.string.action_leaveGroup) } returns "Leave Group"
        every { resources.getString(R.string.action_leaveChat) } returns "Leave Chat"
        every { userManager.accountCluster } returns mockk<AccountCluster>(relaxed = true)
        every { exchange.preferredRate } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(null)
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(999.0)
        every { tipPaymentDelegate.startChattingFee(any()) } returns flowOf(null)
        // The gate's rule currency is looked up by mint; the name it resolves to is not under test.
        coEvery { tokenCoordinator.getTokenMetadata(any()) } returns Result.failure(RuntimeException())
        every { tokenCoordinator.observeTokenCache() } returns flowOf(emptyMap())
        coEvery {
            contactCoordinator.resolve(any())
        } returns Result.success(mockk<PublicKey>(relaxed = true))
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun createViewModel(): ChatViewModel = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        contactCoordinator = contactCoordinator,
        contactPaymentDelegate = contactPaymentDelegate,
        tipPaymentDelegate = tipPaymentDelegate,
        transactionController = transactionController,
        tokenCoordinator = tokenCoordinator,
        exchange = exchange,
        verifiedFiatCalculator = verifiedFiatCalculator,
        startChattingPayer = startChattingPayer,
        userManager = userManager,
        resources = resources,
        analytics = analytics,
        clipboardManager = clipboardManager,
        userFlags = userFlags,
        linkCardClassifier = linkCardClassifier,
        linkCardResolver = linkCardResolver,
        cashLinkClaims = cashLinkClaims,
        chatDraftStore = chatDraftStore,
        recentReactionsStore = recentReactionsStore,
        emojiCatalogLoader = emojiCatalogLoader,
        userProfileDataSource = userProfileDataSource,
        hostLobbies = hostLobbies,
    )

    private fun membership(
        isMember: Boolean,
        rules: ChatRules? = gatedRules,
        memberCount: Long = 4L,
        isPrivate: Boolean = false,
    ) =
        ChatMembership(
            metadata = mockk<ChatMetadata>(relaxed = true) {
                every { this@mockk.isPrivate } returns isPrivate
                every { this@mockk.chatId } returns this@ChatGroupAnalyticsTest.chatId
                every { this@mockk.rules } returns rules
                every { rosterSummary.memberCount } returns memberCount
            },
            isMember = isMember,
        )

    private fun ChatViewModel.openGroup(
        isMember: Boolean,
        rules: ChatRules? = gatedRules,
        isPrivate: Boolean = false,
    ) {
        dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        dispatchEvent(ChatViewModel.Event.OnGroupResolved(membership(isMember, rules, isPrivate = isPrivate)))
    }

    private fun assertLeavePrompt(label: String) {
        val prompt = BottomBarManager.messages.value.single()
        val action = prompt.actions.single()
        assertEquals(label, action.text.text)
        assertEquals(BottomBarManager.BottomBarButtonStyle.Filled, action.style)
        assertTrue(prompt.showCancel)
    }

    @Test
    fun `a private Group Info leave asks once, and cancelling sends nothing`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = createViewModel()
            vm.openGroup(isMember = true, isPrivate = true)
            advanceUntilIdle()
            vm.dispatchEvent(ChatViewModel.Event.LeavePrivateGroup)
            advanceUntilIdle()
            vm.dispatchEvent(ChatViewModel.Event.LeavePrivateGroup)
            advanceUntilIdle()

            assertLeavePrompt("Leave Group")
            val prompt = BottomBarManager.messages.value.single()
            assertEquals(BottomBarManager.BottomBarMessageType.ERROR, prompt.type)
            assertEquals(false, prompt.showClose)
            BottomBarManager.clear()
            advanceUntilIdle()
            coVerify(exactly = 0) { chatCoordinator.leave(any()) }
            assertNull(vm.stateFlow.value.privateLeave)

            // Once the first is gone, the row asks again.
            vm.dispatchEvent(ChatViewModel.Event.LeavePrivateGroup)
            advanceUntilIdle()
            assertLeavePrompt("Leave Group")
        }

    @Test
    fun `the private leave prompt is not for a public group or an outsider`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = createViewModel()
            vm.openGroup(isMember = true)
            advanceUntilIdle()
            vm.dispatchEvent(ChatViewModel.Event.LeavePrivateGroup)
            advanceUntilIdle()
            vm.openGroup(isMember = false, isPrivate = true)
            advanceUntilIdle()
            vm.dispatchEvent(ChatViewModel.Event.LeavePrivateGroup)
            advanceUntilIdle()

            assertTrue(BottomBarManager.messages.value.isEmpty())
        }

    @Test
    fun `the shipped leave prompt keeps its ordinary button`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        vm.openGroup(isMember = true)
        advanceUntilIdle()
        vm.dispatchEvent(ChatViewModel.Event.LeaveChat)
        advanceUntilIdle()

        assertLeavePrompt("Leave Chat")
        val prompt = BottomBarManager.messages.value.single()
        assertEquals(BottomBarManager.BottomBarMessageType.INFO, prompt.type)
        assertTrue(prompt.showClose)
    }

    @Test
    fun `two confirmations of a private leave make one call, pending until it answers`() =
        runTest(mainCoroutineRule.dispatcher) {
            val answer = CompletableDeferred<Result<Unit>>()
            coEvery { chatCoordinator.leave(any()) } coAnswers { answer.await() }

            val vm = createViewModel()
            vm.openGroup(isMember = true, isPrivate = true)
            advanceUntilIdle()
            vm.dispatchEvent(ChatViewModel.Event.PrivateLeaveConfirmed)
            vm.dispatchEvent(ChatViewModel.Event.PrivateLeaveConfirmed)
            advanceUntilIdle()

            assertEquals(PrivateLeave.Pending, vm.stateFlow.value.privateLeave)
            coVerify(exactly = 1) { chatCoordinator.leave(chatId) }

            answer.complete(Result.success(Unit))
            advanceUntilIdle()

            assertEquals(PrivateLeave.Succeeded, vm.stateFlow.value.privateLeave)
            coVerify(exactly = 1) { chatCoordinator.leave(chatId) }
        }

    @Test
    fun `a private leave that fails puts the joined page back and can be tried again`() =
        runTest(mainCoroutineRule.dispatcher) {
            coEvery { chatCoordinator.leave(any()) } returns
                Result.failure(LeaveChatError.Other(RuntimeException("UNAVAILABLE")))

            val vm = createViewModel()
            vm.openGroup(isMember = true, isPrivate = true)
            advanceUntilIdle()
            vm.dispatchEvent(ChatViewModel.Event.PrivateLeaveConfirmed)
            advanceUntilIdle()

            assertNull(vm.stateFlow.value.privateLeave)
            val event = analytics.events.single { it.name == "Group: Left" }
            assertEquals(text(AnalyticsState.FAILURE.value), event.properties["State"])

            coEvery { chatCoordinator.leave(any()) } returns Result.success(Unit)
            vm.dispatchEvent(ChatViewModel.Event.PrivateLeaveConfirmed)
            advanceUntilIdle()

            assertEquals(PrivateLeave.Succeeded, vm.stateFlow.value.privateLeave)
            coVerify(exactly = 2) { chatCoordinator.leave(chatId) }
        }

    private fun text(value: String) = PropertyValue.Text(value)

    @Test
    fun `the gate is reported once, with the access it first showed`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        vm.openGroup(isMember = false)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupAccessResolved(GroupAccess.Blocked(gatedRules.listener.single())))
        vm.dispatchEvent(ChatViewModel.Event.OnGroupAccessResolved(GroupAccess.Eligible))
        vm.dispatchEvent(ChatViewModel.Event.OnGroupAccessResolved(GroupAccess.Blocked(gatedRules.listener.single())))
        advanceUntilIdle()

        val event = analytics.events.single { it.name == "Group: Gate Shown" }
        assertEquals(text("Blocked"), event.properties["Access"])
        assertEquals(text(mint.base58()), event.properties["Gate Mint"])
        assertEquals(PropertyValue.Number(4.0), event.properties["Member Count"])
    }

    @Test
    fun `a member never sees the gate`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        vm.openGroup(isMember = true)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupAccessResolved(GroupAccess.Membered))
        advanceUntilIdle()

        assertTrue(analytics.events.none { it.name == "Group: Gate Shown" })
    }

    @Test
    fun `an ungated group reports the gate without a mint`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        vm.openGroup(isMember = false, rules = null)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupAccessResolved(GroupAccess.Eligible))
        advanceUntilIdle()

        val event = analytics.events.single { it.name == "Group: Gate Shown" }
        assertEquals(text("Eligible"), event.properties["Access"])
        assertNull(event.properties["Gate Mint"])
    }

    @Test
    fun `a denied Community Chat join reports the result name, the count before it and the gate mint`() =
        runTest(mainCoroutineRule.dispatcher) {
            coEvery { chatCoordinator.join(any()) } returns Result.failure(JoinChatError.RulesNotSatisfied())

            val vm = createViewModel()
            vm.openGroup(isMember = false)
            vm.dispatchEvent(ChatViewModel.Event.JoinChat)
            advanceUntilIdle()

            assertEquals(
                AnalyticsEvent(
                    "Community Chat: Joined",
                    mapOf(
                        "State" to text(AnalyticsState.FAILURE.value),
                        "Error" to text("RulesNotSatisfied"),
                        "Member Count" to PropertyValue.Number(4.0),
                        "Gate Mint" to text(mint.base58()),
                        "Chat ID" to text(chatId.analyticsId),
                    ),
                ),
                analytics.events.single { it.name == "Community Chat: Joined" },
            )
            assertTrue(analytics.events.none { it.name == "Group: Joined" })
        }

    @Test
    fun `a Community Chat join with no rules succeeds with no error and no gate mint`() =
        runTest(mainCoroutineRule.dispatcher) {
            coEvery { chatCoordinator.join(any()) } returns Result.success(Unit)

            val vm = createViewModel()
            vm.openGroup(isMember = false, rules = null)
            vm.dispatchEvent(ChatViewModel.Event.JoinChat)
            advanceUntilIdle()

            assertEquals(
                AnalyticsEvent(
                    "Community Chat: Joined",
                    mapOf(
                        "State" to text(AnalyticsState.SUCCESS.value),
                        "Member Count" to PropertyValue.Number(4.0),
                        "Chat ID" to text(chatId.analyticsId),
                    ),
                ),
                analytics.events.single { it.name == "Community Chat: Joined" },
            )
            assertTrue(analytics.events.none { it.name == "Group: Joined" })
        }

    @Test
    fun `a leave that fails in transport reports Network`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { chatCoordinator.leave(any()) } returns
            Result.failure(LeaveChatError.Other(RuntimeException("UNAVAILABLE")))

        val vm = createViewModel()
        vm.openGroup(isMember = true)
        vm.dispatchEvent(ChatViewModel.Event.LeaveConfirmed)
        advanceUntilIdle()

        val event = analytics.events.single { it.name == "Group: Left" }
        assertEquals(text(AnalyticsState.FAILURE.value), event.properties["State"])
        assertEquals(text("Network"), event.properties["Error"])
        assertEquals(PropertyValue.Number(4.0), event.properties["Member Count"])
    }

    @Test
    fun `the invite sheet, its rows, the gate buttons and the profile are each reported`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = createViewModel()
            vm.openGroup(isMember = true)
            vm.dispatchEvent(ChatViewModel.Event.InviteSheetOpened(GroupInviteSheetSource.PROFILE))
            vm.dispatchEvent(ChatViewModel.Event.InviteLinkShared)
            vm.dispatchEvent(ChatViewModel.Event.CopyInviteLink)
            vm.dispatchEvent(ChatViewModel.Event.GateFundingTapped(GroupGateFunding.BUY_TOKEN))
            vm.dispatchEvent(ChatViewModel.Event.GroupInfoOpened)
            advanceUntilIdle()

            val opened = analytics.events.single { it.name == "Group: Invite Sheet Opened" }
            assertEquals(text("Profile"), opened.properties["Source"])
            assertEquals(PropertyValue.Number(4.0), opened.properties["Member Count"])

            val shared = analytics.events.filter { it.name == "Group: Invite Shared" }
            assertEquals(
                listOf(
                    AnalyticsEvent(
                        "Group: Invite Shared",
                        mapOf("Method" to text("Share"), "Chat ID" to text(chatId.analyticsId)),
                    ),
                    AnalyticsEvent(
                        "Group: Invite Shared",
                        mapOf("Method" to text("Copy"), "Chat ID" to text(chatId.analyticsId)),
                    ),
                ),
                shared,
            )

            val funding = analytics.events.single { it.name == "Group: Gate Funding Tapped" }
            assertEquals(text("Buy Token"), funding.properties["Method"])
            assertEquals(text(mint.base58()), funding.properties["Gate Mint"])

            val info = analytics.events.single { it.name == "Group: Info Opened" }
            assertEquals(PropertyValue.Number(4.0), info.properties["Member Count"])
            assertEquals(PropertyValue.Flag(true), info.properties["Is Member"])
        }

    @Test
    fun `an invite card tapped in the transcript is followed from the chat card`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = createViewModel()
            vm.dispatchEvent(ChatViewModel.Event.InviteCardFollowed)
            advanceUntilIdle()

            val event = analytics.events.single { it.name == "Group: Invite Followed" }
            assertEquals(text("Chat Card"), event.properties["Source"])
        }

    private fun lobbyMember(): LobbyMember = mockk(relaxed = true) {
        every { userProfile.userId } returns listOf<Byte>(9)
    }

    @Test
    fun `an approved request reports Join Request Approved as a success`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { hostLobbies.approve(any(), any()) } returns Result.success(Unit)

        val vm = createViewModel()
        vm.openGroup(isMember = true)
        vm.dispatchEvent(ChatViewModel.Event.ApproveJoinRequest(lobbyMember()))
        advanceUntilIdle()

        assertEquals(
            listOf(GroupEvents.joinRequestApproved(state = AnalyticsState.SUCCESS, error = null)),
            analytics.events.filter { it.name.startsWith("Group: Join Request") },
        )
    }

    @Test
    fun `a failed approve reports the result name`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { hostLobbies.approve(any(), any()) } returns Result.failure(AdmitLobbyMemberError.Denied())

        val vm = createViewModel()
        vm.openGroup(isMember = true)
        vm.dispatchEvent(ChatViewModel.Event.ApproveJoinRequest(lobbyMember()))
        advanceUntilIdle()

        assertEquals(
            listOf(GroupEvents.joinRequestApproved(state = AnalyticsState.FAILURE, error = "Denied")),
            analytics.events.filter { it.name.startsWith("Group: Join Request") },
        )
    }

    @Test
    fun `a denied request reports Join Request Denied, and a failure carries its error`() =
        runTest(mainCoroutineRule.dispatcher) {
            coEvery { hostLobbies.deny(any(), any()) } returnsMany listOf(
                Result.success(Unit),
                Result.failure(DenyLobbyMemberError.Other(RuntimeException("UNAVAILABLE"))),
            )

            val vm = createViewModel()
            vm.openGroup(isMember = true)
            vm.dispatchEvent(ChatViewModel.Event.DenyJoinRequest(lobbyMember()))
            advanceUntilIdle()
            vm.dispatchEvent(ChatViewModel.Event.DenyJoinRequest(lobbyMember()))
            advanceUntilIdle()

            assertEquals(
                listOf(
                    GroupEvents.joinRequestDenied(state = AnalyticsState.SUCCESS, error = null),
                    GroupEvents.joinRequestDenied(state = AnalyticsState.FAILURE, error = "Network"),
                ),
                analytics.events.filter { it.name.startsWith("Group: Join Request") },
            )
        }

    @Test
    fun `a request with no user id sends nothing`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        vm.openGroup(isMember = true)
        vm.dispatchEvent(
            ChatViewModel.Event.ApproveJoinRequest(
                mockk(relaxed = true) { every { userProfile.userId } returns null }
            )
        )
        advanceUntilIdle()

        assertTrue(analytics.events.none { it.name.startsWith("Group: Join Request") })
    }
}
