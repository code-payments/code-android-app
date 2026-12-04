package com.flipcash.shared.chat.ui

import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.time.Clock

/**
 * The chat row's trailing time and unread marker: unread draws a 9dp dot and never a count (the
 * Chats tab's badge carries the count), and a read chat draws neither.
 */
@RunWith(RobolectricTestRunner::class)
class ChatRowTrailingTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `an unread chat draws a 9dp dot and no count`() {
        composeRule.setContent {
            DesignSystem { ChatRowTrailing(lastActivity = Clock.System.now(), unreadCount = 12) }
        }
        composeRule.onNodeWithTag(UNREAD_DOT_TAG).assertWidthIsEqualTo(9.dp).assertHeightIsEqualTo(9.dp)
        assertEquals(0, composeRule.onAllNodesWithText("12").fetchSemanticsNodes().size)
    }

    @Test
    fun `an unread chat whose count is unknown still draws the dot`() {
        composeRule.setContent {
            DesignSystem { ChatRowTrailing(lastActivity = null, unreadCount = null) }
        }
        composeRule.onNodeWithTag(UNREAD_DOT_TAG).assertWidthIsEqualTo(9.dp)
    }

    @Test
    fun `a read chat draws no dot`() {
        composeRule.setContent {
            DesignSystem { ChatRowTrailing(lastActivity = Clock.System.now(), unreadCount = 0) }
        }
        composeRule.onNodeWithTag(UNREAD_DOT_TAG).assertDoesNotExist()
    }
}
