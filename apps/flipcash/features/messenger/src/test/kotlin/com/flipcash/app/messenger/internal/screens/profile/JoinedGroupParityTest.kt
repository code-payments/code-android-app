package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.ViewerState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/** What a joined private group's page shows for the states parity review found differing from iOS. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JoinedGroupParityTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var viewerState by mutableStateOf<ViewerState?>(null)
    private var muteTaps = 0
    private var unmuteTaps = 0

    private fun showActions(resolved: Boolean = true) {
        composeRule.setContent {
            FlipcashPreview {
                JoinedGroupActions(
                    viewerState = viewerState,
                    resolved = resolved,
                    muteWorking = false,
                    canEdit = true,
                    onMute = { muteTaps++ },
                    onUnmute = { unmuteTaps++ },
                    onEdit = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun mute() = composeRule.onNodeWithTag("group-info-mute")

    @Test
    fun `a member stored with no viewer state is offered Mute`() {
        showActions(resolved = true)

        mute().assertContentDescriptionEquals("Mute")
        mute().performClick()

        assertEquals(1, muteTaps)
    }

    @Test
    fun `Mute is held back until the chat has loaded`() {
        showActions(resolved = false)

        assertTrue(composeRule.onAllNodesWithTag("group-info-mute").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `an unmuted group's button is not selected`() {
        viewerState = ViewerState()
        showActions()

        mute().assertIsNotSelected()
    }

    @Test
    fun `a muted group's button is selected and says it unmutes`() {
        viewerState = ViewerState(mute = MuteState.Forever)
        showActions()

        mute().assertIsSelected()
        val label = mute().fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label
        assertEquals("Unmute", label)
    }

    @Test
    fun `a timed mute is read out as muted until its deadline`() {
        viewerState = ViewerState(mute = MuteState.Until(Clock.System.now() + 50.hours))
        showActions()

        val spoken = mute().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
        assertTrue(spoken.orEmpty().single().startsWith("Muted until "), "spoken: $spoken")
    }

    @Test
    fun `a timed mute's deadline takes one line`() {
        viewerState = ViewerState(mute = MuteState.Until(Clock.System.now() + 50.hours))
        showActions()

        // 56dp of button, 8dp of gap and a single line of label.
        val height = mute().getUnclippedBoundsInRoot().height
        assertTrue(height < 90.dp, "column is $height tall")
    }

    @Test
    fun `the button and Edit stay where they are when the deadline appears`() {
        viewerState = ViewerState()
        showActions()
        val muteBefore = mute().getUnclippedBoundsInRoot()
        val editBefore = composeRule.onNodeWithTag("group-info-edit").getUnclippedBoundsInRoot()

        composeRule.runOnIdle { viewerState = ViewerState(mute = MuteState.Until(Clock.System.now() + 50.hours)) }
        composeRule.waitForIdle()

        assertEquals(muteBefore, mute().getUnclippedBoundsInRoot())
        assertEquals(editBefore, composeRule.onNodeWithTag("group-info-edit").getUnclippedBoundsInRoot())
    }

    @Test
    fun `Leave Group shows progress while the leave is out`() {
        composeRule.setContent { FlipcashPreview { JoinedLeaveRow(leaving = true, onClick = {}) } }

        assertEquals(
            1,
            composeRule.onAllNodesWithTag("chat-profile-leave-progress", useUnmergedTree = true)
                .fetchSemanticsNodes().size,
        )
    }

    @Test
    fun `Leave Group shows no progress before it is asked`() {
        composeRule.setContent { FlipcashPreview { JoinedLeaveRow(leaving = false, onClick = {}) } }

        assertTrue(
            composeRule.onAllNodesWithTag("chat-profile-leave-progress", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun `a partial roster's heading says how many members it opens`() {
        var opened = 0
        composeRule.setContent { FlipcashPreview { JoinedMembersHeading(count = 12, onClick = { opened++ }) } }

        composeRule.onNodeWithText("12", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithContentDescription("See all 12 members").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun `a whole roster's heading has no count`() {
        composeRule.setContent { FlipcashPreview { JoinedMembersHeading(count = 3, onClick = null) } }

        composeRule.onNodeWithText("Members").assertExists()
        composeRule.onNodeWithText("3", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a member with no photo is drawn with their initials`() {
        val member = ChatMember(listOf(7.toByte()), UserProfile.Empty.copy(displayName = "Ada Lovelace", profilePicture = null), emptyList())
        composeRule.setContent { FlipcashPreview { JoinedMemberAvatar(member = member, name = "Ada Lovelace") } }

        composeRule.onNodeWithText("AL", useUnmergedTree = true).assertExists()
    }
}
