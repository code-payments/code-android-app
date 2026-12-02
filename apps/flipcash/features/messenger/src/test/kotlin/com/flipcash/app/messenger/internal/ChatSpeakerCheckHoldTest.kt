package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.FieldOverride
import com.flipcash.app.userflags.ResolvedFlag
import com.flipcash.app.userflags.ResolvedUserFlags
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.ChatRules
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatHydration
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.chat.ChatState
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.TokenWithBalance
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * A group with speaker rules holds its composer hidden, with its space kept, until the speaker
 * check answers, so a member the rules keep from speaking never sees the composer before the gate.
 * The hold is bounded: each await in the check is made to never answer in turn, and the composer
 * still shows at [ChatViewModel.SPEAKER_CHECK_WAIT].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSpeakerCheckHoldTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatId = ChatId(UUID.randomUUID().bytes)
    private val staffOnly = ChatRules(listener = emptyList(), speaker = listOf(ChatRuleRequirement.Staff))

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("no pins in this test"))
        coEvery { sampleChatters(any()) } returns Result.failure(IllegalStateException("not sampled"))
        every { observeMediaSendProgress() } returns emptyFlow()
        every { transcriptCatchUps() } returns MutableSharedFlow()
    }
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val userFlags = mockk<UserFlagsCoordinator>(relaxed = true)
    private val tipPaymentDelegate = mockk<TipPaymentDelegate>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)

    private val flags = mockk<ResolvedUserFlags>(relaxed = true) {
        every { isStaff } returns ResolvedFlag(serverValue = false, override = FieldOverride.None)
        every { messageEditWindow } returns ResolvedFlag(serverValue = null, override = FieldOverride.None)
        every { messageDeleteWindow } returns ResolvedFlag(serverValue = null, override = FieldOverride.None)
    }
    // Not a contact DM: no device contact owns this chat.
    private val contactCoordinator = mockk<ContactCoordinator>(relaxed = true) {
        every { lookupContact(any()) } returns Result.failure(NoSuchElementException())
        coEvery { lookupContactByDmChatId(any()) } returns null
    }

    @Before
    fun setUp() {
        BottomBarManager.clear()
        every { userManager.accountCluster } returns mockk<AccountCluster>(relaxed = true)
        every { exchange.preferredRate } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(null)
        every { tipPaymentDelegate.startChattingFee(any()) } returns flowOf(null)
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored
        every { chatCoordinator.observeMessages(chatId) } returns flowOf(emptyList())

        // Every await in the speaker check answers; each test silences one of them.
        every { chatCoordinator.observeMetadata(chatId) } returns flowOf(ChatMembership(group(staffOnly), isMember = true))
        every { tokenCoordinator.tokenBalances } returns flowOf(emptyList())
        every { userFlags.resolvedFlags } returns MutableStateFlow(flags)
        every { exchange.observeRates() } returns flowOf(emptyMap())
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun group(rules: ChatRules?): ChatMetadata = mockk(relaxed = true) {
        every { this@mockk.chatId } returns this@ChatSpeakerCheckHoldTest.chatId
        every { type } returns ChatType.GROUP
        every { this@mockk.rules } returns rules
        every { creator } returns null
    }

    private fun openGroup(identifier: ChatIdentifier? = null): ChatViewModel {
        val viewModel = chatViewModel(
            dispatcher = mainCoroutineRule.dispatcher,
            identifier = identifier,
            chatCoordinator = chatCoordinator,
            contactCoordinator = contactCoordinator,
            tokenCoordinator = tokenCoordinator,
            userFlags = userFlags,
            tipPaymentDelegate = tipPaymentDelegate,
            transactionController = transactionController,
            exchange = exchange,
            userManager = userManager,
        )
        if (identifier == null) {
            viewModel.dispatchEvent(ChatViewModel.Event.OnChatOpened(ChatIdentifier.ByChatId(chatId)))
        }
        return viewModel
    }

    /** Hidden until the last instant of the wait, shown at it, and the check still unanswered. */
    private fun TestScope.assertHeldUntilTheWait(viewModel: ChatViewModel) {
        runCurrent()
        val opened = viewModel.stateFlow.value
        assertEquals(ChatType.GROUP, opened.chatType)
        assertEquals(staffOnly, opened.groupRules)
        assertFalse(opened.composerRevealed, "the composer showed before the speaker check")

        advanceTimeBy(ChatViewModel.SPEAKER_CHECK_WAIT - 1.milliseconds)
        runCurrent()
        assertFalse(viewModel.stateFlow.value.composerRevealed, "the composer showed before the wait ran out")

        advanceTimeBy(1.milliseconds)
        runCurrent()
        val after = viewModel.stateFlow.value
        assertTrue(after.composerRevealed, "the composer stayed hidden past the wait")
        assertFalse(after.speakerBlockResolved)
    }

    @Test
    fun `the composer shows as soon as the speaker check answers`() = runTest {
        val viewModel = openGroup()
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved)
        assertEquals(ChatRuleRequirement.Staff, state.speakerBlock)
        assertTrue(state.composerRevealed)

        advanceTimeBy(ChatViewModel.SPEAKER_CHECK_WAIT * 2)
        runCurrent()
        assertFalse(viewModel.stateFlow.value.speakerCheckTimedOut)
    }

    @Test
    fun `a group whose rules hold no requirement shows the composer without the speaker check`() = runTest {
        val empty = ChatRules(listener = emptyList(), speaker = emptyList())
        every { chatCoordinator.observeMetadata(chatId) } returns flowOf(ChatMembership(group(empty), isMember = true))
        every { tokenCoordinator.tokenBalances } returns MutableSharedFlow()

        val viewModel = openGroup()
        runCurrent()

        val state = viewModel.stateFlow.value
        assertEquals(empty, state.groupRules)
        assertFalse(state.speakerBlockResolved)
        assertTrue(state.composerRevealed)
    }

    @Test
    fun `the composer shows at the wait when the stored metadata never answers`() = runTest {
        // Drawn from the feed row, as a group the viewer is in opens; Room never emits.
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = listOf(group(staffOnly))))
        every { chatCoordinator.observeMetadata(chatId) } returns MutableSharedFlow()

        assertHeldUntilTheWait(openGroup(ChatIdentifier.ByChatId(chatId)))
    }

    @Test
    fun `the composer shows at the wait when balances never hydrate`() = runTest {
        every { tokenCoordinator.tokenBalances } returns MutableSharedFlow()

        assertHeldUntilTheWait(openGroup())
    }

    @Test
    fun `the composer shows at the wait when the staff flag never arrives`() = runTest {
        every { userFlags.resolvedFlags } returns mockk<StateFlow<ResolvedUserFlags>>(relaxed = true) {
            every { value } returns flags
            coEvery { collect(any()) } coAnswers { awaitCancellation() }
        }

        assertHeldUntilTheWait(openGroup())
    }

    @Test
    fun `the composer shows at the wait when rates never arrive`() = runTest {
        every { exchange.observeRates() } returns MutableSharedFlow()

        assertHeldUntilTheWait(openGroup())
    }

    @Test
    fun `the composer shows at the wait when the balance flow ends without a value`() = runTest {
        every { tokenCoordinator.tokenBalances } returns emptyFlow()

        assertHeldUntilTheWait(openGroup())
    }

    @Test
    fun `a block that lands after the wait still puts the gate in place`() = runTest {
        val balances = MutableSharedFlow<List<TokenWithBalance>>()
        every { tokenCoordinator.tokenBalances } returns balances
        val viewModel = openGroup()
        assertHeldUntilTheWait(viewModel)

        balances.emit(emptyList())
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved)
        assertEquals(ChatRuleRequirement.Staff, state.speakerBlock)
    }

    private val ChatViewModel.State.groupRules: ChatRules?
        get() = (subject as? ChatSubject.Group)?.rules
}
