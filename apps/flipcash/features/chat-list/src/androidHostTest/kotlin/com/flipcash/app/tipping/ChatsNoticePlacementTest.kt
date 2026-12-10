package com.flipcash.app.tipping

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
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
import com.flipcash.app.tipping.internal.search.SEARCH_FIELD_TAG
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The search field is the chat list's first row and rests under the title bar. A notice such as
 * "Notifications are off" is the next row, then Archived: the list scrolls all of them away with the
 * chats, and nothing stays pinned under the bar while browsing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class ChatsNoticePlacementTest {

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

    private var showsNotice by mutableStateOf(false)

    // How many times the field took focus, which is what starts a search.
    private var searchStarts = 0

    private fun setList(showsNotice: Boolean) {
        this.showsNotice = showsNotice
        composeRule.setContent {
            CompositionLocalProvider(
                LocalCodeNavigator provides navigator,
                LocalNavBarShell provides NavBarShell.GroupMoney,
                LocalAnalytics provides RecordingAnalytics(),
            ) {
                FlipcashPreview {
                    ChatsScreenContent(
                        state = state,
                        onOpenArchived = {},
                        onOpenChat = {},
                        onMute = {},
                        onArchive = {},
                        topBar = { collapse -> Box(Modifier.testTag("bar")) { ChatsTitleBar(collapsedFraction = collapse) } },
                        onSearchFocused = { searchStarts++ },
                        showsNotice = this.showsNotice,
                        notice = { Box(Modifier.fillMaxWidth().height(80.dp).testTag("notice")) },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `at rest the search field sits under the title bar, above the notice and the first chat`() {
        setList(showsNotice = true)

        val bar = composeRule.onNodeWithTag("bar").getBoundsInRoot()
        val notice = composeRule.onNodeWithTag("notice").getBoundsInRoot()
        val field = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot()
        val first = composeRule.onNodeWithText("Group 1").getBoundsInRoot()
        assertTrue(field.top >= bar.bottom, "field $field, bar $bar")
        assertTrue(field.bottom <= notice.top, "field $field, notice $notice")
        assertTrue(notice.bottom <= first.top, "notice $notice, first chat $first")
    }

    @Test
    fun `the field scrolls away with the chats rather than pinning under the bar`() {
        setList(showsNotice = true)
        val restTop = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top
        val firstBefore = composeRule.onNodeWithText("Group 1").getBoundsInRoot()
        val barBottom = composeRule.onNodeWithTag("bar").getBoundsInRoot().bottom

        // A finger drags the list up and is still down when the rows are read, so no fling follows.
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -60f))
            moveBy(Offset(0f, -20f))
        }
        composeRule.waitForIdle()
        val firstMoved = (firstBefore.top - composeRule.onNodeWithText("Group 1").getBoundsInRoot().top).value
        val fieldTop = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top
        composeRule.onNodeWithTag("chat_list").performTouchInput { up() }

        assertTrue(firstMoved > 15f, "the drag scrolled the list: first chat moved $firstMoved dp")
        // The field went the same way as the rows, past the bar, not stopping under it.
        assertEquals((restTop.value - firstMoved), fieldTop.value, 0.5f, "field was $restTop, now $fieldTop, rows moved $firstMoved")
        assertTrue(fieldTop < barBottom, "the field is above the bar's bottom edge: $fieldTop, bar $barBottom")
    }

    @Test
    fun `a tap on the visible part of a field half under the title bar starts the search`() {
        setList(showsNotice = true)
        val restTop = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top
        val barBottom = composeRule.onNodeWithTag("bar").getBoundsInRoot().bottom

        // Scroll until the field's top edge is 10 dp above the bar's bottom, then let go without a fling.
        // The finger's first stretch is spent on touch slop, so move, read, then make up the difference.
        val target = barBottom - 10.dp
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -(restTop - target).toPx() / 2f))
            moveBy(Offset(0f, -(restTop - target).toPx() / 2f))
        }
        composeRule.waitForIdle()
        val short = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot().top - target
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            moveBy(Offset(0f, -short.toPx()))
            advanceEventTime(1_000)
            up()
        }
        composeRule.waitForIdle()
        val field = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot()
        assertTrue(field.top < barBottom && field.bottom > barBottom, "the field straddles the bar's edge: $field, bar bottom $barBottom")

        // A tap on the part below the bar still reaches it.
        composeRule.onRoot().performTouchInput { click(Offset(width / 2f, (barBottom + 10.dp).toPx())) }
        composeRule.waitForIdle()
        assertEquals(1, searchStarts, "a tap on the visible part starts the search")
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).assertIsFocused()
    }

    @Test
    fun `a drag that starts on the field scrolls the list, as one on a row does`() {
        setList(showsNotice = true)
        val firstBefore = composeRule.onNodeWithText("Group 1").getBoundsInRoot().top

        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).performTouchInput {
            down(center)
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -100f))
        }
        composeRule.waitForIdle()
        val moved = (firstBefore - composeRule.onNodeWithText("Group 1").getBoundsInRoot().top).value
        composeRule.onNodeWithTag(SEARCH_FIELD_TAG).performTouchInput { up() }
        assertEquals(0, searchStarts, "a drag is not a tap: it must not start the search")

        assertTrue(moved > 20f, "the drag scrolled the list: first chat moved $moved dp")
    }

    @Test
    fun `the notice scrolls by as much as the chats do`() {
        setList(showsNotice = true)
        val noticeBefore = composeRule.onNodeWithTag("notice").getBoundsInRoot()
        val firstBefore = composeRule.onNodeWithText("Group 1").getBoundsInRoot()

        // A finger drags the list up and is still down when the rows are read, so no fling follows.
        composeRule.onNodeWithTag("chat_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -60f))
        }
        composeRule.waitForIdle()
        val noticeAfter = composeRule.onNodeWithTag("notice").getBoundsInRoot()
        val firstAfter = composeRule.onNodeWithText("Group 1").getBoundsInRoot()
        composeRule.onNodeWithTag("chat_list").performTouchInput { up() }

        val firstMoved = (firstBefore.top - firstAfter.top).value
        val noticeMoved = (noticeBefore.top - noticeAfter.top).value
        assertTrue(firstMoved > 10f, "the drag scrolled the list: first chat moved $firstMoved dp")
        assertEquals(firstMoved, noticeMoved, 0.5f, "notice moved $noticeMoved dp, first chat $firstMoved dp")
    }

    @Test
    fun `with nothing to say the chats take the notice's place and the field stays put`() {
        setList(showsNotice = true)
        val notice = composeRule.onNodeWithTag("notice").getBoundsInRoot()
        val fieldBefore = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot()
        val firstBefore = composeRule.onNodeWithText("Group 1").getBoundsInRoot()

        showsNotice = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("notice").assertDoesNotExist()
        val field = composeRule.onNodeWithTag(SEARCH_FIELD_TAG).getBoundsInRoot()
        assertEquals(fieldBefore.top.value, field.top.value, 0.5f, "field $field was $fieldBefore")
        val moved = (firstBefore.top - composeRule.onNodeWithText("Group 1").getBoundsInRoot().top).value
        assertEquals((notice.bottom - notice.top).value, moved, 0.5f, "first chat moved $moved dp, notice $notice")
    }
}
