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
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.TokenWithBalance
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A group opened from its feed row starts its speaker check from the row's rules and creator,
 * without waiting for the stored metadata, which on a device reaches the screen only after the
 * open's main-thread work. The stored metadata still runs after the row and replaces its answer
 * when it disagrees. A DM is never started from its row: the welcome DM's `never` rule is read
 * from the stored metadata only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSpeakerCheckSeedTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatId = ChatId(UUID.randomUUID().bytes)
    private val viewerId: ID = List(16) { 7 }
    private val someoneElse: ID = List(16) { 9 }
    private val staffOnly = ChatRules(listener = emptyList(), speaker = listOf(ChatRuleRequirement.Staff))
    private val creatorOnly = ChatRules(listener = emptyList(), speaker = listOf(ChatRuleRequirement.Creator))
    private val neverSpeaks = ChatRules(listener = emptyList(), speaker = listOf(ChatRuleRequirement.Never))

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
    private val contactCoordinator = mockk<ContactCoordinator>(relaxed = true) {
        every { lookupContact(any()) } returns Result.failure(NoSuchElementException())
        coEvery { lookupContactByDmChatId(any()) } returns null
    }

    /** The stored metadata. It emits nothing unless a test emits into it. */
    private val stored = MutableSharedFlow<ChatMembership?>()

    @Before
    fun setUp() {
        BottomBarManager.clear()
        every { userManager.accountCluster } returns mockk<AccountCluster>(relaxed = true)
        every { userManager.accountId } returns viewerId
        every { exchange.preferredRate } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(null)
        every { tipPaymentDelegate.startChattingFee(any()) } returns flowOf(null)
        coEvery { chatCoordinator.hydrateChat(chatId) } returns ChatHydration.Stored
        every { chatCoordinator.observeMessages(chatId) } returns flowOf(emptyList())
        every { chatCoordinator.observeMetadata(chatId) } returns stored

        every { tokenCoordinator.tokenBalances } returns flowOf(emptyList())
        every { userFlags.resolvedFlags } returns MutableStateFlow(flags)
        every { exchange.observeRates() } returns flowOf(emptyMap())
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun row(
        rules: ChatRules?,
        type: ChatType = ChatType.GROUP,
        creator: ID? = null,
    ): ChatMetadata = mockk(relaxed = true) {
        every { this@mockk.chatId } returns this@ChatSpeakerCheckSeedTest.chatId
        every { this@mockk.type } returns type
        every { this@mockk.rules } returns rules
        every { this@mockk.creator } returns creator
    }

    /** Opens [chatId] the way a tap on its chat-list row does, with [feedRow] in the feed. */
    private fun openFromFeed(feedRow: ChatMetadata): ChatViewModel {
        every { chatCoordinator.state } returns MutableStateFlow(ChatState(feed = listOf(feedRow)))
        return chatViewModel(
            dispatcher = mainCoroutineRule.dispatcher,
            identifier = ChatIdentifier.ByChatId(chatId),
            chatCoordinator = chatCoordinator,
            contactCoordinator = contactCoordinator,
            tokenCoordinator = tokenCoordinator,
            userFlags = userFlags,
            tipPaymentDelegate = tipPaymentDelegate,
            transactionController = transactionController,
            exchange = exchange,
            userManager = userManager,
        )
    }

    @Test
    fun `a group whose row has no rules resolves its speaker check without the stored metadata`() = runTest {
        val viewModel = openFromFeed(row(rules = null))
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved, "the speaker check waited on the stored metadata")
        assertNull(state.speakerBlock)
        assertTrue(state.composerRevealed)
    }

    @Test
    fun `a group whose row has requirements is checked against the row without the stored metadata`() = runTest {
        val viewModel = openFromFeed(row(rules = staffOnly))
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved, "the speaker check waited on the stored metadata")
        assertEquals(ChatRuleRequirement.Staff, state.speakerBlock)
        // Answered, so the hold ends without its timeout.
        assertTrue(state.composerRevealed)
        advanceTimeBy(ChatViewModel.SPEAKER_CHECK_WAIT * 2)
        runCurrent()
        assertFalse(viewModel.stateFlow.value.speakerCheckTimedOut)
    }

    @Test
    fun `a creator rule is checked against the creator on the row`() = runTest {
        val viewModel = openFromFeed(row(rules = creatorOnly, creator = viewerId))
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved, "the speaker check waited on the stored metadata")
        assertNull(state.speakerBlock, "the viewer made this group, so the creator rule is met")
    }

    @Test
    fun `a creator rule blocks a viewer who is not the creator on the row`() = runTest {
        val viewModel = openFromFeed(row(rules = creatorOnly, creator = someoneElse))
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved, "the speaker check waited on the stored metadata")
        assertEquals(ChatRuleRequirement.Creator, state.speakerBlock)
    }

    @Test
    fun `stored requirements the row lacked put the gate in place once their check answers`() = runTest {
        val balances = MutableSharedFlow<List<TokenWithBalance>>()
        every { tokenCoordinator.tokenBalances } returns balances
        val viewModel = openFromFeed(row(rules = null))
        runCurrent()
        assertTrue(viewModel.stateFlow.value.speakerBlockResolved)

        stored.emit(ChatMembership(row(rules = staffOnly), isMember = true))
        runCurrent()

        // The row's answer stands until the stored rules' check answers: the composer stays up,
        // with nothing blocking it. The hold does not come back for an answer already given.
        val waiting = viewModel.stateFlow.value
        assertEquals(staffOnly, (waiting.subject as? ChatSubject.Group)?.rules)
        assertTrue(waiting.speakerBlockResolved)
        assertNull(waiting.speakerBlock)
        assertTrue(waiting.composerRevealed)

        balances.emit(emptyList())
        runCurrent()

        assertEquals(ChatRuleRequirement.Staff, viewModel.stateFlow.value.speakerBlock)
    }

    @Test
    fun `stored metadata without the row's requirements clears the block`() = runTest {
        val viewModel = openFromFeed(row(rules = staffOnly))
        runCurrent()
        assertEquals(ChatRuleRequirement.Staff, viewModel.stateFlow.value.speakerBlock)

        stored.emit(ChatMembership(row(rules = null), isMember = true))
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved)
        assertNull(state.speakerBlock)
        assertTrue(state.canSpeak)
    }

    @Test
    fun `a DM waits on the stored metadata even when its row is in the feed`() = runTest {
        val viewModel = openFromFeed(row(rules = null, type = ChatType.TIP_DM))
        runCurrent()

        assertFalse(viewModel.stateFlow.value.speakerBlockResolved, "a DM's row started the speaker check")
    }

    @Test
    fun `the welcome DM's never rule still blocks from the stored metadata`() = runTest {
        val viewModel = openFromFeed(row(rules = null, type = ChatType.TIP_DM))
        runCurrent()
        assertFalse(viewModel.stateFlow.value.speakerBlockResolved)

        stored.emit(ChatMembership(row(rules = neverSpeaks, type = ChatType.TIP_DM), isMember = true))
        runCurrent()

        val state = viewModel.stateFlow.value
        assertTrue(state.speakerBlockResolved)
        assertEquals(ChatRuleRequirement.Never, state.speakerBlock)
    }
}
