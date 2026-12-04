package com.getcode.ui.components

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

// Native graphics so text measures with the real face; legacy mode stubs glyph sizes.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BadgeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `counts up to 99 read as the number`() {
        assertEquals("1", unreadCountLabel(1))
        assertEquals("99", unreadCountLabel(99))
    }

    @Test
    fun `counts over 99 read 99+`() {
        assertEquals("99+", unreadCountLabel(100))
        assertEquals("99+", unreadCountLabel(150))
    }

    @Test
    fun `badge shows 99 at 99`() = assertBadgeText(count = 99, expected = "99")

    @Test
    fun `badge caps at 99+ at 100`() = assertBadgeText(count = 100, expected = "99+")

    @Test
    fun `badge caps at 99+ at 150`() = assertBadgeText(count = 150, expected = "99+")

    private fun assertBadgeText(count: Int, expected: String) {
        composeTestRule.setContent { DesignSystem { Badge(count = count) } }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(expected).assertExists()
    }
}
