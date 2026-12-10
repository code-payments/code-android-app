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
 * The read pointer moves to the newest message the viewer has seen. One read is in flight at a time,
 * and only a newer message sends another: offline, scrolling would otherwise send one per row.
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
    fun `a failed read goes again with the next newer message, not on every report`() = runTest(dispatcher) {
        coEvery { chatCoordinator.advanceReadPointer(chatId, 5L) } returns Result.failure(IllegalStateException("offline"))
        val viewModel = opened()
        advanceUntilIdle()

        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(5L))
        advanceUntilIdle()
        // Offline, scrolling over rows already seen reports them again; none of them is news.
        listOf(4L, 5L, 3L, 5L).forEach {
            viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(it))
            advanceUntilIdle()
        }
        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(6L))
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.advanceReadPointer(chatId, 5L) }
        coVerify(exactly = 1) { chatCoordinator.advanceReadPointer(chatId, 6L) }
        coVerify(exactly = 2) { chatCoordinator.advanceReadPointer(chatId, any()) }
    }

    @Test
    fun `newer messages seen during a read are sent as one read of the newest once it ends`() = runTest(dispatcher) {
        val ended = CompletableDeferred<Result<Unit>>()
        coEvery { chatCoordinator.advanceReadPointer(chatId, 7L) } coAnswers { ended.await() }
        val viewModel = opened()
        advanceUntilIdle()

        viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(7L))
        advanceUntilIdle()
        listOf(8L, 9L, 10L).forEach {
            viewModel.dispatchEvent(ChatViewModel.Event.AdvanceReadPointer(it))
            advanceUntilIdle()
        }
        coVerify(exactly = 1) { chatCoordinator.advanceReadPointer(chatId, any()) }

        ended.complete(Result.failure(IllegalStateException("offline")))
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.advanceReadPointer(chatId, 10L) }
        coVerify(exactly = 2) { chatCoordinator.advanceReadPointer(chatId, any()) }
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
}
