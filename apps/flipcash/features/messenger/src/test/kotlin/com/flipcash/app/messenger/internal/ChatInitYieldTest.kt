package com.flipcash.app.messenger.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.UnreadBoundary
import com.flipcash.app.tokens.TokenCoordinator
import com.getcode.libs.emojis.reactions.EmojiCatalog
import com.getcode.libs.emojis.reactions.EmojiCatalogLoader
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.bytes
import com.getcode.opencode.model.financial.Rate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import kotlin.coroutines.CoroutineContext

/**
 * The deferred half of [ChatViewModel]'s init must not run inside the constructor.
 *
 * `viewModelScope` runs on `Dispatchers.Main.immediate`, so a `launch` from init starts inline,
 * during the composition that builds the view model, and only a suspension hands the rest to the
 * next main-looper message. [ImmediateMain] models that: launches start inline, dispatches queue.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatInitYieldTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    private val queue = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(ImmediateMain(queue))

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `deferred init waits for the next main message while the unread boundary resolves`() = runTest(queue) {
        val chatId = ChatId(UUID.randomUUID().bytes)
        val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
            every { observeMediaSendProgress() } returns emptyFlow()
            coEvery { resolveUnreadBoundary(chatId) } returns UnreadBoundary.None
            coEvery { getPinnedMessages(any()) } returns Result.failure(IllegalStateException("none"))
            coEvery { sampleChatters(any()) } returns Result.failure(IllegalStateException("none"))
        }
        val emojiCatalogLoader = mockk<EmojiCatalogLoader>(relaxed = true) {
            coEvery { load() } returns EmojiCatalog(categories = emptyList(), entries = emptyList())
        }
        val exchange = mockk<Exchange>(relaxed = true) {
            every { preferredRate } returns Rate.oneToOne
        }
        val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
            every { observeSelectedTokenMint() } returns emptyFlow()
        }

        val viewModel = chatViewModel(
            dispatcher = queue,
            chatCoordinator = chatCoordinator,
            emojiCatalogLoader = emojiCatalogLoader,
            exchange = exchange,
            tokenCoordinator = tokenCoordinator,
        )

        // The deferred half's first step subscribes to the selected token inline, so a call here
        // means it ran inside the constructor.
        verify(exactly = 0) { tokenCoordinator.observeSelectedTokenMint() }
        coVerify(exactly = 0) { emojiCatalogLoader.load() }

        viewModel.dispatchEvent(ChatViewModel.Event.ChatFound(chatId))
        advanceUntilIdle()

        coVerify(exactly = 1) { chatCoordinator.resolveUnreadBoundary(chatId) }
        coVerify(atLeast = 1) { emojiCatalogLoader.load() }
        verify(atLeast = 1) { tokenCoordinator.observeSelectedTokenMint() }
    }

    private class ImmediateMain(private val queue: TestDispatcher) : MainCoroutineDispatcher() {
        override val immediate: MainCoroutineDispatcher get() = this
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = false
        override fun dispatch(context: CoroutineContext, block: Runnable) = queue.dispatch(context, block)
    }
}
