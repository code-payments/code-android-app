package com.flipcash.app.messenger.internal

import android.content.ClipboardManager
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.analytics.ChatKind
import com.flipcash.analytics.PropertyValue
import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.DMSendEvents
import com.flipcash.analytics.events.GroupSendEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.messenger.internal.screens.components.MoneyMenuAction
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.contacts.DeviceContact
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.messenger.internal.link.LinkCardClassifier
import com.flipcash.app.messenger.internal.link.LinkCardResolver
import com.flipcash.app.session.CashLinkClaims
import com.flipcash.app.session.ChatCashLinks
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraftStore
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.payments.ContactPaymentDelegate
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.financial.Limits
import com.getcode.opencode.model.financial.SendLimit
import com.flipcash.app.messenger.internal.groupsend.GroupSendState
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.shared.payments.group.GroupSendPaymentDelegate
import com.getcode.opencode.model.financial.CurrencyCode
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A group has no participant to pay, so its send goes through [ChatCashLinks] rather than the
 * contact or tip delegates. What the link carries and when it is cancelled is
 * `ChatCashLinkDelegateTest`'s; this pins the routing and the event it reports.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatGroupCashLinkTest {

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
    private val chatCashLinks = mockk<ChatCashLinks>(relaxed = true)
    private val groupSendPayments = mockk<GroupSendPaymentDelegate>(relaxed = true)
    private val viewerId: ID = UUID.randomUUID().bytes
    private val roster: List<ChatMember> = List(12) { member(UUID.randomUUID().bytes) }
    private val chatDraftStore = mockk<ChatDraftStore>(relaxed = true)

    private val owner = mockk<AccountCluster>(relaxed = true)
    private val token = mockk<Token>(relaxed = true)
    private val chatId = ChatId(UUID.randomUUID().bytes)
    private val groupSendIntentId = PublicKey(List(32) { 0xbe.toByte() })
    private val amount = Fiat(5.0)
    private val verifiedFiat = VerifiedFiat(LocalFiat(Fiat(5.0), Fiat(5.0)))

    @Before
    fun setUp() {
        BottomBarManager.clear()

        every { userManager.accountCluster } returns owner
        every { userManager.accountId } returns viewerId
        coEvery { chatCoordinator.generateChatId(any()) } returns Result.success(chatId)
        coEvery {
            groupSendPayments.send(any(), any(), any(), any(), any())
        } returns Result.success(groupSendIntentId)
        every { exchange.preferredRate } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(
            Limits(
                sinceDate = 0L,
                fetchDate = 0L,
                sendLimits = mapOf(CurrencyCode.USD to SendLimit(1000.0, 1000.0, 1000.0)),
                amountUsdTransactedSinceConsumption = Fiat.Zero,
            )
        )
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(999.0)
        coEvery { tokenCoordinator.hasGiveableBalance(any()) } returns true
        coEvery { tokenCoordinator.getTokenMetadata(any()) } returns Result.failure(RuntimeException())
        every { tokenCoordinator.observeTokenCache() } returns flowOf(emptyMap())
        every { tipPaymentDelegate.startChattingFee(any()) } returns flowOf(null)
        coEvery {
            verifiedFiatCalculator.compute(any(), any(), any(), any(), any())
        } returns Result.success(verifiedFiat)
        coEvery {
            contactCoordinator.resolve(any())
        } returns Result.success(mockk<PublicKey>(relaxed = true))
        coEvery { chatCashLinks.sendToChat(any(), any(), any(), any()) } returns Result.success(Unit)
        coEvery {
            contactPaymentDelegate.send(any(), any(), any(), any(), any())
        } returns Result.success(Unit)
        coEvery {
            tipPaymentDelegate.send(any(), any(), any(), any(), any(), any())
        } returns Result.success(null)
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
        chatCashLinks = chatCashLinks,
        groupSendPayments = groupSendPayments,
        chatDraftStore = chatDraftStore,
    )

    private fun member(id: ID) = ChatMember(id, mockk<UserProfile>(relaxed = true), emptyList())

    private fun ChatViewModel.openGroup(isPrivate: Boolean = false) {
        dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        dispatchEvent(
            ChatViewModel.Event.OnGroupResolved(
                ChatMembership(
                    metadata = mockk<ChatMetadata>(relaxed = true) {
                        every { this@mockk.chatId } returns this@ChatGroupCashLinkTest.chatId
                        every { rules } returns null
                        every { this@mockk.isPrivate } returns isPrivate
                    },
                    isMember = true,
                )
            )
        )
    }

    private fun TestScope.recordEvents(vm: ChatViewModel): List<ChatViewModel.Event> {
        val events = mutableListOf<ChatViewModel.Event>()
        backgroundScope.launch(mainCoroutineRule.dispatcher) { vm.eventFlow.toList(events) }
        return events
    }

    private fun text(value: String) = PropertyValue.Text(value)

    @Test
    fun `send cash in a group opens amount entry`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        val events = recordEvents(vm)
        vm.openGroup()

        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
        advanceUntilIdle()

        assertTrue(events.any { it is ChatViewModel.Event.NavigateToAmountEntry })
    }

    @Test
    fun `a private group's cash button offers Send Money or Request Money`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        val events = recordEvents(vm)
        vm.openGroup(isPrivate = true)

        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
        advanceUntilIdle()

        assertTrue(ChatViewModel.Event.ShowMoneyMenu in events)
        assertTrue(BottomBarManager.messages.value.isEmpty())
        assertTrue(events.none { it is ChatViewModel.Event.NavigateToAmountEntry })

        vm.dispatchEvent(MoneyMenuAction.Request.event)
        advanceUntilIdle()

        assertTrue(ChatViewModel.Event.NavigateToRequestMoney in events)
        // Asking for money spends nothing, so it skips the balance gate.
        coVerify(exactly = 0) { startChattingPayer.mayProceed(any(), any()) }
    }

    @Test
    fun `private group Send stops at the balance gate when declined`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { startChattingPayer.mayProceed(any(), any()) } returns false
        val vm = createViewModel()
        val events = recordEvents(vm)
        vm.openGroup(isPrivate = true)
        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
        advanceUntilIdle()
        vm.dispatchEvent(MoneyMenuAction.Send.event)
        advanceUntilIdle()

        coVerify(exactly = 1) { startChattingPayer.mayProceed(any(), any()) }
        assertTrue(events.none { it is ChatViewModel.Event.NavigateToAmountEntry })
    }

    @Test
    fun `contact cash opens amount entry directly`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        val events = recordEvents(vm)
        vm.openContactChat()
        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
        advanceUntilIdle()

        assertFalse(ChatViewModel.Event.ShowMoneyMenu in events)
        assertTrue(ChatViewModel.Event.NavigateToAmountEntry(toMembers = false) in events)
    }

    @Test
    fun `an encrypted tip DM offers Request Money or Send Money only when its seal can be built`() =
        runTest(mainCoroutineRule.dispatcher) {
            val peerId: ID = UUID.randomUUID().bytes
            coEvery { chatCoordinator.canSealDm(chatId) } returns true

            val vm = createViewModel()
            val events = recordEvents(vm)
            vm.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
            vm.dispatchEvent(ChatViewModel.Event.OnTipDmDetected)
            vm.dispatchEvent(ChatViewModel.Event.OnTipUserResolved(peerId, mockk<UserProfile>(relaxed = true)))
            vm.dispatchEvent(ChatViewModel.Event.OnEncryptionResolved(true))

            vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
            advanceUntilIdle()

            val sheet = BottomBarManager.messages.value.single()
            assertEquals(listOf("money_action_request", "money_action_send"), sheet.actions.map { it.testTag })
            assertTrue(events.none { it is ChatViewModel.Event.NavigateToAmountEntry })

            // Without a seal, "$" falls back to the tip send path instead of creating an unsendable request.
            BottomBarManager.clear()
            coEvery { chatCoordinator.canSealDm(chatId) } returns false
            vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
            advanceUntilIdle()

            assertTrue(BottomBarManager.messages.value.isEmpty())
            assertTrue(events.any { it is ChatViewModel.Event.NavigateToAmountEntry })
        }

    @Test
    fun `a group send posts a cash link and reports it`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        val events = recordEvents(vm)
        vm.openGroup()

        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCashLinks.sendToChat(chatId, verifiedFiat, token, owner) }
        coVerify(exactly = 0) { contactPaymentDelegate.send(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { tipPaymentDelegate.send(any(), any(), any(), any(), any(), any()) }
        assertTrue(events.any { it is ChatViewModel.Event.SendComplete })

        val event = analytics.events.single { it.name == "Send Cash Link" }
        assertEquals(text(AnalyticsState.SUCCESS.value), event.properties["State"])
        assertEquals(text("Posted to group chat"), event.properties["Cash Link Choice"])
        assertTrue(analytics.events.none { it.name == "Sent Cash" || it.name == "Sent Tip" })
        assertTrue(analytics.events.none { it.name == "DM Send: Sent" || it.name == "Group Send: Sent" })
    }

    @Test
    fun `a failed group send reports State Failure with an Error`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery {
            chatCashLinks.sendToChat(any(), any(), any(), any())
        } returns Result.failure(RuntimeException("offline"))

        val vm = createViewModel()
        val events = recordEvents(vm)
        vm.openGroup()

        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()

        assertTrue(events.none { it is ChatViewModel.Event.SendComplete })
        val event = analytics.events.single { it.name == "Send Cash Link" }
        assertEquals(text(AnalyticsState.FAILURE.value), event.properties["State"])
        assertTrue(event.properties.containsKey("Error"))
    }

    @Test
    fun `a contact send still pays the contact`() = runTest(mainCoroutineRule.dispatcher) {
        val contact = DeviceContact(
            e164 = "+15551234567",
            androidContactId = 1L,
            displayName = "Ada Lovelace",
            photoUri = null,
            displayNumber = "(555) 123-4567",
        )

        val vm = createViewModel()
        vm.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        vm.dispatchEvent(ChatViewModel.Event.OnContactFound(contact))
        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()

        coVerify(exactly = 1) { contactPaymentDelegate.send(contact, chatId, verifiedFiat, token, any()) }
        coVerify(exactly = 0) { chatCashLinks.sendToChat(any(), any(), any(), any()) }
        assertEquals(1, analytics.events.count { it.name == "Sent Cash" })
        assertTrue(analytics.events.none { it.name == "Send Cash Link" })
    }

    @Test
    fun `a tip send still pays the user`() = runTest(mainCoroutineRule.dispatcher) {
        val userId: ID = UUID.randomUUID().bytes

        val vm = createViewModel()
        vm.dispatchEvent(ChatViewModel.Event.OnTipUserResolved(userId, mockk<UserProfile>(relaxed = true)))
        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()

        coVerify(exactly = 1) { tipPaymentDelegate.send(userId, verifiedFiat, token, any(), any(), any()) }
        coVerify(exactly = 0) { chatCashLinks.sendToChat(any(), any(), any(), any()) }
        assertTrue(analytics.events.none { it.name == "Send Cash Link" })
    }

    /** A private group with [roster] and the viewer in it, on Select People with [total] entered. */
    private fun TestScope.selectingPeople(vm: ChatViewModel, total: Double) {
        vm.openGroup(isPrivate = true)
        vm.dispatchEvent(ChatViewModel.Event.OnMembersResolved(listOf(member(viewerId)) + roster))
        enterAmount(vm, total)
        vm.dispatchEvent(ChatViewModel.Event.OnConfirmRequested)
        advanceUntilIdle()
    }

    /** Opens the amount sheet, after which the keypad holds [total] dollars. */
    private fun TestScope.enterAmount(vm: ChatViewModel, total: Double) {
        vm.dispatchEvent(ChatViewModel.Event.TokenUpdated(token))
        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
        advanceUntilIdle()
        if (vm.stateFlow.value.sendsToMembers) {
            vm.dispatchEvent(MoneyMenuAction.Send.event)
            advanceUntilIdle()
        }
        vm.amountDelegate.onCurrencyChanged(Currency(code = "USD", name = "US Dollar"))
        vm.amountDelegate.setAmount(total)
    }

    private fun ChatViewModel.check(count: Int) = roster.take(count).forEach {
        dispatchEvent(ChatViewModel.Event.OnGroupSendMemberToggled(it.userId))
    }

    @Test
    fun `a public group's amount goes straight to a cash link`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        vm.openGroup(isPrivate = false)
        enterAmount(vm, 5.0)
        vm.dispatchEvent(ChatViewModel.Event.OnConfirmRequested)
        advanceUntilIdle()

        assertNull(vm.stateFlow.value.groupSend)
        coVerify(exactly = 1) { chatCashLinks.sendToChat(chatId, any(), token, owner) }
        coVerify(exactly = 0) { groupSendPayments.send(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a private group's amount moves on to Select People without the viewer`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        selectingPeople(vm, total = 2.0)
        advanceUntilIdle()

        val state = vm.stateFlow.value
        assertEquals(GroupSendState.Stage.People, state.groupSend?.stage)
        assertEquals(Fiat(2.0), state.groupSend?.amount)
        assertEquals(roster.map { it.userId }, state.groupSendCandidates.map { it.userId })
        coVerify(exactly = 0) { chatCashLinks.sendToChat(any(), any(), any(), any()) }
    }

    @Test
    fun `an 11th check shows the cap and keeps ten`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        selectingPeople(vm, total = 20.0)
        vm.check(11)
        advanceUntilIdle()

        assertEquals(roster.take(10).map { it.userId }, vm.stateFlow.value.groupSend?.selected)
        assertEquals(1, BottomBarManager.messages.value.size)
    }

    @Test
    fun `the swipe pays each checked member the amount entered, in the order they were checked`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        val events = recordEvents(vm)
        selectingPeople(vm, total = 2.0)
        roster.take(6).reversed().forEach {
            vm.dispatchEvent(ChatViewModel.Event.OnGroupSendMemberToggled(it.userId))
        }
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendPeopleConfirmed)
        assertEquals(GroupSendState.Stage.Confirm, vm.stateFlow.value.groupSend?.stage)

        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            groupSendPayments.send(
                chatId = chatId,
                recipients = roster.take(6).reversed().map { it.userId },
                amount = Fiat(2.0),
                token = token,
                source = any(),
            )
        }
        coVerify(exactly = 0) { chatCashLinks.sendToChat(any(), any(), any(), any()) }
        assertTrue(events.any { it is ChatViewModel.Event.SendComplete })
    }

    @Test
    fun `a group send total above the balance passes the amount step and stops at confirm`() = runTest(mainCoroutineRule.dispatcher) {
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(1.0)
        val vm = createViewModel()
        selectingPeople(vm, total = 5.0)

        // The amount step does not check the balance: it moves on to Select People.
        assertEquals(GroupSendState.Stage.People, vm.stateFlow.value.groupSend?.stage)
        verify(exactly = 0) { startChattingPayer.presentInsufficientBalance(any()) }

        vm.check(2)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendPeopleConfirmed)
        assertEquals(GroupSendState.Stage.Confirm, vm.stateFlow.value.groupSend?.stage)

        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        advanceUntilIdle()

        verify(exactly = 1) { startChattingPayer.presentInsufficientBalance(any()) }
        coVerify(exactly = 0) { groupSendPayments.send(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a group send has no hint or ceiling on the amount step`() = runTest(mainCoroutineRule.dispatcher) {
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(1.0)
        val vm = createViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.amountDelegate.config.collect { } }
        vm.openGroup(isPrivate = true)
        enterAmount(vm, 5.0)
        advanceUntilIdle()
        val hint = vm.amountDelegate.config.value.hint
        assertEquals(com.flipcash.shared.amountentry.AmountEntryHint.None, hint)
        assertTrue(vm.amountDelegate.config.value.canConfirm)
    }

    @Test
    fun `the total is the amount times the people checked and the sender is not listed`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        selectingPeople(vm, total = 3.0)
        vm.check(2)

        val groupSend = vm.stateFlow.value.groupSend
        assertEquals(Fiat(6.0), groupSend?.total)
        assertTrue(vm.stateFlow.value.groupSendCandidates.none { it.userId == viewerId })
    }

    @Test
    fun `nobody checked does not move on to confirm`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        selectingPeople(vm, total = 1.0)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendPeopleConfirmed)
        advanceUntilIdle()

        assertEquals(GroupSendState.Stage.People, vm.stateFlow.value.groupSend?.stage)
    }

    @Test
    fun `the balance is checked against the total, not the amount each`() = runTest(mainCoroutineRule.dispatcher) {
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(5.0)
        val vm = createViewModel()
        selectingPeople(vm, total = 3.0)
        vm.check(2)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendPeopleConfirmed)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        advanceUntilIdle()

        verify(exactly = 1) { startChattingPayer.presentInsufficientBalance(any()) }
        coVerify(exactly = 0) { groupSendPayments.send(any(), any(), any(), any(), any()) }
    }

    // The swipe control re-arms about 200 ms after it confirms, so a second confirm can reach the
    // view model while the first send is still in flight. The handlers have to hold on their own.

    private val contact = DeviceContact(
        e164 = "+15551234567",
        androidContactId = 1L,
        displayName = "Ada Lovelace",
        photoUri = null,
        displayNumber = "(555) 123-4567",
    )

    private fun ChatViewModel.openContactChat() {
        dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        dispatchEvent(ChatViewModel.Event.OnContactFound(contact))
    }

    private fun holdContactSend(): CompletableDeferred<Result<Unit>> =
        CompletableDeferred<Result<Unit>>().also { gate ->
            coEvery {
                contactPaymentDelegate.send(any(), any(), any(), any(), any())
            } coAnswers { gate.await() }
        }

    private fun holdGroupSend(): CompletableDeferred<Result<PublicKey>> =
        CompletableDeferred<Result<PublicKey>>().also { gate ->
            coEvery {
                groupSendPayments.send(any(), any(), any(), any(), any())
            } coAnswers { gate.await() }
        }

    /** A private group on its confirm sheet with [people] checked, ready for the swipe. */
    private fun TestScope.confirming(vm: ChatViewModel, people: Int) {
        selectingPeople(vm, total = 2.0)
        vm.check(people)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendPeopleConfirmed)
    }

    @Test
    fun `a second contact send while the first is in flight does not pay twice`() = runTest(mainCoroutineRule.dispatcher) {
        val gate = holdContactSend()
        val vm = createViewModel()
        vm.openContactChat()

        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()
        gate.complete(Result.success(Unit))
        advanceUntilIdle()

        coVerify(exactly = 1) { contactPaymentDelegate.send(any(), any(), any(), any(), any()) }
        assertEquals(1, analytics.events.count { it.name == "Sent Cash" })
    }

    @Test
    fun `a contact send after the first one failed goes through`() = runTest(mainCoroutineRule.dispatcher) {
        val gate = holdContactSend()
        val vm = createViewModel()
        vm.openContactChat()

        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        gate.complete(Result.failure(RuntimeException("offline")))
        advanceUntilIdle()
        assertTrue(vm.stateFlow.value.sendProgress.isIdle)

        coEvery {
            contactPaymentDelegate.send(any(), any(), any(), any(), any())
        } returns Result.success(Unit)
        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()

        coVerify(exactly = 2) { contactPaymentDelegate.send(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a contact send after the first one completed goes through`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        val events = recordEvents(vm)
        vm.openContactChat()

        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()
        assertTrue(events.any { it is ChatViewModel.Event.SendComplete })

        // The next "$" opens amount entry, which is what starts a fresh send.
        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)
        advanceUntilIdle()
        vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
        advanceUntilIdle()

        coVerify(exactly = 2) { contactPaymentDelegate.send(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a second group swipe while the first is in flight does not pay twice`() = runTest(mainCoroutineRule.dispatcher) {
        val gate = holdGroupSend()
        val vm = createViewModel()
        confirming(vm, people = 2)

        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        advanceUntilIdle()
        gate.complete(Result.success(groupSendIntentId))
        advanceUntilIdle()

        coVerify(exactly = 1) { groupSendPayments.send(any(), any(), any(), any(), any()) }
        assertEquals(1, analytics.events.count { it.name == "Sent Cash" })
    }

    @Test
    fun `a group swipe after the first one failed goes through`() = runTest(mainCoroutineRule.dispatcher) {
        val gate = holdGroupSend()
        val vm = createViewModel()
        confirming(vm, people = 2)

        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        gate.complete(Result.failure(RuntimeException("offline")))
        advanceUntilIdle()
        assertTrue(vm.stateFlow.value.sendProgress.isIdle)
        BottomBarManager.clear()

        coEvery {
            groupSendPayments.send(any(), any(), any(), any(), any())
        } returns Result.success(groupSendIntentId)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        advanceUntilIdle()

        coVerify(exactly = 2) { groupSendPayments.send(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a successful group send emits Sent Cash, Group Send Sent, and one Recipient Paid per member`() =
        runTest(mainCoroutineRule.dispatcher) {
            val vm = createViewModel()
            confirming(vm, people = 2)
            val selected = vm.stateFlow.value.groupSend!!.selected
            val perPerson = vm.stateFlow.value.groupSend!!.amount!!
            val total = vm.stateFlow.value.groupSend!!.total!!
            analytics.events.clear()

            vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
            advanceUntilIdle()

            assertEquals(
                listOf(
                    TransferEvents.sentCash(AnalyticsState.SUCCESS, total.analytics, null, SendContext.GROUP_SEND, 2),
                    GroupSendEvents.sent(
                        recipientCount = 2,
                        groupSendId = groupSendIntentId.analyticsId,
                        chatId = chatId.analyticsId,
                        chat = ChatKind.PRIVATE_GROUP,
                        state = AnalyticsState.SUCCESS,
                        amount = total.analytics,
                        error = null,
                    ),
                    GroupSendEvents.recipientPaid(
                        recipientId = selected[0].analyticsId,
                        groupSendId = groupSendIntentId.analyticsId,
                        chatId = chatId.analyticsId,
                        amount = perPerson.analytics,
                    ),
                    GroupSendEvents.recipientPaid(
                        recipientId = selected[1].analyticsId,
                        groupSendId = groupSendIntentId.analyticsId,
                        chatId = chatId.analyticsId,
                        amount = perPerson.analytics,
                    ),
                ),
                analytics.events,
            )
        }

    @Test
    fun `a failed group send emits Group Send Sent without Group Send ID and zero Recipient Paid`() =
        runTest(mainCoroutineRule.dispatcher) {
            coEvery {
                groupSendPayments.send(any(), any(), any(), any(), any())
            } returns Result.failure(RuntimeException("network down"))
            val vm = createViewModel()
            confirming(vm, people = 2)
            val total = vm.stateFlow.value.groupSend!!.total!!
            analytics.events.clear()

            vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
            advanceUntilIdle()

            assertEquals(
                listOf(
                    TransferEvents.sentCash(AnalyticsState.FAILURE, total.analytics, "network down", SendContext.GROUP_SEND, 2),
                    GroupSendEvents.sent(
                        recipientCount = 2,
                        groupSendId = null,
                        chatId = chatId.analyticsId,
                        chat = ChatKind.PRIVATE_GROUP,
                        state = AnalyticsState.FAILURE,
                        amount = total.analytics,
                        error = "network down",
                    ),
                ),
                analytics.events,
            )
            assertTrue(analytics.events.none { it.name == "Group Send: Recipient Paid" })
        }

    @Test
    fun `group send pre-send blocks emit neither Group Send Sent nor Recipient Paid`() =
        runTest(mainCoroutineRule.dispatcher) {
            for (cause in listOf(
                com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError.AmountBelowMinimum(),
                com.flipcash.shared.payments.group.GroupSendInsufficientBalance(),
            )) {
                coEvery {
                    groupSendPayments.send(any(), any(), any(), any(), any())
                } returns Result.failure(cause)
                val vm = createViewModel()
                confirming(vm, people = 2)
                analytics.events.clear()

                vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
                advanceUntilIdle()

                assertTrue(analytics.events.isEmpty(), "expected no events for $cause, got ${analytics.events}")
            }
        }

    @Test
    fun `a tip DM send emits DM Send Sent alongside Sent Cash while contact and group cash link do not`() =
        runTest(mainCoroutineRule.dispatcher) {
            val peerId = listOf<Byte>(0x01, 0xff.toByte())
            coEvery {
                tipPaymentDelegate.send(any(), any(), any(), any(), any(), any())
            } returns Result.success(chatId)
            val vm = createViewModel()
            vm.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
            vm.dispatchEvent(ChatViewModel.Event.OnTipUserResolved(peerId, mockk(relaxed = true)))
            analytics.events.clear()

            vm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
            advanceUntilIdle()

            assertEquals(
                listOf(
                    TransferEvents.sentCash(AnalyticsState.SUCCESS, verifiedFiat.localFiat.analytics, null, SendContext.DIRECT),
                    DMSendEvents.sent(
                        recipientId = peerId.analyticsId,
                        chatId = chatId.analyticsId,
                        sendBack = false,
                        state = AnalyticsState.SUCCESS,
                        amount = verifiedFiat.localFiat.analytics,
                        error = null,
                    ),
                ),
                analytics.events,
            )

            // Contact DM must NOT emit DM Send: Sent.
            analytics.events.clear()
            val contactVm = createViewModel()
            contactVm.openContactChat()
            contactVm.dispatchEvent(ChatViewModel.Event.OnSendRequested(amount, token))
            advanceUntilIdle()
            assertTrue(analytics.events.none { it.name == "DM Send: Sent" })
        }

    @Test
    fun `a group swipe after the first one completed goes through`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        confirming(vm, people = 2)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        advanceUntilIdle()
        assertTrue(vm.stateFlow.value.sendProgress.success)

        // The next "$" starts a fresh group send: amount, people, confirm, swipe.
        enterAmount(vm, 2.0)
        vm.dispatchEvent(ChatViewModel.Event.OnConfirmRequested)
        advanceUntilIdle()
        vm.check(2)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendPeopleConfirmed)
        vm.dispatchEvent(ChatViewModel.Event.OnGroupSendRequested)
        advanceUntilIdle()

        coVerify(exactly = 2) { groupSendPayments.send(any(), any(), any(), any(), any()) }
    }
}
