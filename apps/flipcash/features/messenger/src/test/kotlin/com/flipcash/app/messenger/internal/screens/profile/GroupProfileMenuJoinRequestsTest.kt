package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashPreview
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Join Requests says how many are waiting on a line under its title, as iOS does. The rows are the
 * joined private page's own, so what follows it is Encryption: the menu has no Invite Links row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupProfileMenuJoinRequestsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val waiting = mutableStateOf(3)

    private fun show() = composeRule.setContent {
        FlipcashPreview {
            GroupProfileMenu(
                expanded = true,
                items = joinedPrivateMenuActions(isLobbyHost = true, waiting = waiting.value, canModerate = true),
                isPrivate = true,
                anchorHeight = 0.dp,
                onDismiss = {},
                onItem = {},
                onSilenced = {},
                onRemoved = {},
                waiting = waiting.value,
            )
        }
    }

    private fun bounds(text: String) =
        composeRule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test
    fun theWaitingCopyIsTheRowsSecondLine() {
        show()

        val title = bounds("Join Requests")
        val subtitle = bounds("3 people are waiting")
        assertTrue(subtitle.top >= title.bottom)
        assertTrue(subtitle.left == title.left)
        assertTrue(bounds("Encryption").top > subtitle.bottom)
    }

    @Test
    fun noInviteLinksRowAndNoGapWhereItWas() {
        show()

        composeRule.onNodeWithText("Invite Links", useUnmergedTree = true).assertDoesNotExist()
        val encryption = bounds("Encryption")
        // Less than a row's pitch below the waiting line, so no empty row sits between them.
        val pitch = bounds("Moderation").top - encryption.top
        assertTrue(encryption.top - bounds("3 people are waiting").bottom < pitch)
    }

    @Test
    fun withNobodyWaitingEncryptionIsTheFirstRow() {
        waiting.value = 0
        show()

        composeRule.onNodeWithText("Join Requests", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Invite Links", useUnmergedTree = true).assertDoesNotExist()
        val encryption = bounds("Encryption")
        assertTrue(bounds("Moderation").top > encryption.top)
        assertTrue(bounds("Report Group").top > bounds("Moderation").top)
    }

    @Test
    fun oneRequestReadsInTheSingular() {
        waiting.value = 1
        show()

        composeRule.onNodeWithText("1 person is waiting", useUnmergedTree = true).assertExists()
    }
}
