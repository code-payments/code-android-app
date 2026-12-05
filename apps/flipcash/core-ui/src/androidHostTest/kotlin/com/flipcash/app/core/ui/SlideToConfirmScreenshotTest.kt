package com.flipcash.app.core.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.SlideToConfirm
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the swipe in every state (idle, pressed, held at half and at 80% of its travel,
 * disabled, loading, success) to `build/screenshots/slide_to_confirm_<appearance>_<scale>.png`,
 * to set beside iOS's swipe PR. A held drag is a finger that has not lifted, so nothing commits.
 * Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w420dp-h1100dp-xhdpi")
class SlideToConfirmScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private enum class State { Idle, Pressed, Half, Most, Disabled, Loading, Success }

    @Test
    fun dark_1x() = render(dark = true, fontScale = 1f)

    @Test
    fun dark_2x() = render(dark = true, fontScale = 2f)

    @Test
    fun light_1x() = render(dark = false, fontScale = 1f)

    private fun render(dark: Boolean, fontScale: Float) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    Column(
                        modifier = Modifier
                            .testTag(ROOT)
                            .background(CodeTheme.colors.backgroundMain)
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        State.entries.forEach { state ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    state.name,
                                    Modifier.width(NAME_WIDTH),
                                    color = CodeTheme.colors.textSecondary,
                                    style = CodeTheme.typography.caption,
                                )
                                Box(Modifier.width(TRACK_WIDTH).testTag(state.name)) {
                                    SlideToConfirm(
                                        onConfirm = {},
                                        enabled = state != State.Disabled,
                                        isLoading = state == State.Loading,
                                        isSuccess = state == State.Success,
                                        label = LABEL,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }

        // The finger lands on the thumb at rest and stays down.
        val travel = with(composeRule.density) { (TRACK_WIDTH - THUMB_ALLOWANCE).toPx() }
        hold(State.Pressed, 0f)
        hold(State.Half, travel * 0.5f)
        hold(State.Most, travel * 0.8f)
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }

        val image = composeRule.onNodeWithTag(ROOT).captureToImage()
        val appearance = if (dark) "dark" else "light"
        val file = File(File("build/screenshots").apply { mkdirs() }, "slide_to_confirm_${appearance}_${fontScale.toInt()}x.png")
        file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${image.width}x${image.height})")
    }

    private fun hold(state: State, distance: Float) {
        composeRule.onNodeWithTag(state.name).performTouchInput {
            val start = Offset(with(density) { THUMB_GRIP.toPx() }, centerY)
            // One finger per swipe, each held down.
            down(state.ordinal, start)
            if (distance > 0f) {
                // Past the touch slop in small steps, as a finger moves.
                val steps = 12
                repeat(steps) { moveBy(state.ordinal, Offset(distance / steps, 0f)) }
            }
        }
    }

    private companion object {
        const val ROOT = "swipes"
        const val LABEL = "Swipe to Send"
        val NAME_WIDTH = 80.dp
        val TRACK_WIDTH = 300.dp

        /** Where a finger lands on the resting thumb, from the track's leading edge. */
        val THUMB_GRIP = 36.dp

        /** The track width the thumb can't travel: its own width and the insets either side. */
        val THUMB_ALLOWANCE = 92.dp
    }
}
