package com.flipcash.app.core.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.util.resources.icons.CentralIcon
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders every FlipcashButton style and size in every state (idle with a short and a long label,
 * pressed, disabled, loading, success) to `build/screenshots/flipcash_buttons_<appearance>_<scale>.png`,
 * in both appearances at font scale 1 and 2, to set beside iOS's button PR. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1400dp-h760dp-xhdpi")
class FlipcashButtonScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class Variant(val name: String, val style: FlipcashButtonStyle, val size: FlipcashButtonSize)

    private enum class State { Short, Idle, Pressed, Disabled, Loading, Success }

    private val variants = listOf(
        Variant("Filled", FlipcashButtonStyle.Filled, FlipcashButtonSize.Regular),
        Variant("Filled compact", FlipcashButtonStyle.Filled, FlipcashButtonSize.Compact),
        Variant("Subtle", FlipcashButtonStyle.Subtle, FlipcashButtonSize.Regular),
        Variant("Subtle compact", FlipcashButtonStyle.Subtle, FlipcashButtonSize.Compact),
        Variant("Filled05", FlipcashButtonStyle.Filled05, FlipcashButtonSize.Regular),
        Variant("TextLink", FlipcashButtonStyle.TextLink, FlipcashButtonSize.Regular),
        Variant("Icon", FlipcashButtonStyle.Icon(CentralIcon.shareOs), FlipcashButtonSize.Regular),
        Variant("Destructive", FlipcashButtonStyle.Destructive, FlipcashButtonSize.Regular),
    )

    @Test
    fun dark_1x() = render(dark = true, fontScale = 1f)

    @Test
    fun dark_2x() = render(dark = true, fontScale = 2f)

    @Test
    fun light_1x() = render(dark = false, fontScale = 1f)

    @Test
    fun light_2x() = render(dark = false, fontScale = 2f)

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
                            .padding(ButtonMetrics.HorizontalInset),
                        verticalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap)) {
                            Text("", Modifier.width(NAME_WIDTH))
                            State.entries.forEach { state ->
                                Text(state.name, Modifier.width(CELL_WIDTH), color = CodeTheme.colors.textSecondary)
                            }
                        }
                        variants.forEachIndexed { index, variant ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(variant.name, Modifier.width(NAME_WIDTH), color = CodeTheme.colors.textSecondary)
                                State.entries.forEach { state ->
                                    FlipcashButton(
                                        text = if (state == State.Short) SHORT_LABEL else LONG_LABEL,
                                        modifier = Modifier.width(CELL_WIDTH).testTag("$index-$state"),
                                        style = variant.style,
                                        size = variant.size,
                                        enabled = state != State.Disabled,
                                        isLoading = state == State.Loading,
                                        isSuccess = state == State.Success,
                                    ) {}
                                }
                            }
                        }
                    }
                }
            }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }
        variants.indices.forEach { index ->
            composeRule.onNodeWithTag("$index-${State.Pressed}").performTouchInput { down(index, center) }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }

        val image = composeRule.onNodeWithTag(ROOT).captureToImage()
        val appearance = if (dark) "dark" else "light"
        val file = File(File("build/screenshots").apply { mkdirs() }, "flipcash_buttons_${appearance}_${fontScale.toInt()}x.png")
        file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${image.width}x${image.height})")
    }

    private companion object {
        const val ROOT = "buttons"
        const val SHORT_LABEL = "Next"
        const val LONG_LABEL = "Continue to Withdrawal Confirmation"
        val NAME_WIDTH = 110.dp
        val CELL_WIDTH = 190.dp
    }
}
