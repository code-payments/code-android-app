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
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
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

    private fun TestScope.viewModel(feeds: MutableStateFlow<ChatFeeds>, paymentRequests: PaymentRequests): ChatsViewModel {
        val chatCoordinator = mockk<ChatCoordinator>(relaxed = true).also {
            every { it.feedWithArchived(*anyVararg()) } returns feeds
            every { it.currentFeedWithArchived(*anyVararg()) } returns null
            every { it.observeSenderProfiles() } returns flowOf(emptyMap())
        }
        return ChatsViewModel(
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
            search = com.flipcash.app.tipping.internal.search.unusedSearchModel(),
        )
    }

    private fun paymentRequests() = mockk<PaymentRequests>(relaxed = true) { every { state } returns MutableStateFlow(emptyMap()) }

    @Test
    fun `each group on the list has its stored requests read once`() = runTest(mainDispatcher) {
        val feeds = MutableStateFlow(ChatFeeds(main = listOf(group, dm), archived = listOf(archivedGroup)))
        val paymentRequests = paymentRequests()
        viewModel(feeds, paymentRequests)
        advanceUntilIdle()

        // A new message reorders the list without adding a group.
        feeds.value = ChatFeeds(main = listOf(dm, group), archived = listOf(archivedGroup))
        advanceUntilIdle()

        coVerify(exactly = 1) { paymentRequests.hydrate(group.metadata.chatId) }
        coVerify(exactly = 0) { paymentRequests.hydrate(dm.metadata.chatId) }
        // Archived rows aren't on the Chats screen; their screen opens them one at a time.
        coVerify(exactly = 0) { paymentRequests.hydrate(archivedGroup.metadata.chatId) }
    }

    @Test
    fun `each group on the list has its sealed titles opened after its stored read`() = runTest(mainDispatcher) {
        val feeds = MutableStateFlow(ChatFeeds(main = listOf(group, dm), archived = listOf(archivedGroup)))
        val paymentRequests = paymentRequests()
        viewModel(feeds, paymentRequests)
        advanceUntilIdle()

        coVerifyOrder {
            paymentRequests.hydrate(group.metadata.chatId)
            paymentRequests.openSealed(group.metadata.chatId)
        }
        coVerify(exactly = 1) { paymentRequests.openSealed(group.metadata.chatId) }
        coVerify(exactly = 0) { paymentRequests.openSealed(dm.metadata.chatId) }
        coVerify(exactly = 0) { paymentRequests.openSealed(archivedGroup.metadata.chatId) }
    }

    @Test
    fun `a long list reads a few groups' requests at a time`() = runTest(mainDispatcher) {
        val groups = (10..19).map { chat(it.toByte(), ChatType.GROUP) }
        val feeds = MutableStateFlow(ChatFeeds(main = groups, archived = emptyList()))
        val release = CompletableDeferred<Unit>()
        var reading = 0
        var mostAtOnce = 0
        val paymentRequests = paymentRequests().also {
            coEvery { it.hydrate(any()) } coAnswers {
                reading++
                mostAtOnce = maxOf(mostAtOnce, reading)
                release.await()
                reading--
            }
        }
        viewModel(feeds, paymentRequests)
        runCurrent()

        assertEquals(ChatsViewModel.PRELOAD_READS, mostAtOnce)
        release.complete(Unit)
        advanceUntilIdle()

        groups.forEach { coVerify(exactly = 1) { paymentRequests.hydrate(it.metadata.chatId) } }
    }

    @Test
    fun `a group already loading isn't loaded again when another group joins the list`() = runTest(mainDispatcher) {
        val other = chat(4, ChatType.GROUP)
        val feeds = MutableStateFlow(ChatFeeds(main = listOf(group), archived = emptyList()))
        // Offline, an open waits for a connection.
        val paymentRequests = paymentRequests().also { coEvery { it.openSealed(any()) } coAnswers { CompletableDeferred<Unit>().await() } }
        viewModel(feeds, paymentRequests)
        runCurrent()

        feeds.value = ChatFeeds(main = listOf(group, other), archived = emptyList())
        runCurrent()

        coVerify(exactly = 1) { paymentRequests.hydrate(group.metadata.chatId) }
        coVerify(exactly = 1) { paymentRequests.openSealed(group.metadata.chatId) }
        coVerify(exactly = 1) { paymentRequests.openSealed(other.metadata.chatId) }
    }

    @Test
    fun `a group that leaves the list and comes back is loaded again`() = runTest(mainDispatcher) {
        val feeds = MutableStateFlow(ChatFeeds(main = listOf(group), archived = emptyList()))
        val paymentRequests = paymentRequests()
        viewModel(feeds, paymentRequests)
        advanceUntilIdle()

        // Leaving drops the chat's requests; a rejoin reads them afresh.
        feeds.value = ChatFeeds(main = emptyList(), archived = emptyList())
        advanceUntilIdle()
        feeds.value = ChatFeeds(main = listOf(group), archived = emptyList())
        advanceUntilIdle()

        coVerify(exactly = 2) { paymentRequests.hydrate(group.metadata.chatId) }
    }

    @Test
    fun `opens waiting offline go a few at a time and don't hold up the reads`() = runTest(mainDispatcher) {
        val groups = (10..19).map { chat(it.toByte(), ChatType.GROUP) }
        val feeds = MutableStateFlow(ChatFeeds(main = groups, archived = emptyList()))
        val online = CompletableDeferred<Unit>()
        var opening = 0
        var mostAtOnce = 0
        val paymentRequests = paymentRequests().also {
            coEvery { it.openSealed(any()) } coAnswers {
                opening++
                mostAtOnce = maxOf(mostAtOnce, opening)
                online.await()
                opening--
            }
        }
        viewModel(feeds, paymentRequests)
        runCurrent()

        assertEquals(ChatsViewModel.PRELOAD_OPENS, mostAtOnce)
        groups.forEach { coVerify(exactly = 1) { paymentRequests.hydrate(it.metadata.chatId) } }
        online.complete(Unit)
        advanceUntilIdle()
        groups.forEach { coVerify(exactly = 1) { paymentRequests.openSealed(it.metadata.chatId) } }
    }
}
