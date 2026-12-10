package com.flipcash.app.tipping.internal

import com.flipcash.app.tipping.internal.search.GroupListSearchModel
import com.flipcash.app.tipping.internal.search.GroupSearchData
import com.flipcash.app.tipping.internal.search.StoredMessage
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatArchiveStore
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatFeeds
import com.flipcash.shared.chat.ChatSummary
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.Rate
import com.getcode.util.resources.ResourceHelper
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** When the Groups list's inline search is open, and what feeds it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatsViewModelSearchTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(mainDispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun summary(title: String, seed: Byte, at: Long = 1_000) = ChatSummary(
        metadata = ChatMetadata(
            chatId = ChatId(ByteArray(16) { seed }.toList()),
            type = ChatType.GROUP,
            members = emptyList(),
            lastMessage = null,
            lastActivity = Instant.fromEpochSeconds(at),
            title = title,
            latestEventSequence = 0,
        ),
        unreadCount = 0,
    )

    private val ballers = summary("Ballers", 3)
    private val brothers = summary("Brothers", 4)

    /** The chats each search read asked for, in order. */
    private val reads = mutableListOf<List<ChatId>>()

    /** What each search read brings back. */
    private var data = GroupSearchData(emptyList(), emptyMap()) { null }

    private val feeds = MutableStateFlow(ChatFeeds(main = listOf(ballers, brothers), archived = emptyList()))

    private fun TestScope.viewModel(): ChatsViewModel {
        val chatCoordinator = mockk<ChatCoordinator>(relaxed = true).also {
            every { it.feedWithArchived(*anyVararg()) } returns feeds
            every { it.currentFeedWithArchived(*anyVararg()) } returns null
            every { it.observeSenderProfiles() } returns flowOf(emptyMap())
        }
        val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true).also {
            every { it.tokens } returns flowOf(emptyList())
            every { it.cachedTokens() } returns emptyList()
        }
        return ChatsViewModel(
            exchange = mockk<Exchange>(relaxed = true).also {
                every { it.observePreferredRate() } returns flowOf(Rate.oneToOne)
                every { it.observeRates() } returns flowOf(emptyMap())
            },
            chatCoordinator = chatCoordinator,
            userManager = mockk<UserManager>(relaxed = true),
            tokenCoordinator = tokenCoordinator,
            resources = mockk<ResourceHelper>(relaxed = true),
            dispatchers = TestDispatchers(testScheduler),
            archiveStore = ChatArchiveStore.None,
            lobbyRequests = mockk(relaxed = true),
            hostLobbies = mockk(relaxed = true) { every { state } returns MutableStateFlow(emptyMap()) },
            paymentRequests = mockk(relaxed = true) { every { state } returns MutableStateFlow(emptyMap()) },
            rowActions = mockk(relaxed = true),
            search = GroupListSearchModel { listed ->
                reads += listed
                data
            },
        )
    }

    private suspend fun TestScope.opened(): ChatsViewModel {
        val vm = viewModel()
        advanceUntilIdle()
        vm.startSearch()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `starting the search opens it`() = runTest(mainDispatcher) {
        val vm = opened()
        assertTrue(vm.searchUi.value.isSearching)
        assertNull(vm.searchUi.value.results, "nothing is typed, so the list shows as it was")
    }

    @Test
    fun `typing a name filters the listed chats`() = runTest(mainDispatcher) {
        val vm = opened()
        vm.searchFocused()
        vm.updateSearchQuery("ball")
        advanceUntilIdle()
        val results = assertNotNull(vm.searchUi.value.results)
        assertEquals(listOf(ballers.metadata.chatId), results.chats.map { it.chat.chatId })
    }

    @Test
    fun `text typed after the search ended is dropped`() = runTest(mainDispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        vm.updateSearchQuery("ball")
        advanceUntilIdle()
        assertFalse(vm.searchUi.value.isSearching)
        assertNull(vm.searchUi.value.results)
    }

    @Test
    fun `cancel closes the search and drops its results`() = runTest(mainDispatcher) {
        val vm = opened()
        vm.updateSearchQuery("ball")
        advanceUntilIdle()
        vm.endSearch()
        advanceUntilIdle()
        assertFalse(vm.searchUi.value.isSearching)
        assertNull(vm.searchUi.value.results)
    }

    @Test
    fun `entering select mode ends the search`() = runTest(mainDispatcher) {
        val vm = opened()
        vm.startSelection(ballers.metadata.chatId)
        advanceUntilIdle()
        assertFalse(vm.searchUi.value.isSearching)
    }

    @Test
    fun `search does not open while selecting`() = runTest(mainDispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        vm.startSelection(ballers.metadata.chatId)
        advanceUntilIdle()
        vm.startSearch()
        advanceUntilIdle()
        assertFalse(vm.searchUi.value.isSearching)
    }

    @Test
    fun `archiving every chat keeps the search open`() = runTest(mainDispatcher) {
        val vm = opened()
        feeds.value = ChatFeeds(main = emptyList(), archived = listOf(ballers, brothers))
        advanceUntilIdle()
        assertTrue(vm.searchUi.value.isSearching)
    }

    @Test
    fun `the search ends once neither the list nor the archive has a chat`() = runTest(mainDispatcher) {
        val vm = opened()
        feeds.value = ChatFeeds(main = emptyList(), archived = emptyList())
        advanceUntilIdle()
        assertFalse(vm.searchUi.value.isSearching)
    }

    @Test
    fun `a chat that joins the list while searching is read`() = runTest(mainDispatcher) {
        val vm = opened()
        vm.searchFocused()
        advanceUntilIdle()
        val newcomer = summary("Newcomers", 5)
        feeds.value = ChatFeeds(main = listOf(ballers, brothers, newcomer), archived = emptyList())
        advanceUntilIdle()
        assertEquals(2, reads.size)
        assertTrue(newcomer.metadata.chatId in reads.last())
    }

    @Test
    fun `the search reads the archived chats with the listed ones, newest first`() = runTest(mainDispatcher) {
        val older = summary("Older", 6, at = 500)
        val newest = summary("Newest", 7, at = 2_000)
        feeds.value = ChatFeeds(main = listOf(brothers, older), archived = listOf(newest, ballers))
        val vm = opened()
        vm.searchFocused()
        advanceUntilIdle()
        assertEquals(
            listOf(newest, brothers, ballers, older).map { it.metadata.chatId },
            reads.single(),
        )
        assertTrue(vm.stateFlow.value.visibleChats.none { it.chatId == newest.metadata.chatId }, "the list itself leaves archived chats out")
    }

    @Test
    fun `an archived chat's name is found`() = runTest(mainDispatcher) {
        feeds.value = ChatFeeds(main = listOf(brothers), archived = listOf(ballers))
        val vm = opened()
        vm.searchFocused()
        vm.updateSearchQuery("ball")
        advanceUntilIdle()
        val results = assertNotNull(vm.searchUi.value.results)
        assertEquals(listOf(ballers.metadata.chatId), results.chats.map { it.chat.chatId })
    }

    @Test
    fun `an archived chat is found by a member's name`() = runTest(mainDispatcher) {
        feeds.value = ChatFeeds(main = listOf(brothers), archived = listOf(ballers))
        data = GroupSearchData(
            messages = emptyList(),
            members = mapOf(
                ballers.metadata.chatId to listOf(
                    ChatMember(userId = listOf(7), userProfile = UserProfile.Empty.copy(displayName = "Grace Hopper"), pointers = emptyList()),
                ),
            ),
        ) { null }
        val vm = opened()
        vm.searchFocused()
        vm.updateSearchQuery("grace")
        advanceUntilIdle()
        val results = assertNotNull(vm.searchUi.value.results)
        assertEquals(listOf(ballers.metadata.chatId to "Grace Hopper"), results.chats.map { it.chat.chatId to it.person })
    }

    @Test
    fun `a message in an archived chat is found`() = runTest(mainDispatcher) {
        feeds.value = ChatFeeds(main = listOf(brothers), archived = listOf(ballers))
        data = GroupSearchData(messages = listOf(storedMessage(ballers, 11, "meet at the trailhead")), members = emptyMap()) { null }
        val vm = opened()
        vm.searchFocused()
        vm.updateSearchQuery("trail")
        advanceUntilIdle()
        val results = assertNotNull(vm.searchUi.value.results)
        assertEquals(listOf(ballers.metadata.chatId to 11L), results.messages.map { it.chat.chatId to it.hit.messageId })
        assertTrue(results.isSettled)
    }

    @Test
    fun `a chat that joins the archive while searching is read`() = runTest(mainDispatcher) {
        val vm = opened()
        vm.searchFocused()
        advanceUntilIdle()
        val newcomer = summary("Newcomers", 5)
        feeds.value = ChatFeeds(main = listOf(ballers, brothers), archived = listOf(newcomer))
        advanceUntilIdle()
        assertEquals(2, reads.size)
        assertTrue(newcomer.metadata.chatId in reads.last())
    }

    @Test
    fun `archiving a chat while searching reads nothing again`() = runTest(mainDispatcher) {
        val vm = opened()
        vm.searchFocused()
        advanceUntilIdle()
        feeds.value = ChatFeeds(main = listOf(brothers), archived = listOf(ballers))
        advanceUntilIdle()
        assertEquals(1, reads.size, "the archived chat's messages are already held")
    }

    private fun storedMessage(chat: ChatSummary, id: Long, text: String) = StoredMessage(
        chat.metadata.chatId,
        ChatMessage(
            messageId = id,
            senderId = listOf(2),
            content = listOf(MessageContent.Text(text)),
            timestamp = Instant.fromEpochSeconds(id),
            unreadSeq = 0,
        ),
    )
}
