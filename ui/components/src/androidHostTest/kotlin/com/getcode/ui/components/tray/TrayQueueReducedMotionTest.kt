package com.getcode.ui.components.tray

import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.getcode.navigation.scenes.InWindowSheetState
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.DesignSystem
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A queued tray in an in-window sheet with animations off (animator duration scale 0, Android's
 * reduced motion): the hand-off swaps the trays in place, so nothing slides. This checks only that
 * nothing moves. The swap is a cut, not the cross-fade iOS plays under Reduce Motion, and adding
 * one is still open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrayQueueReducedMotionTest {

    /** What the platform hands the composition's coroutines when the animator scale is 0. */
    private val animationsOff = object : MotionDurationScale {
        override val scaleFactor: Float = 0f
    }

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>(effectContext = animationsOff)

    private lateinit var flow: TrayFlow<String>

    @Before
    fun animationsOff() = setAnimatorScale(0f)

    @After
    fun animationsOn() = setAnimatorScale(1f)

    @Test
    fun `with animations off, a queued tray takes the last one's place without sliding`() {
        composeRule.setContent {
            DesignSystem {
                val state: InWindowSheetState = rememberInWindowSheetState()
                InWindowTraySheet(state = state, onDismissRequest = {}) {
                    val flow = rememberTrayFlow(root = "bob", upcoming = listOf("carol"))
                    this@TrayQueueReducedMotionTest.flow = flow
                    TrayStack(flow = flow, onClose = { state.dismiss() }, actions = { emptyList() }) { name ->
                        TrayPage(title = "Invite @$name")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val restingTop = assertNotNull(topOf("Invite @bob"))

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithContentDescription("Close").performClick()
        val tops = mutableListOf<Pair<Float?, Float?>>()
        var frames = 0
        while (topOf("Invite @carol") == null && frames < MaxFrames) {
            tops += topOf("Invite @bob") to topOf("Invite @carol")
            composeRule.mainClock.advanceTimeByFrame()
            frames += 1
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        val moved = tops.flatMap { listOfNotNull(it.first, it.second) }.filter { kotlin.math.abs(it - restingTop) > 1f }
        assertEquals(emptyList(), moved, "a tray slid during the hand-off, over $frames frames")
        assertEquals(restingTop, assertNotNull(topOf("Invite @carol")), 1f)
        assertEquals(null, topOf("Invite @bob"))
    }

    private fun topOf(text: String): Float? =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top

    private fun setAnimatorScale(scale: Float) {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
    }

    private companion object {
        const val MaxFrames = 3_000 / 16
    }
}
