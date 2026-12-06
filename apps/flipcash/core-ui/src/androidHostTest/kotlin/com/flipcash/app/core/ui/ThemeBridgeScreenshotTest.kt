package com.flipcash.app.core.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.app.theme.internal.FlipcashLightColors
import com.getcode.theme.CodeTheme
import com.getcode.theme.ColorScheme
import com.getcode.theme.toMaterial3
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.theme.CodeSegmentedControl
import com.getcode.ui.theme.CodeToggleSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * The Material 3 bridge reaches every M3 component, so these render the ones the app uses under
 * [FlipcashTheme] in both appearances, write each to `build/screenshots/`, and check key pixels: the
 * container takes the Flipcash role (never the M3 baseline purple) and the label shows against it.
 *
 * Left at mdpi, so a dp is a pixel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class ThemeBridgeScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun buttonLabelShowsOnItsFill_dark() = buttonLabelShowsOnItsFill(dark = true)

    @Test
    fun buttonLabelShowsOnItsFill_light() = buttonLabelShowsOnItsFill(dark = false)

    @Test
    fun dropdownMenuTakesSurfaceContainer_dark() = dropdownMenuTakesSurfaceContainer(dark = true)

    @Test
    fun dropdownMenuTakesSurfaceContainer_light() = dropdownMenuTakesSurfaceContainer(dark = false)

    @Test
    fun modalBottomSheetTakesSurfaceContainerLow_dark() = modalBottomSheetTakesSurfaceContainerLow(dark = true)

    @Test
    fun modalBottomSheetTakesSurfaceContainerLow_light() = modalBottomSheetTakesSurfaceContainerLow(dark = false)

    @Test
    fun toggleSwitchTrackTakesSuccess_dark() = toggleSwitchTrackTakesSuccess(dark = true)

    @Test
    fun toggleSwitchTrackTakesSuccess_light() = toggleSwitchTrackTakesSuccess(dark = false)

    @Test
    fun secondaryContainerTakesFillSelected() {
        listOf(true, false).forEach { dark ->
            val colors = scheme(dark)
            val m3 = colors.toMaterial3()
            assertEquals("secondaryContainer, dark=$dark", colors.fillSelected, m3.secondaryContainer)
            assertEquals("onSecondaryContainer, dark=$dark", colors.textMain, m3.onSecondaryContainer)
        }
    }

    @Test
    fun segmentedControlLabelShowsOnItsSegment_dark() = segmentedControlLabelShowsOnItsSegment(dark = true)

    @Test
    fun segmentedControlLabelShowsOnItsSegment_light() = segmentedControlLabelShowsOnItsSegment(dark = false)

    /**
     * An M3 Text in a FlipcashButton's content slot reads the label colour the button provides. The
     * filled capsule takes `action`: white in dark, black in light.
     */
    private fun buttonLabelShowsOnItsFill(dark: Boolean) {
        val pixels = capture(dark, "flipcash_button") {
            FlipcashButton(
                modifier = Modifier.width(240.dp).testTag(TAG),
                onClick = {},
            ) {
                Text(text = "Share")
            }
        }
        val fill = pixels[pixels.width / 8, pixels.height / 2]
        assertNear("button fill", scheme(dark).action, fill)
        assertLabelShows("button label", pixels, fill)
    }

    private fun dropdownMenuTakesSurfaceContainer(dark: Boolean) {
        val pixels = capture(dark, "dropdown_menu") {
            Box {
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = {},
                    modifier = Modifier.testTag(TAG),
                ) {
                    DropdownMenuItem(text = { Text("Copy message") }, onClick = {})
                    DropdownMenuItem(text = { Text("Reply") }, onClick = {})
                }
            }
        }
        // The menu pads its items 8dp from the top, so the second row is container.
        val container = pixels[pixels.width / 2, 2]
        assertNear("menu container", scheme(dark).surfaceContainer, container)
        assertLabelShows("menu item label", pixels, container)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    private fun modalBottomSheetTakesSurfaceContainerLow(dark: Boolean) {
        val pixels = capture(dark, "modal_bottom_sheet") {
            ModalBottomSheet(
                onDismissRequest = {},
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                Box(modifier = Modifier.fillMaxWidth().height(160.dp).testTag(TAG)) {
                    Text(text = "Sheet content", modifier = Modifier.padding(24.dp))
                }
            }
        }
        val container = pixels[pixels.width - 8, pixels.height - 8]
        assertNear("sheet container", scheme(dark).surfaceContainerLow, container)
        assertLabelShows("sheet text", pixels, container)
    }

    private fun toggleSwitchTrackTakesSuccess(dark: Boolean) {
        val pixels = capture(dark, "toggle_switch") {
            CodeToggleSwitch(checked = true, modifier = Modifier.testTag(TAG), onCheckedChange = {})
        }
        // Checked, the thumb sits at the right end; 14dp left of centre is bare track.
        assertNear("checked track", scheme(dark).success, pixels[pixels.width / 2 - 14, pixels.height / 2])
    }

    private fun segmentedControlLabelShowsOnItsSegment(dark: Boolean) {
        val pixels = capture(dark, "segmented_control") {
            CodeSegmentedControl(
                options = listOf("System", "Light"),
                selected = "System",
                onSelectionChanged = {},
                modifier = Modifier.width(320.dp).testTag(TAG),
            ) { option ->
                Text(text = option)
            }
        }
        val container = pixels[pixels.width / 4, pixels.height / 2 - 12]
        assertNear("selected segment", scheme(dark).fillControl.compositeOver(scheme(dark).backgroundMain), container)
        assertLabelShows("selected segment label", pixels, container, right = pixels.width / 2)
    }

    private fun capture(dark: Boolean, name: String, content: @Composable () -> Unit): PixelMap {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Box(modifier = Modifier.background(CodeTheme.colors.backgroundMain).padding(24.dp)) {
                    content()
                }
            }
        }
        repeat(60) { composeRule.mainClock.advanceTimeByFrame() }
        val image = composeRule.onNodeWithTag(TAG).captureToImage()

        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, "theme_bridge_${name}_${if (dark) "dark" else "light"}.png")
        file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${image.width}x${image.height})")
        return image.toPixelMap()
    }

    private fun scheme(dark: Boolean): ColorScheme = if (dark) FlipcashDarkColors else FlipcashLightColors

    private fun assertNear(what: String, expected: Color, actual: Color) {
        val close = abs(expected.red - actual.red) <= TOLERANCE &&
            abs(expected.green - actual.green) <= TOLERANCE &&
            abs(expected.blue - actual.blue) <= TOLERANCE
        assertTrue("$what: expected $expected, was $actual", close)
    }

    /**
     * Some pixels inside the [inset] border, and left of [right], differ clearly in lightness from
     * [fill]: the label is drawn and visible. The inset keeps rounded corners, which show what is
     * behind the component, out of the count.
     */
    private fun assertLabelShows(
        what: String,
        pixels: PixelMap,
        fill: Color,
        right: Int = pixels.width,
        inset: Int = 12,
    ) {
        val fillLuminance = fill.luminance()
        var contrasting = 0
        for (y in inset until pixels.height - inset) {
            for (x in inset until right - inset) {
                if (abs(pixels[x, y].luminance() - fillLuminance) > 0.3f) contrasting++
            }
        }
        assertTrue("$what: no pixels contrast with the fill $fill", contrasting > 20)
    }

    private companion object {
        const val TAG = "bridge-subject"
        const val TOLERANCE = 2f / 255f
    }
}
