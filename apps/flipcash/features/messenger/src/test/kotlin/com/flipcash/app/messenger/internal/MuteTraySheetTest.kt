package com.flipcash.app.messenger.internal

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.flipcash.app.messenger.internal.screens.MuteChatSheet
import com.flipcash.app.messenger.internal.screens.MuteChoice
import com.flipcash.app.messenger.internal.screens.SilenceUserSheet
import com.flipcash.app.theme.FlipcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/**
 * Mute and Silence are select-then-confirm trays: a row only picks, the CTA applies the pick, reads
 * Unmute for "Never", and does nothing while the request is in flight.
 */
@RunWith(RobolectricTestRunner::class)
class MuteTraySheetTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val applied = mutableListOf<MuteChoice>()
    private var isMuted by mutableStateOf(true)
    private var isWorking by mutableStateOf(false)

    private fun showMute() {
        composeRule.setContent {
            FlipcashTheme {
                MuteChatSheet(isMuted = isMuted, isWorking = isWorking, onApply = { applied += it }, onDismiss = {})
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `a row picks, and only the CTA applies the pick`() {
        showMute()
        composeRule.onNodeWithTag("mute_chat_apply").assertIsNotEnabled()

        composeRule.onNodeWithTag("mute_chat_EightHours").performClick()
        composeRule.onNodeWithTag("mute_chat_EightHours").assertIsSelected()
        assertEquals(emptyList(), applied)

        composeRule.onNodeWithTag("mute_chat_apply").assertIsEnabled().performClick()

        assertEquals(listOf<MuteChoice>(MuteChoice.Mute(MuteOption.EightHours)), applied)
    }

    @Test
    fun `picking Never makes the CTA an Unmute`() {
        showMute()

        composeRule.onNodeWithTag("mute_chat_never").performClick()
        composeRule.onNode(hasTestTag("mute_chat_apply").and(hasText("Unmute", substring = true)), useUnmergedTree = false)
            .performClick()

        assertEquals(listOf<MuteChoice>(MuteChoice.Unmute), applied)
    }

    @Test
    fun `the CTA does nothing while the request is in flight`() {
        showMute()
        composeRule.onNodeWithTag("mute_chat_Forever").performClick()
        isWorking = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mute_chat_apply").performClick()

        assertEquals(emptyList(), applied)
    }

    @Test
    fun `a mute that lapses under the tray takes the Never row and its pick with it`() {
        showMute()
        composeRule.onNodeWithTag("mute_chat_never").performClick()

        isMuted = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mute_chat_never").assertDoesNotExist()
        composeRule.onNodeWithTag("mute_chat_apply").assertIsNotEnabled()
    }

    @Test
    fun `silence applies the picked length on Restrict`() {
        val silenced = mutableListOf<SilenceOption>()
        composeRule.setContent {
            FlipcashTheme {
                SilenceUserSheet(firstName = "Ada", isWorking = false, onSilence = { silenced += it }, onDismiss = {})
            }
        }
        composeRule.onNodeWithTag("silence_user_apply").assertIsNotEnabled()

        composeRule.onNodeWithTag("silence_user_OneWeek").performClick()
        composeRule.onNodeWithTag("silence_user_apply").performClick()

        assertEquals(listOf(SilenceOption.OneWeek), silenced)
    }
}
