package com.flipcash.app.tipping

import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.tipping.internal.search.GroupSearchMotionState
import com.flipcash.app.tipping.internal.search.rememberGroupSearchMotion
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * Animations turned off in the system (animator scale 0) is Reduce Motion: the search's move is
 * cut as the system asks, and the title is back at once. An animation that ignored the scale and
 * ran at full speed anyway would still be moving a frame after Cancel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class GroupSearchMotionTest {

    /** What the platform hands the composition's coroutines when the animator scale is 0. */
    private val animationsOff = object : MotionDurationScale {
        override val scaleFactor: Float = 0f
    }

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>(effectContext = animationsOff)

    private var searching by mutableStateOf(true)
    private lateinit var motion: GroupSearchMotionState

    private fun setAnimatorScale(scale: Float) {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
    }

    private fun setMotion() {
        composeRule.setContent { motion = rememberGroupSearchMotion(searching) }
        composeRule.waitForIdle()
    }

    @Before
    fun reset() = setAnimatorScale(0f)

    @Test
    fun `with animations off Cancel brings the title back at once and does not play the move`() {
        setMotion()
        assertEquals(1f, motion.rise.value)
        assertEquals(0f, motion.barAlpha.value)

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { searching = false }
        composeRule.waitForIdle()
        repeat(FRAMES) { composeRule.mainClock.advanceTimeByFrame() }

        assertEquals(1f, motion.barAlpha.value, "the title is back after $FRAMES frames, not 150 ms later")
        assertEquals(0f, motion.rise.value, "the system's scale is honoured, not overridden")
    }

    @Test
    fun `with animations off opening hides the title at once`() {
        searching = false
        setMotion()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { searching = true }
        composeRule.waitForIdle()
        repeat(FRAMES) { composeRule.mainClock.advanceTimeByFrame() }

        assertEquals(0f, motion.barAlpha.value)
        assertEquals(1f, motion.rise.value)
    }

    private companion object {
        // Four 16 ms frames: far short of the 150 ms fade and the 200 ms ease, long enough for the
        // recomposition and the effect to run.
        const val FRAMES = 4
    }
}
