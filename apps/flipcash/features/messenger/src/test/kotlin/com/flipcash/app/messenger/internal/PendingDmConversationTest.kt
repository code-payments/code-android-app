package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.messenger.internal.request.PendingDmStart
import com.flipcash.services.controllers.BlocklistController
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A DM with someone the viewer has no chat with is drawn by the ordinary conversation, seeded with
 * the recipient and no chat id. These hold what makes that safe: nothing that needs a real chat runs
 * before the first send, and the first send is the one thing that creates it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingDmConversationTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val recipient: ID = List(32) { 3.toByte() }
    private val roster = ChatId(ByteArray(32) { 5 })
    private val created = ChatId(ByteArray(32) { 9 })
    private val viewer: ID = List(32) { 4.toByte() }
    private val senderProfiles = MutableSharedFlow<Map<String, UserProfile>>(replay = 1)
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } returns viewer
        every { authState } returns AuthState.Ready
    }
    private val blocklist = mockk<BlocklistCoordinator>(relaxed = true) {
        every { observeIsBlocked(any()) } returns MutableStateFlow(false)
    }
    private val blocklistController = mockk<BlocklistController>(relaxed = true) {
        coEvery { isBlocked(any()) } returns Result.success(false)
    }

    private val keys = mutableListOf<IdempotencyKey>()
    private var createFailures = 0

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        every { observeSenderProfiles() } returns senderProfiles
        every { currentSenderProfiles() } returns null
        every { observeMediaSendProgress() } returns emptyFlow()
        every { transcriptCatchUps() } returns MutableSharedFlow()
        coEvery { create(any(), capture(keys)) } coAnswers {
            if (createFailures > 0) {
                createFailures -= 1
                Result.failure(IllegalStateException("DENIED"))
            } else {
                Result.success(mockk<ChatMetadata>(relaxed = true) { every { chatId } returns created })
            }
        }
        coEvery { sendMessage(any(), any(), any(), any(), any()) } returns
            Result.success(mockk<ChatMessage>(relaxed = true))
        // No chat with the recipient yet, so the first send starts one.
        coEvery { getChatId(recipient) } returns Result.failure(IllegalStateException("NOT_FOUND"))
        coEvery { generateChatId(recipient) } returns Result.success(created)
    }

    private fun route(draft: String = "Hey") = AppRoute.Messaging.PendingDm(
        recipient = recipient,
        recipientName = "Ted",
        rosterProof = roster,
        draft = draft,
    )

    private fun viewModel(draft: String = "Hey") = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        userManager = userManager,
        blocklist = blocklist,
        blocklistController = blocklistController,
        pendingDm = route(draft),
    )

    @Test
    fun `it opens as an ordinary DM with the recipient and no chat`() {
        val state = viewModel().stateFlow.value

        assertNull(state.chatId)
        assertEquals(ChatType.TIP_DM, state.chatType)
        val subject = assertIs<ChatSubject.TipUser>(state.subject)
        assertEquals("Ted", subject.participant.profile.displayName)
        assertEquals(recipient, subject.participant.userId)
        // The title is what opens the profile, as in any DM.
        assertTrue(state.canViewProfile)
        assertEquals("Hey", state.chatInputState.text.toString())
        assertEquals(PendingDmStart.State.Idle, state.pending?.phase)
    }

    @Test
    fun `the recipient's cached profile replaces the name-only seed`() = runTest {
        val vm = viewModel()
        senderProfiles.emit(
            mapOf(
                recipient.joinToString("") { "%02x".format(it) } to
                    UserProfile.Empty.copy(displayName = "Ted Lasso", username = "ted"),
            ),
        )

        val participant = vm.stateFlow.value.participant
        assertEquals("Ted Lasso", (participant as com.flipcash.app.core.chat.ChatParticipant.TipUser).profile.displayName)
        verify { chatCoordinator.requestSenderProfile(recipient) }
        assertNull(vm.stateFlow.value.chatId)
    }

    @Test
    fun `nothing that needs a chat runs before the first send`() = runTest {
        val vm = viewModel()

        vm.dispatchEvent(ChatViewModel.Event.OnStartMessageInput)
        vm.stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd("Hey there")
        vm.dispatchEvent(ChatViewModel.Event.OnStopMessageInput)
        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)

        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.hydrateChat(any()) }
        coVerify(exactly = 0) { chatCoordinator.setActiveChatId(any()) }
        assertNull(vm.stateFlow.value.chatId)
        // The edit stays local.
        assertEquals("Hey there", vm.stateFlow.value.chatInputState.text.toString())
    }

    @Test
    fun `the first send starts the chat and then sends the text into it`() = runTest {
        val vm = viewModel(draft = "  Hey Ted  ")

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        coVerifyOrder {
            chatCoordinator.create(any(), any())
            chatCoordinator.sendMessage(created, "Hey Ted", any(), any(), true)
        }
        val pending = assertNotNull(vm.stateFlow.value.pending)
        assertEquals(PendingDmStart.State.Started, pending.phase)
        assertEquals(created, pending.startedChatId)
        assertTrue(pending.locked)
        assertFalse(vm.stateFlow.value.canSendComposer(hasText = true))
    }

    @Test
    fun `an empty composer sends nothing and starts nothing`() = runTest {
        val vm = viewModel(draft = "   ")

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        assertEquals(PendingDmStart.State.Idle, vm.stateFlow.value.pending?.phase)
    }

    @Test
    fun `a failed start keeps the draft and retries under the same key`() = runTest {
        createFailures = 1
        val vm = viewModel(draft = "Hey Ted")

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        assertTrue(vm.stateFlow.value.pending?.failed == true)
        assertEquals("Hey Ted", vm.stateFlow.value.chatInputState.text.toString())
        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        assertEquals(2, keys.size)
        assertEquals(keys[0].bytes.toList(), keys[1].bytes.toList())
        assertEquals(created, vm.stateFlow.value.pending?.startedChatId)
        coVerify(exactly = 1) { chatCoordinator.sendMessage(created, "Hey Ted", any(), any(), true) }
    }

    @Test
    fun `a second send after the start does not enqueue the text again`() = runTest {
        val vm = viewModel()

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)
        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        coVerify(exactly = 1) { chatCoordinator.create(any(), any()) }
        coVerify(exactly = 1) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `edits survive a trip to the recipient's profile and nothing starts on the way`() = runTest {
        val vm = viewModel(draft = "Hey")
        vm.stateFlow.value.chatInputState.edit { append(" Ted") }

        // What the title tap dispatches; the host pushes the profile over this entry.
        vm.dispatchEvent(
            ChatViewModel.Event.OpenScreen(
                AppRoute.Messaging.Profile(ProfileAddress.ById(recipient)),
            ),
        )

        assertEquals("Hey Ted", vm.stateFlow.value.chatInputState.text.toString())
        assertEquals(PendingDmStart.State.Idle, vm.stateFlow.value.pending?.phase)
        assertNull(vm.stateFlow.value.pending?.startedChatId)
        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a chat opened by id carries no pending state`() {
        val vm = chatViewModel(dispatcher = mainCoroutineRule.dispatcher, chatCoordinator = chatCoordinator)

        assertNull(vm.stateFlow.value.pending)
    }
}
