package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraft
import com.flipcash.shared.chat.ChatDraftReply
import com.flipcash.shared.chat.ChatDraftSnippet
import com.flipcash.shared.chat.ChatDraftStore
import com.flipcash.shared.chat.ChatHydration
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.Rate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/**
 * A chat's draft loads from the database after the screen opens, so the composer is live while the
 * read is in flight. The draft fills only a composer nothing has been put into since it opened.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatDraftRestoreTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatId = ChatId(UUID.randomUUID().bytes)
    private val openChat = ChatViewModel.Event.OnChatOpened(ChatIdentifier.ByChatId(chatId))

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("no pins in this test"))
        every { observeMediaSendProgress() } returns emptyFlow()
        every { transcriptCatchUps() } returns MutableSharedFlow()
        coEvery { hydrateChat(any()) } returns ChatHydration.Absent
    }
    private val contactCoordinator = mockk<ContactCoordinator>(relaxed = true)
    private val tipPaymentDelegate = mockk<TipPaymentDelegate>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)

    /** The draft store's read, held open until the test completes it. */
    private val storedDraft = CompletableDeferred<ChatDraft?>()
    private val chatDraftStore = mockk<ChatDraftStore>(relaxed = true) {
        coEvery { load(chatId) } coAnswers { storedDraft.await() }
    }

    private val draft = ChatDraft(
        text = "left here last time",
        replyTarget = ChatDraftReply(
            messageId = 7,
            authorName = "Ada",
            snippet = ChatDraftSnippet.Text("see you at five"),
        ),
        savedAt = 0,
    )

    @Before
    fun setUp() {
        BottomBarManager.clear()

        every { userManager.accountCluster } returns mockk<AccountCluster>(relaxed = true)
        every { exchange.preferredRate } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(null)
        every { tipPaymentDelegate.startChattingFee(any()) } returns flowOf(null)
        every { chatCoordinator.observeMetadata(chatId) } returns flowOf(null)
        coEvery { contactCoordinator.lookupContactByDmChatId(any()) } returns null
        coEvery { chatCoordinator.sampleChatters(any()) } returns Result.failure(Exception("offline"))
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun createViewModel(): ChatViewModel = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        contactCoordinator = contactCoordinator,
        tipPaymentDelegate = tipPaymentDelegate,
        transactionController = transactionController,
        exchange = exchange,
        userManager = userManager,
        chatDraftStore = chatDraftStore,
    )

    private val ChatViewModel.composerText get() = stateFlow.value.chatInputState.text.toString()

    @Test
    fun `a draft that loads after the viewer has typed leaves their text alone`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        runCurrent()

        viewModel.stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd("typed while it loaded")
        storedDraft.complete(draft)
        runCurrent()

        assertEquals("typed while it loaded", viewModel.composerText)
        // The draft's reply goes with its text, so neither comes back.
        assertNull(viewModel.stateFlow.value.replyingTo)
    }

    @Test
    fun `a draft that loads after the viewer picked a reply leaves their reply alone`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        runCurrent()

        val picked = ChatDraftReply(
            messageId = 42,
            authorName = "Grace",
            snippet = ChatDraftSnippet.Text("chosen while it loaded"),
        ).toChatQuote()
        viewModel.dispatchEvent(ChatViewModel.Event.ReplyToMessage(picked))
        storedDraft.complete(draft)
        runCurrent()

        assertEquals("", viewModel.composerText)
        assertEquals(42L, viewModel.stateFlow.value.replyingTo?.messageId)
    }

    @Test
    fun `a draft fills a composer nothing was typed into`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatchEvent(openChat)
        runCurrent()

        storedDraft.complete(draft)
        runCurrent()

        assertEquals("left here last time", viewModel.composerText)
        assertEquals(7L, viewModel.stateFlow.value.replyingTo?.messageId)
    }
}
