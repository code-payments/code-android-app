package com.getcode.ui.components.text

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.getcode.theme.DesignSystem
import com.getcode.utils.network.NetworkState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Withdraw v2 amount entry draws a typed key at once (spec §7 A7). These render the same amount twice,
 * once with `digitTransitions = false` and once with the default, on a clock the test holds still, and
 * compare what is drawn frame by frame after each key.
 *
 * The default column is the negative control: it must show a frame that is neither the picture before
 * the key nor the settled one, or the sampling here could not tell a rolled digit from an instant one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AmountDigitTransitionsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val helper = NumberInputHelper()
    private var uiModel by mutableStateOf(AmountAnimatedInputUiModel())

    private fun setUp(alignment: Alignment.Horizontal) {
        helper.reset()
        uiModel = AmountAnimatedInputUiModel(amountData = helper.getFormattedStringForAnimation(includeCommas = true))
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DesignSystem {
                Column(Modifier.fillMaxWidth()) {
                    amountColumn(INSTANT, alignment, digitTransitions = false)
                    amountColumn(ROLLING, alignment, digitTransitions = true)
                }
            }
        }
        settle()
    }

    @androidx.compose.runtime.Composable
    private fun amountColumn(tag: String, alignment: Alignment.Horizontal, digitTransitions: Boolean) {
        AmountArea(
            modifier = Modifier.fillMaxWidth().testTag(tag),
            amountPrefix = "$",
            amountText = "",
            isAnimated = true,
            isClickable = false,
            uiModel = uiModel,
            horizontalAlignment = alignment,
            digitTransitions = digitTransitions,
            networkState = NetworkState.Default,
        )
    }

    /** Runs the clock far past every enter, exit and size animation. */
    private fun settle() {
        repeat(SETTLE_FRAMES) { composeRule.mainClock.advanceTimeByFrame() }
    }

    private fun picture(tag: String): Int {
        val bitmap = composeRule.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.contentHashCode()
    }

    private class Key(val label: String, val press: NumberInputHelper.() -> Unit)

    private fun digit(n: Int) = Key("$n") { onNumber(n) }
    private val point = Key(".") { onDot() }

    /** Starts on a non-zero digit: "5", "5.", "5.1", "5.10". */
    private val fromDigit = listOf(digit(5), point, digit(1), digit(0))

    /** Starts from the "$0" placeholder: "0.", "0.1", "0.10". */
    private val fromZero = listOf(point, digit(1), digit(0))

    /** What each column drew in each frame after one key, and the picture before it and after settling. */
    private class Trace(val before: Int, val frames: List<Int>, val settled: Int)

    private fun press(key: Key): Map<String, Trace> {
        val before = mapOf(INSTANT to picture(INSTANT), ROLLING to picture(ROLLING))
        composeRule.runOnUiThread {
            key.press(helper)
            uiModel = uiModel.copy(
                amountDataLast = uiModel.amountData,
                amountData = helper.getFormattedStringForAnimation(includeCommas = true),
                lastPressedBackspace = false,
            )
        }
        val frames = mutableMapOf(INSTANT to mutableListOf<Int>(), ROLLING to mutableListOf<Int>())
        repeat(SAMPLED_FRAMES) {
            composeRule.mainClock.advanceTimeByFrame()
            frames.getValue(INSTANT) += picture(INSTANT)
            frames.getValue(ROLLING) += picture(ROLLING)
        }
        settle()
        return listOf(INSTANT, ROLLING).associateWith {
            Trace(before.getValue(it), frames.getValue(it), picture(it))
        }
    }

    private fun typeAndCheck(alignment: Alignment.Horizontal, keys: List<Key>) {
        setUp(alignment)
        assertEquals(
            picture(INSTANT), picture(ROLLING),
            "the untouched \$0 placeholder differs between instant and rolling",
        )
        var sawRollingIntermediate = false
        for (key in keys) {
            val traces = press(key)
            val instant = traces.getValue(INSTANT)
            val rolling = traces.getValue(ROLLING)

            assertNotEquals(instant.before, instant.settled, "key ${key.label} changed nothing on screen")
            // One frame of lag is the existing LaunchedEffect hand-off; from the third frame on the
            // instant column must already be what it will rest at.
            instant.frames.drop(LAG_FRAMES).forEachIndexed { i, frame ->
                assertEquals(
                    instant.settled, frame,
                    "key ${key.label}: instant column was still moving at frame ${i + LAG_FRAMES + 1}",
                )
            }
            // Same final picture whether or not the digit rolled in.
            assertEquals(
                instant.settled, rolling.settled,
                "key ${key.label}: settled pictures differ between instant and rolling",
            )
            sawRollingIntermediate = sawRollingIntermediate ||
                rolling.frames.drop(LAG_FRAMES).any { it != rolling.settled }
        }
        assertTrue(
            sawRollingIntermediate,
            "negative control: the default column never drew a frame between before and settled, so this sampling cannot see a roll",
        )
    }

    @Test
    fun `typed digits appear at once with the amount at the start`() = typeAndCheck(Alignment.Start, fromDigit)

    @Test
    fun `typed digits appear at once with the amount centred`() = typeAndCheck(Alignment.CenterHorizontally, fromDigit)

    @Test
    fun `a decimal typed from zero appears at once with the amount at the start`() = typeAndCheck(Alignment.Start, fromZero)

    @Test
    fun `a decimal typed from zero appears at once with the amount centred`() = typeAndCheck(Alignment.CenterHorizontally, fromZero)

    private companion object {
        const val INSTANT = "instant"
        const val ROLLING = "rolling"
        const val SAMPLED_FRAMES = 40
        const val SETTLE_FRAMES = 180
        const val LAG_FRAMES = 2
    }
}
