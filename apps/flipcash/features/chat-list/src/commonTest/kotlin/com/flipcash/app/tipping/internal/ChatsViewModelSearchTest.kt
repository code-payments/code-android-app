package com.flipcash.app.tipping.internal

import com.flipcash.app.tipping.internal.search.GroupListSearchModel
import com.flipcash.app.tipping.internal.search.GroupSearchData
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

    private fun summary(title: String, seed: Byte) = ChatSummary(
        metadata = ChatMetadata(
            chatId = ChatId(ByteArray(16) { seed }.toList()),
            type = ChatType.GROUP,
            members = emptyList(),
            lastMessage = null,
            lastActivity = Instant.fromEpochSeconds(1_000),
            title = title,
            latestEventSequence = 0,
        ),
        unreadCount = 0,
    )

    private val ballers = summary("Ballers", 3)
    private val brothers = summary("Brothers", 4)

    /** The chats each search read asked for, in order. */
    private val reads = mutableListOf<List<ChatId>>()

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
                GroupSearchData(emptyList(), emptyMap()) { null }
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
    fun `the list emptying ends the search`() = runTest(mainDispatcher) {
        val vm = opened()
        feeds.value = ChatFeeds(main = emptyList(), archived = listOf(ballers, brothers))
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
    fun `an archived chat is not searched`() = runTest(mainDispatcher) {
        feeds.value = ChatFeeds(main = listOf(brothers), archived = listOf(ballers))
        val vm = opened()
        vm.searchFocused()
        vm.updateSearchQuery("ball")
        advanceUntilIdle()
        val results = assertNotNull(vm.searchUi.value.results)
        assertTrue(results.chats.isEmpty())
    }
}
