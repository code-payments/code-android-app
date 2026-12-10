package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.opencode.model.core.bytes
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/**
 * The read pointer moves to the newest message the viewer has seen, and only a read the server
 * took counts as made: one that failed is sent again the next time its message is reported.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatReadPointerTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val chatId = ChatId(UUID.randomUUID().bytes)

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        every { observeMediaSendProgress() } returns emptyFlow()
        coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("none"))
        coEvery { sampleChatters(any()) } returns Result.failure(IllegalStateException("none"))
        coEvery { advanceReadPointer(any(), any()) } returns Result.success(Unit)
    }

    private fun opened() = chatViewModel(dispatcher = dispatcher, chatCoordinator = chatCoordinator).also {
        it.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
    }

    @Test
    fun `a read that failed is sent again when its message is reported again`() = runTest(dispatcher) {
        coEvery { chatCoordinator.advanceReadPointer(chatId, 5L) } returnsMany listOf(Result.failure(IllegalStateException("offline")), Result.success(Unit))
        val viewModel = opened()
        advanceUntilIdle()

        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(5L))
        advanceUntilIdle()
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(5L))
        advanceUntilIdle()
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(5L))
        advanceUntilIdle()

        coVerify(exactly = 2) { chatCoordinator.advanceReadPointer(chatId, 5L) }
    }

    @Test
    fun `a message at or below one read or being read is not sent`() = runTest(dispatcher) {
        val taken = CompletableDeferred<Result<Unit>>()
        coEvery { chatCoordinator.advanceReadPointer(chatId, 7L) } coAnswers { taken.await() }
        val viewModel = opened()
        advanceUntilIdle()

        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(7L))
        advanceUntilIdle()
        // Scrolling back while the read is in flight shows older messages; moving back to them
        // would undo the stored pointer.
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(6L))
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(7L))
        advanceUntilIdle()
        taken.complete(Result.success(Unit))
        advanceUntilIdle()
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(6L))
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(7L))
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.advanceReadPointer(chatId, 7L) }
        coVerify(exactly = 0) { chatCoordinator.advanceReadPointer(chatId, 6L) }
    }

    @Test
    fun `after a failed read any report sends the newest message seen, never an older one`() = runTest(dispatcher) {
        coEvery { chatCoordinator.advanceReadPointer(chatId, 7L) } returnsMany listOf(Result.failure(IllegalStateException("offline")), Result.success(Unit))
        val viewModel = opened()
        advanceUntilIdle()

        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(7L))
        advanceUntilIdle()
        // Scrolled up a row: 7 is already stored on the device, so 6 would move the pointer back.
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(6L))
        advanceUntilIdle()

        coVerify(exactly = 2) { chatCoordinator.advanceReadPointer(chatId, 7L) }
        coVerify(exactly = 0) { chatCoordinator.advanceReadPointer(chatId, 6L) }
    }
}
