package com.flipcash.app.messenger.internal.screens.profile

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.chat.MuteState
import com.flipcash.services.models.chat.ViewerState
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Mute button draws the viewer's first answer as it is, and animates only later changes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JoinedGroupMuteSeedTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var viewerState by mutableStateOf<ViewerState?>(null)

    private fun show() {
        composeRule.setContent {
            FlipcashPreview {
                JoinedGroupActions(
                    viewerState = viewerState,
                    muteWorking = false,
                    canEdit = true,
                    onMute = {},
                    onUnmute = {},
                    onEdit = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
    }

    private fun changeTo(state: ViewerState) {
        composeRule.runOnUiThread {
            viewerState = state
            Snapshot.sendApplyNotifications()
        }
        // Past recomposition and layout, and well short of the 200ms fade.
        repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
    }

    private fun button(): Bitmap =
        composeRule.onRoot().captureToImage().asAndroidBitmap()

    private fun settled(): Bitmap {
        composeRule.mainClock.advanceTimeBy(1_000)
        return button()
    }

    @Test
    fun aFirstAnswerOfMutedDoesNotFadeInFromMute() {
        show()

        changeTo(ViewerState(mute = MuteState.Forever))
        val first = button()

        assertTrue(first.sameAs(settled()))
    }

    @Test
    fun aLaterMuteStillFades() {
        viewerState = ViewerState()
        show()

        changeTo(ViewerState(mute = MuteState.Forever))
        val first = button()

        assertFalse(first.sameAs(settled()))
    }
}
