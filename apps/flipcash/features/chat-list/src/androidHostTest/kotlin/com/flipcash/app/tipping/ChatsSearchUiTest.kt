package com.flipcash.app.tipping

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.analytics.LocalAnalytics
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.data.Loadable
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tipping.internal.ChatSearch
import com.flipcash.app.tipping.internal.ChatsViewModel
import com.flipcash.app.tipping.internal.search.GroupListSearch
import com.flipcash.app.tipping.internal.search.GroupListSearchModel
import com.flipcash.app.tipping.internal.search.GroupSearchData
import com.flipcash.app.tipping.internal.search.MessageHit
import com.flipcash.app.tipping.internal.search.SearchResults
import com.flipcash.app.tipping.internal.search.SEARCH_CANCEL_TAG
import com.flipcash.app.tipping.internal.search.SEARCH_CHAT_RESULT_TAG
import com.flipcash.app.tipping.internal.search.SEARCH_CLEAR_TAG
import com.flipcash.app.tipping.internal.search.SEARCH_FIELD_TAG
import com.flipcash.app.tipping.internal.search.SEARCH_MESSAGE_RESULT_TAG
import com.flipcash.app.tipping.internal.search.SEARCH_NO_RESULTS_TAG
import com.flipcash.app.tipping.internal.search.searchResults
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatListProjection
import com.flipcash.shared.chat.ui.ConversationReference
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The Groups list's inline search as the user meets it: the field's focus, clear and Cancel, what
 * a scroll does to the keyboard, and what a tap on a result hands on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class ChatsSearchUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val navigator = CodeNavigator(
        backStack = NavBackStack<NavKey>(AppRoute.Tabs.Chats),
        resultStore = EmptyCodeNavigator.resultStore,
        onRootReached = {},
    )

    private fun id(n: Int) = ChatId(ByteArray(16) { n.toByte() }.toList())

    // Enough rows to scroll well past the viewport.
    private val chats = (1..30).map { ConversationReference(chatId = id(it), title = "Group $it", isGroup = true) }

    private val state = ChatsViewModel.updateStateForEvent(
        ChatsViewModel.Event.ChatsUpdated(
            Loadable.Loaded(chats),
            ChatListProjection.Empty.copy(main = chats.map { it.chatId.toString() }),
        )
    )(ChatsViewModel.State())

    private var isSearching by mutableStateOf(false)
    private var results by mutableStateOf<SearchResults?>(null)

    private var focused = 0
    private val queries = mutableListOf<String>()
    private var cancelled = 0
    private val openedChats = mutableListOf<ConversationReference>()
    private val openedMessages = mutableListOf<Pair<ConversationReference, Long>>()

    // Records the calls that drop the keyboard: Robolectric's view focus hands focus straight back
    // to the field's window, so the call is what is checked, with the real manager still behind it.
    private class RecordingFocusManager(private val real: FocusManager) : FocusManager by real {
        var cleared = 0
        override fun clearFocus(force: Boolean) {
            cleared++
            real.clearFocus(force)
        }
    }

    private lateinit var focusManager: RecordingFocusManager

    private fun setList(content: ChatsViewModel.State = state) {
        composeRule.setContent {
            val real = LocalFocusManager.current
            focusManager = remember(real) { RecordingFocusManager(real) }
            CompositionLocalProvider(
                LocalFocusManager provides focusManager,
                LocalCodeNavigator provides navigator,
                LocalNavBarShell provides NavBarShell.GroupMoney,
                LocalAnalytics provides RecordingAnalytics(),
            ) {
                FlipcashPreview {
                    ChatsScreenContent(
                        state = content,
                        onOpenArchived = {},
                        onOpenChat = { openedChats += it },
                        onMute = {},
                        onArchive = {},
                        topBar = { Box(Modifier.testTag("bar")) { ChatsTitleBar() } },
                        search = ChatSearch(isSearching = isSearching, results = results),
                        // The view model's start-then-read, in one callback.
                        onSearchFocused = { focused++; isSearching = true },
                        onSearchQueryChange = { queries += it },
                        onCancelSearch = { cancelled++; isSearching = false; results = null },
                        onOpenMessage = { chat, id -> openedMessages += chat to id },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun resultsFor(query: String, hits: List<MessageHit> = emptyList(), settled: Boolean = true) =
        searchResults(
            state = GroupListSearchModel.State(
                isSearching = true,
                query = query,
                data = GroupSearchData(emptyList(), emptyMap()) { null },
                hasLoaded = true,
                hits = hits,
                hitsQuery = if (settled) GroupListSearch.normalize(query) else null,
            ),
            listed = chats,
            viewerId = null,
        )

    @Test
    fun `focusing the field opens the search and Cancel appears with it`() {
        setList()
        composeRule.onNodeWithTag(SEARCH_CANCEL_TAG).assertDoesNotExist()

        openSearch()
        composeRule.waitForIdle()

        assertEquals(1, focused)
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertIsFocused()
        composeRule.onNodeWithTag(SEARCH_CANCEL_TAG).assertExists()
    }

    @Test
    fun `a search already open when the screen is recreated does not take focus or reopen the keyboard`() {
        isSearching = true
        setList()

        composeRule.onNodeWithTag(SEARCH_CANCEL_TAG).assertExists()
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertIsNotFocused()
        assertEquals(0, focused, "no focus was taken, so the search was not started again")
    }

    @Test
    fun `each time the field takes focus the messages are read again`() {
        setList()
        openSearch()
        composeRule.waitForIdle()
        composeRule.runOnIdle { focusManager.clearFocus(force = true) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).requestFocus()
        composeRule.waitForIdle()

        assertTrue(focused >= 2, "a second focus is a second read, got $focused")
    }

    @Test
    fun `typing reports the text, and clear empties it but leaves the search open`() {
        setList()
        openSearch()
        composeRule.onNode(hasSetTextAction()).performTextInput("ball")
        composeRule.waitForIdle()
        assertEquals("ball", queries.last())

        composeRule.onNodeWithTag(SEARCH_CLEAR_TAG).performClick()
        composeRule.waitForIdle()

        assertEquals("", queries.last())
        assertEquals(0, cancelled)
        assertTrue(isSearching)
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertIsFocused()
    }

    @Test
    fun `Cancel ends the search and empties the field`() {
        setList()
        openSearch()
        composeRule.onNode(hasSetTextAction()).performTextInput("ball")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SEARCH_CANCEL_TAG).performClick()
        composeRule.waitForIdle()

        assertEquals(1, cancelled)
        assertEquals("", queries.last())
        assertTrue(focusManager.cleared >= 1, "Cancel puts the keyboard down")
    }

    @Test
    fun `scrolling the list drops the keyboard and keeps the search open`() {
        setList()
        openSearch()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertIsFocused()

        // A finger drags the list up, as on the device.
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -60f))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_list").performTouchInput { up() }
        composeRule.waitForIdle()

        assertTrue(focusManager.cleared >= 1, "the drag puts the keyboard down")
        assertTrue(isSearching, "the scroll must not end the search")
        assertEquals(0, cancelled)
        composeRule.onNodeWithTag(SEARCH_CANCEL_TAG).assertExists()
    }

    @Test
    fun `a chat result opens its chat`() {
        isSearching = true
        results = resultsFor("group 7")
        setList()

        composeRule.onNodeWithTag(SEARCH_CHAT_RESULT_TAG).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(chats[6]), openedChats)
    }

    @Test
    fun `a message result opens its chat at that message`() {
        isSearching = true
        val hit = MessageHit(
            chatId = chats[1].chatId,
            messageId = 42,
            senderId = listOf<Byte>(5),
            isFromSelf = true,
            text = "lunch at noon",
            sentAt = Instant.fromEpochSeconds(100),
        )
        results = resultsFor("lunch", hits = listOf(hit))
        setList()

        composeRule.onNodeWithTag(SEARCH_MESSAGE_RESULT_TAG).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(chats[1] to 42L), openedMessages)
        assertTrue(openedChats.isEmpty())
    }

    // Every chat archived: the list shows only the Archived row, and the search still covers them.
    private val archivedOnly = ChatsViewModel.updateStateForEvent(
        ChatsViewModel.Event.ChatsUpdated(
            chats = Loadable.Loaded(emptyList()),
            projection = ChatListProjection.Empty.copy(
                archived = chats.take(2).map { it.chatId.toString() },
                archivedRowVisible = true,
            ),
            searchable = chats.take(2),
        )
    )(ChatsViewModel.State())

    @Test
    fun `with every chat archived the field stays above the Archived row`() {
        setList(archivedOnly)

        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertExists()
        // The row clears its own semantics to a description, so it is found by that.
        composeRule.onNodeWithContentDescription("Archived").assertExists()
        composeRule.onNodeWithText("Group 1").assertDoesNotExist()
    }

    @Test
    fun `with no chats listed or archived there is no field`() {
        setList(
            ChatsViewModel.updateStateForEvent(
                ChatsViewModel.Event.ChatsUpdated(Loadable.Loaded(emptyList()), ChatListProjection.Empty)
            )(ChatsViewModel.State())
        )

        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertDoesNotExist()
    }

    @Test
    fun `an archived chat's result opens its chat`() {
        isSearching = true
        results = searchResults(
            state = GroupListSearchModel.State(
                isSearching = true,
                query = "group 2",
                data = GroupSearchData(emptyList(), emptyMap()) { null },
                hasLoaded = true,
                hitsQuery = GroupListSearch.normalize("group 2"),
            ),
            listed = archivedOnly.searchable,
            viewerId = null,
        )
        setList(archivedOnly)

        composeRule.onNodeWithTag(SEARCH_CHAT_RESULT_TAG).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(chats[1]), openedChats)
    }

    @Test
    fun `the resting pill exposes editable-text semantics`() {
        setList()

        composeRule.onNodeWithTag(SEARCH_FIELD_TAG)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
    }

    @Test
    fun `the Chats and Messages section headers are headings`() {
        isSearching = true
        val hit = MessageHit(
            chatId = chats[1].chatId,
            messageId = 42,
            senderId = listOf<Byte>(5),
            isFromSelf = true,
            text = "group chat at noon",
            sentAt = Instant.fromEpochSeconds(100),
        )
        results = resultsFor("group 7", hits = listOf(hit))
        setList()

        // One heading each for the Chats and the Messages section, and no other node claims it.
        composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertCountEquals(2)
    }

    @Test
    fun `a settled search with no matches says No results`() {
        isSearching = true
        results = resultsFor("zzz")
        setList()
        composeRule.onNodeWithTag(SEARCH_NO_RESULTS_TAG).assertExists()
    }

    @Test
    fun `an unsettled search with no matches yet says nothing`() {
        isSearching = true
        results = resultsFor("zzz", settled = false)
        setList()
        composeRule.onNodeWithTag(SEARCH_NO_RESULTS_TAG).assertDoesNotExist()
    }

    @Test
    fun `select mode turns the field off`() {
        setList(state.copy(selection = setOf(chats[0].chatId)))

        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertIsNotEnabled()
        // A disabled field offers no way in: no focus action, no text action.
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.RequestFocus))
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).performClick()
        composeRule.waitForIdle()
        composeRule.waitForIdle()

        assertEquals(0, focused, "a disabled field takes no focus, so nothing reads messages")
    }

    // A tap on the list's pill: it composes the real field, which takes focus and so starts the search.
    private fun openSearch() {
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).performClick()
        composeRule.waitForIdle()
    }

    private fun dragListUp() {
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -200f))
            moveBy(Offset(0f, -300f))
            up()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `the field scrolls with the list, as the Archived row does, rather than staying put`() {
        setList()
        val field = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top
        val row = composeRule.onNodeWithText("Group 1").getBoundsInRoot().top

        // A finger drags the list up and is still down when the rows are read, so no fling follows.
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -100f))
        }
        composeRule.waitForIdle()
        val rowMoved = (row - composeRule.onNodeWithText("Group 1").getBoundsInRoot().top).value
        val fieldMoved = (field - composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top).value
        composeRule.onNodeWithTag("chat_list").performTouchInput { up() }
        assertTrue(rowMoved > 40f, "the list scrolled: $rowMoved dp")
        assertEquals(rowMoved, fieldMoved, 0.5f, "field moved $fieldMoved dp, rows $rowMoved dp")
    }

    @Test
    fun `a search started by an accessibility click from a scrolled list docks the field, and Cancel puts it back in the list`() {
        setList()
        val rest = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top
        // Far enough that the field is half under the bar, not so far that the list drops it.
        val barBottom = composeRule.onNodeWithTag("bar").getBoundsInRoot().bottom
        val travel = rest - (barBottom - 20.dp)
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -travel.toPx() / 2f))
            moveBy(Offset(0f, -travel.toPx() / 2f))
            advanceEventTime(1_000)
            up()
        }
        composeRule.waitForIdle()
        val scrolled = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top

        // A semantics click, as TalkBack or a keyboard makes it: a finger cannot reach a field that is
        // scrolled off screen, so this test says nothing about touch.
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val docked = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top
        assertTrue(docked < scrolled, "it rose from where the scroll left it, under the bar, to the dock: $scrolled to $docked")
        assertTrue(docked < rest, "the dock is above where it rests: $docked, rests at $rest")

        composeRule.onNodeWithTag(SEARCH_CANCEL_TAG).performClick()
        composeRule.waitForIdle()
        assertEquals(scrolled.value, composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top.value, 0.5f)
    }

    @Test
    fun `results start under the docked field`() {
        setList()
        openSearch()
        results = resultsFor("group")
        composeRule.waitForIdle()

        val field = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot()
        val list = composeRule.onNodeWithTag("chat_search_results").fetchSemanticsNode()
        val first = list.children.minOf { it.boundsInRoot.top } / composeRule.density.density
        assertTrue(
            first >= field.bottom.value && first - field.bottom.value < 24f,
            "first result at $first dp, docked field ends at ${field.bottom}",
        )
    }

    @Test
    fun `results scrolling under the docked field get the blur edge even though the list behind them never scrolled`() {
        // The edge decides whether to show from the list it follows. It once kept reading the browsing
        // list after the results replaced it, so results scrolled under the field with no blur.
        setList()
        isSearching = true
        results = resultsFor("group")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TOP_EDGE_TAG).assertDoesNotExist()

        composeRule.onRoot().performTouchInput {
            down(center)
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -300f))
            up()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(TOP_EDGE_TAG).assertExists()
    }
}
