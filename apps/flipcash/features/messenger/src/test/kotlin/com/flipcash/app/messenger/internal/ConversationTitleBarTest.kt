package com.flipcash.app.messenger.internal

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.flipcash.app.messenger.internal.screens.components.ChatTopBar
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.models.ChatAction
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.ViewerState
import com.getcode.navigation.core.CodeNavigator
import io.mockk.mockk
import io.mockk.verify
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The conversation bar's title opens the subject's profile. It is the whole title row, so it draws
 * no indication — an unbounded ripple centred on a row that wide washed across the bar on every
 * tap. Dropping a ripple is easy to do by dropping the click's semantics with it, which is what
 * these hold in place: the row still announces itself as a button and still acts on a tap.
 */
@RunWith(RobolectricTestRunner::class)
// Native graphics so text measures at its real width; legacy mode lays a long title out on one line.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class ConversationTitleBarTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val group = ChatSubject.Group(
        chatId = ChatId(byteArrayOf(1)),
        groupTitle = "Bad Boys",
        picture = null,
        memberCount = 412L,
        rules = null,
        isMember = true,
    )

    private val navigator = mockk<CodeNavigator>(relaxed = true)

    private val longTitle = "The Extraordinarily Long Name Of A Group That Keeps Going"

    private fun show(
        subject: ChatSubject = group,
        viewerState: ViewerState? = null,
        onAction: (ChatAction) -> Unit = {},
    ) {
        composeTestRule.setContent {
            FlipcashPreview {
                ChatTopBar(
                    navigator = navigator,
                    state = ChatViewModel.State(
                        chatType = ChatType.GROUP,
                        subject = subject,
                        viewer = ViewerSlice(viewerState = viewerState),
                    ),
                    onBarHeightChange = {},
                    chatActionHandler = onAction,
                    dispatch = {},
                )
            }
        }
    }

    @Test
    fun `the title still announces itself as a button`() {
        show()

        composeTestRule.onNodeWithText("Bad Boys").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        )
    }

    @Test
    fun `tapping the title opens the profile`() {
        val actions = mutableListOf<ChatAction>()
        show(onAction = { actions += it })

        composeTestRule.onNodeWithText("Bad Boys").assert(hasClickAction()).performClick()

        assertEquals(listOf<ChatAction>(ChatAction.ViewProfile), actions.toList())
    }

    /**
     * The back arrow is M3's 48dp target and the title row with the avatar starts past it. A tap
     * that lands in that gap is aimed at back (nothing else is there), so it goes back rather than
     * doing nothing, and a thumb reaching for back has the whole strip left of the avatar to land in.
     */
    @Test
    fun `tapping between the back arrow and the avatar goes back`() {
        val actions = mutableListOf<ChatAction>()
        show(onAction = { actions += it })
        val back = bounds("action_back")
        val title = bounds("chat_title")
        assertTrue(title.left > back.right, "a gap separates back from the title row")

        composeTestRule.onRoot().performTouchInput {
            click(Offset((back.right + title.left) / 2, back.center.y))
        }

        verify(exactly = 1) { navigator.pop() }
        assertEquals(emptyList(), actions.toList())
    }

    @Test
    fun `tapping the corner outside the back circle goes back`() {
        show()
        val back = bounds("action_back")

        // Inside the arrow's 48dp target but outside the 40dp circle that clips its own click.
        composeTestRule.onRoot().performTouchInput { click(Offset(back.left + 2f, back.top + 2f)) }

        verify(exactly = 1) { navigator.pop() }
    }

    /** The arrow's own click and the expanded target around it must not both fire. */
    @Test
    fun `tapping the back arrow goes back once`() {
        show()

        composeTestRule.onRoot().performTouchInput { click(bounds("action_back").center) }

        verify(exactly = 1) { navigator.pop() }
    }

    /**
     * The bar is a fixed 64dp, so a title that wraps has its extra lines clipped by it. Muted, so the
     * bell takes its share of the row too.
     */
    @Test
    fun `a long title stays on one line`() {
        show(
            subject = group.copy(groupTitle = longTitle),
            viewerState = ViewerState(mute = MuteState.Forever, version = 1L),
        )

        assertEquals(1, composeTestRule.textLayout(longTitle).lineCount)
    }

    /** A node's bounds in root pixels. */
    private fun bounds(tag: String): Rect =
        composeTestRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun AndroidComposeTestRule<*, *>.textLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }
}
