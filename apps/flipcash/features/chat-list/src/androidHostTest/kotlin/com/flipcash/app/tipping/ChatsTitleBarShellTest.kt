package com.flipcash.app.tipping

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.analytics.LocalAnalytics
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.data.Loadable
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tipping.internal.ChatsViewModel
import com.flipcash.app.tipping.internal.components.ChatSelectionTopBar
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.chat.ChatListProjection
import com.flipcash.shared.chat.ui.ConversationReference
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.TabTopAppBar
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The chat list's title bar and title. The Groups tab has no "…" menu, so its "Groups" title can
 * sit flush start (frame 1-01, node 13729:420), and a long press on a row is the way into select
 * mode. The title is the list's first row; the bar holds only Add.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class ChatsTitleBarShellTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val navigator = CodeNavigator(
        backStack = NavBackStack<NavKey>(AppRoute.Tabs.Chats),
        resultStore = EmptyCodeNavigator.resultStore,
        onRootReached = {},
    )

    private fun setContent(shell: NavBarShell, content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalCodeNavigator provides navigator,
                LocalNavBarShell provides shell,
                LocalAnalytics provides RecordingAnalytics(),
            ) {
                FlipcashPreview {
                    content()
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun setBar(shell: NavBarShell) = setContent(shell) {
        ChatsTitleBar()
    }

    // --- the title bar ---

    @Test
    fun `group money draws no overflow menu`() {
        setBar(NavBarShell.GroupMoney)

        composeRule.onNodeWithTag("action_chat_list_more").assertDoesNotExist()
    }

    @Test
    fun `group money titles the list Groups, on the large title's keyline beside Add`() {
        setList(NavBarShell.GroupMoney)

        // M3's 16dp keyline, where iOS's large title sits too.
        val title = composeRule.onNodeWithTag("chat_list_title").getBoundsInRoot()
        val add = composeRule.onNodeWithTag("action_add").getBoundsInRoot()
        assertEquals(16.dp, title.left)
        assertEquals("Groups", composeRule.onNodeWithTag("chat_list_title").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString())
        val centres = "title ${(title.top + title.bottom) / 2}, Add ${(add.top + add.bottom) / 2}"
        assertTrue(kotlin.math.abs(((title.top + title.bottom) - (add.top + add.bottom)).value) / 2 < 1f, centres)
        assertTrue(title.right <= add.left, "title $title, Add $add")
        composeRule.onNodeWithText("Chat").assertDoesNotExist()
    }

    @Test
    fun `group money keeps Add`() {
        setBar(NavBarShell.GroupMoney)

        composeRule.onNodeWithTag("action_add").assertExists()
    }

    @Test
    fun `group money draws Add where the Money tab's bar draws its own control`() {
        setContent(NavBarShell.GroupMoney) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    ChatsTitleBar()
                }
                // The bar MoneyTitleBar draws, with a standard bar control at the end.
                Box(Modifier.fillMaxSize()) {
                    TabTopAppBar(actions = { AppBarDefaults.Add {} })
                }
            }
        }

        val adds = composeRule.onAllNodesWithTag("action_add")
        val chatsAdd = adds[0].getBoundsInRoot()
        val referenceAdd = adds[1].getBoundsInRoot()
        val seen = "chats $chatsAdd, reference $referenceAdd"
        assertEquals((referenceAdd.left + referenceAdd.right) / 2, (chatsAdd.left + chatsAdd.right) / 2, "centre x, $seen")
        assertEquals((referenceAdd.top + referenceAdd.bottom) / 2, (chatsAdd.top + chatsAdd.bottom) / 2, "centre y, $seen")
        assertEquals(44.dp, chatsAdd.right - chatsAdd.left, "width, $seen")
        assertEquals(44.dp, chatsAdd.bottom - chatsAdd.top, "height, $seen")
    }

    @Test
    fun `the title scrolls away with the chats while Add stays, and is back at the top`() {
        val many = (1..30).map { ConversationReference(chatId = id(it), title = "Group $it", isGroup = true) }
        state = reduce(
            ChatsViewModel.State(),
            ChatsViewModel.Event.ChatsUpdated(
                Loadable.Loaded(many),
                ChatListProjection.Empty.copy(main = many.map { it.chatId.toString() }),
            ),
        )
        setList(NavBarShell.GroupMoney)
        val titleAtRest = composeRule.onNodeWithTag("chat_list_title").getBoundsInRoot()
        val addAtRest = composeRule.onNodeWithTag("action_add").getBoundsInRoot()

        // A finger drags the list up 400dp, held still before lifting so no fling follows.
        val dy = 400f * composeRule.density.density
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(0f, -dy / 40), delayMillis = 16) }
            repeat(10) { moveBy(Offset.Zero, delayMillis = 16) }
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_list_title").assertDoesNotExist()
        assertEquals(addAtRest, composeRule.onNodeWithTag("action_add").getBoundsInRoot(), "Add, scrolled")

        // And back down past the top.
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(0f, dy * 1.5f / 40), delayMillis = 16) }
            repeat(10) { moveBy(Offset.Zero, delayMillis = 16) }
            up()
        }
        composeRule.waitForIdle()
        assertEquals(titleAtRest, composeRule.onNodeWithTag("chat_list_title").getBoundsInRoot(), "title, back at the top")
        assertEquals(addAtRest, composeRule.onNodeWithTag("action_add").getBoundsInRoot(), "Add, back at the top")
    }

    // --- select mode from a row, with the overflow gone ---

    private fun id(n: Int) = ChatId(ByteArray(16) { n.toByte() }.toList())

    private val group = ConversationReference(chatId = id(1), title = "Brothers", isGroup = true)
    private val tipDm = ConversationReference(chatId = id(2), displayName = "Grace Hopper", chatType = ChatType.TIP_DM)
    private val contactDm =
        ConversationReference(chatId = id(3), displayName = "Ada Lovelace", chatType = ChatType.CONTACT_DM)

    private fun reduce(state: ChatsViewModel.State, event: ChatsViewModel.Event) =
        ChatsViewModel.updateStateForEvent(event)(state)

    private val chats = listOf(group, tipDm, contactDm)

    // The list's state, driven through the view model's reducer as the screen drives it.
    private var state by mutableStateOf(
        reduce(
            ChatsViewModel.State(),
            ChatsViewModel.Event.ChatsUpdated(
                Loadable.Loaded(chats),
                ChatListProjection.Empty.copy(main = chats.map { it.chatId.toString() }),
            ),
        )
    )

    /** The full list, with the title bar the screen gives it. */
    private fun setList(shell: NavBarShell) = setContent(shell) {
            ChatsScreenContent(
                state = state,
                onOpenArchived = {},
                onOpenChat = {},
                onMute = {},
                onArchive = {},
                onStartSelection = { state = reduce(state, ChatsViewModel.Event.SelectionStarted(it)) },
                onToggleSelection = { state = reduce(state, ChatsViewModel.Event.SelectionToggled(it)) },
                topBar = { ChatsTitleBar() },
            )
    }

    /** A finger held on the row named [name], from outside select mode. */
    private fun longPress(name: String) {
        state = reduce(state, ChatsViewModel.Event.SelectionEnded)
        composeRule.waitForIdle()
        assertNull(state.selection)
        composeRule.onNodeWithText(name).performTouchInput { longClick() }
        composeRule.waitForIdle()
    }

    @Test
    fun `under group money a long press on any row enters select mode with that row selected`() {
        setList(NavBarShell.GroupMoney)
        composeRule.onNodeWithTag("action_chat_list_more").assertDoesNotExist()

        chats.forEach { chat ->
            longPress(chat.name!!)
            assertEquals(listOf(chat), state.selectedChats, chat.chatType.name)
        }
    }

    /**
     * Select mode fades the large title out for the selection bar. A drag up must scroll the rows
     * from its first pixel.
     */
    @Test
    fun `in select mode a drag up scrolls the list at once`() {
        val many = (1..30).map { ConversationReference(chatId = id(it), title = "Group $it", isGroup = true) }
        state = reduce(
            ChatsViewModel.State(),
            ChatsViewModel.Event.ChatsUpdated(
                Loadable.Loaded(many),
                ChatListProjection.Empty.copy(main = many.map { it.chatId.toString() }),
            ),
        )
        var touchSlop = 0f
        setContent(NavBarShell.GroupMoney) {
            touchSlop = LocalViewConfiguration.current.touchSlop
            ChatsScreenContent(
                state = state,
                onOpenArchived = {},
                onOpenChat = {},
                onMute = {},
                onArchive = {},
                onStartSelection = { state = reduce(state, ChatsViewModel.Event.SelectionStarted(it)) },
                onToggleSelection = { state = reduce(state, ChatsViewModel.Event.SelectionToggled(it)) },
                // As ChatsScreen wires it: the selection bar takes the large title's place.
                topBar = {
                    ChatSelectionTopBar(
                        selectionActions = if (state.isSelecting) state.selectionActions else null,
                        onClose = {},
                        label = "bar",
                    ) {
                        ChatsTitleBar()
                    }
                },
            )
        }
        // The large title is up and open before select mode.
        composeRule.onNodeWithTag("chat_list_title").assertExists()
        longPress("Group 1")
        composeRule.onNodeWithTag("chat_list_title").assertDoesNotExist()

        val dy = 120f * composeRule.density.density
        val before = composeRule.onNodeWithText("Group 6").getBoundsInRoot().top
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            val travel = -(dy + touchSlop)
            repeat(40) { moveBy(Offset(0f, travel / 40), delayMillis = 16) }
            // Held still before lifting: no fling.
            repeat(10) { moveBy(Offset.Zero, delayMillis = 16) }
            up()
        }
        composeRule.waitForIdle()

        val moved = (before - composeRule.onNodeWithText("Group 6").getBoundsInRoot().top).value *
            composeRule.density.density
        assertTrue(kotlin.math.abs(moved - dy) <= 2f, "the rows moved ${moved}px of a ${dy}px drag")
    }
}
