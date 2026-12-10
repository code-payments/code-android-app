package com.flipcash.app.tipping.internal

import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatArchiveStore
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatFeeds
import com.flipcash.shared.chat.ChatSummary
import com.flipcash.shared.chat.PaymentRequests
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.util.resources.ResourceHelper
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Instant

/**
 * A group on the chat list has its stored payment requests read before it is opened, so the open
 * doesn't hold its first paint for the read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatsViewModelRequestPreloadTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(mainDispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun chat(seed: Byte, type: ChatType) = ChatSummary(
        metadata = ChatMetadata(
            chatId = ChatId(ByteArray(16) { seed }.toList()),
            type = type,
            members = emptyList(),
            lastMessage = null,
            lastActivity = Instant.fromEpochSeconds(1_000),
            title = "Chat $seed",
            latestEventSequence = 0,
        ),
        unreadCount = 0,
    )

    private val group = chat(1, ChatType.GROUP)
    private val dm = chat(2, ChatType.CONTACT_DM)
    private val archivedGroup = chat(3, ChatType.GROUP)

    @Test
    fun `each group on the list has its stored requests read once`() = runTest(mainDispatcher) {
        val feeds = MutableStateFlow(ChatFeeds(main = listOf(group, dm), archived = listOf(archivedGroup)))
        val paymentRequests = mockk<PaymentRequests>(relaxed = true) { every { state } returns MutableStateFlow(emptyMap()) }
        val chatCoordinator = mockk<ChatCoordinator>(relaxed = true).also {
            every { it.feedWithArchived(*anyVararg()) } returns feeds
            every { it.currentFeedWithArchived(*anyVararg()) } returns null
            every { it.observeSenderProfiles() } returns flowOf(emptyMap())
        }
        ChatsViewModel(
            exchange = mockk<Exchange>(relaxed = true).also {
                every { it.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))
                every { it.observeRates() } returns flowOf(emptyMap())
            },
            chatCoordinator = chatCoordinator,
            userManager = mockk<UserManager>(relaxed = true),
            tokenCoordinator = mockk<TokenCoordinator>(relaxed = true).also {
                every { it.tokens } returns flowOf(emptyList())
                every { it.cachedTokens() } returns emptyList()
            },
            resources = mockk<ResourceHelper>(relaxed = true),
            dispatchers = TestDispatchers(testScheduler),
            archiveStore = ChatArchiveStore.None,
            lobbyRequests = mockk(relaxed = true),
            hostLobbies = mockk(relaxed = true) { every { state } returns MutableStateFlow(emptyMap()) },
            paymentRequests = paymentRequests,
            rowActions = mockk(relaxed = true),
        )
        advanceUntilIdle()

        // A new message reorders the list without adding a group.
        feeds.value = ChatFeeds(main = listOf(dm, group), archived = listOf(archivedGroup))
        advanceUntilIdle()

        coVerify(exactly = 1) { paymentRequests.hydrate(group.metadata.chatId) }
        coVerify(exactly = 0) { paymentRequests.hydrate(dm.metadata.chatId) }
        // Archived rows aren't on the Chats screen; their screen opens them one at a time.
        coVerify(exactly = 0) { paymentRequests.hydrate(archivedGroup.metadata.chatId) }
    }
}
