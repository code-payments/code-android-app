package com.flipcash.app.messenger.internal

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModelStore
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.messenger.internal.invites.mention.DefaultMentionInviteServices
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteServices
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatMembership
import com.getcode.opencode.model.core.bytes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import kotlin.coroutines.cancellation.CancellationException
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** The view model's mention invite hooks: the send, its outcome, Add More Cash and clearing. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MentionInviteWiringTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatId = ChatId(UUID.randomUUID().bytes)

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("no pins in this test"))
        coEvery { sampleChatters(any()) } returns Result.failure(IllegalStateException("no chatters in this test"))
        every { observeMediaSendProgress() } returns kotlinx.coroutines.flow.emptyFlow()
    }
    private val services = mockk<MentionInviteServices>(relaxed = true) {
        every { owner } returns listOf<Byte>(1)
        coEvery { person(any()) } returns null
    }
    private val onAddMoney = slot<() -> Unit>()
    private val factory = mockk<DefaultMentionInviteServices.Factory> {
        every { create(any(), capture(onAddMoney), any()) } returns services
    }

    private fun createViewModel(): ChatViewModel = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        mentionInviteServices = factory,
    )

    private fun ChatViewModel.openGroup() {
        dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        val metadata = mockk<ChatMetadata>(relaxed = true) {
            every { this@mockk.chatId } returns this@MentionInviteWiringTest.chatId
            every { rules } returns null
        }
        dispatchEvent(ChatViewModel.Event.OnGroupResolved(ChatMembership(metadata = metadata, isMember = true)))
    }

    private fun ChatViewModel.send(text: String) {
        stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd(text)
        dispatchEvent(ChatViewModel.Event.SendMessage)
    }

    private fun sendReturns(result: Result<ChatMessage>) {
        coEvery { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) } returns result
    }

    @Test
    fun `a delivered group message looks its mentions up`() = runTest(mainCoroutineRule.dispatcher) {
        sendReturns(Result.success(mockk(relaxed = true)))
        val vm = createViewModel()
        vm.openGroup()

        vm.send("hi @bob")
        advanceUntilIdle()

        coVerify(exactly = 1) { services.person("bob") }
    }

    @Test
    fun `a send cut off still lets go of the push ask`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) } throws
            CancellationException("left")
        val vm = createViewModel()
        vm.openGroup()

        vm.send("hi @bob")
        advanceUntilIdle()

        verifyOrder {
            services.holdPushAsk(any(), true)
            services.holdPushAsk(any(), false)
        }
    }

    @Test
    fun `a message that fails to send offers nothing`() = runTest(mainCoroutineRule.dispatcher) {
        sendReturns(Result.failure(RuntimeException("offline")))
        val vm = createViewModel()
        vm.openGroup()

        vm.send("hi @bob")
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { services.person(any()) }
    }

    @Test
    fun `Add More Cash leaves the offers`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()

        onAddMoney.captured.invoke()

        verify { services.holdPushAsk(vm.mentionInvites!!, false) }
    }

    @Test
    fun `clearing the view model closes the offers`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = createViewModel()
        val offers = vm.mentionInvites!!
        verify(exactly = 0) { services.holdPushAsk(any(), any()) }

        ViewModelStore().apply { put("chat", vm) }.clear()

        verify { services.holdPushAsk(offers, false) }
    }
}
