package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.chat.ChatId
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
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PersonProfileActionsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val chatId = ChatId(ByteArray(32) { 7 })
    private var state by mutableStateOf(
        ChatProfileViewModel.State(dmChatId = chatId, dmExists = true, viewerStateResolved = true)
    )
    private val mute = mutableListOf<ChatId>()
    private val unmute = mutableListOf<ChatId>()
    private var shares = 0

    private fun show(fontScale: Float = 1f) {
        composeRule.setContent {
            FlipcashPreview {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    PersonProfileActions(
                        state = state,
                        muteWorking = false,
                        onMute = { mute.add(it) },
                        onUnmute = { unmute.add(it) },
                        onShare = { shares++ },
                    )
                }
            }
        }
    }

    @Test
    fun `a weekday deadline at double text size can grow above Share without overlapping it`() {
        state = state.copy(viewerState = ViewerState(mute = MuteState.Until(Clock.System.now() + 3.days)))
        show(fontScale = 2f)

        val button = composeRule.onNodeWithTag("chat-profile-mute").assertIsDisplayed().assertIsSelected()
        val share = composeRule.onNodeWithTag("profile-share").assertIsDisplayed()
        val deadlineBounds = button.getUnclippedBoundsInRoot()
        val shareBounds = share.getUnclippedBoundsInRoot()
        assertTrue(deadlineBounds.width > 112.dp)
        assertTrue(deadlineBounds.bottom < shareBounds.top)
        button.performClick()
        share.performClick()
        assertEquals(listOf(chatId), unmute)
        assertEquals(1, shares)
    }

    @Test
    fun `no DM or a block leaves Share on its own`() {
        state = state.copy(dmExists = false)
        show()
        composeRule.onNodeWithTag("chat-profile-mute").assertDoesNotExist()
        composeRule.onNodeWithTag("profile-share").performClick()

        composeRule.runOnIdle { state = state.copy(dmExists = true, isBlocked = true) }
        composeRule.onNodeWithTag("chat-profile-mute").assertDoesNotExist()
        composeRule.onNodeWithTag("profile-share").performClick()
        assertEquals(2, shares)
    }

    @Test
    fun `a timed mute speaks its deadline and tapping either muted state unmutes directly`() {
        state = state.copy(viewerState = ViewerState(mute = MuteState.Until(Clock.System.now() + 8.hours)))
        show()
        val button = composeRule.onNodeWithTag("chat-profile-mute")
        button.assertIsSelected()
        val config = button.fetchSemanticsNode().config
        assertTrue(config[SemanticsProperties.ContentDescription].single().startsWith("Muted until "))
        assertEquals("Unmute", config.getOrNull(SemanticsActions.OnClick)?.label)
        button.performClick()

        composeRule.runOnIdle { state = state.copy(viewerState = ViewerState(mute = MuteState.Forever)) }
        button.assertIsSelected().assertContentDescriptionEquals("Muted").performClick()
        assertEquals(listOf(chatId, chatId), unmute)
        assertTrue(mute.isEmpty())

        composeRule.runOnIdle {
            state = state.copy(viewerState = ViewerState(mute = MuteState.Until(Clock.System.now() - 1.hours)))
        }
        button.assertIsNotSelected().assertContentDescriptionEquals("Mute").performClick()
        assertEquals(listOf(chatId), mute)
    }
}
