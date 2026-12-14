package com.flipcash.app.myaccount.internal.appearance

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The theme picker outlines the selected segment, and only that one, in `action`. A border has no
 * semantics, so this reads the drawn pixels: a column down the top quarter of each segment, above
 * its label.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class AppearanceThemePickerBorderTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var outline = 0

    @Test
    fun `light outlines only the selected segment`() = assertOutlineFollowsSelection(dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun `dark outlines only the selected segment`() = assertOutlineFollowsSelection(dark = true)

    private fun assertOutlineFollowsSelection(dark: Boolean) {
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                outline = CodeTheme.colors.action.toArgb()
                var selected by remember { mutableStateOf(AppearanceOverride.Light) }
                Box(Modifier.background(CodeTheme.colors.backgroundMain).padding(16.dp)) {
                    AppearanceThemePicker(selected = selected, onSelected = { selected = it })
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf("Light"), outlined())

        for (label in listOf("Dark", "System")) {
            segment(label).performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(label), outlined())
        }
    }

    @Test
    fun `light looks the same while a save holds the picker off`() = assertDisabledLooksTheSame(dark = false)

    @Test
    @Config(qualifiers = "+night")
    fun `dark looks the same while a save holds the picker off`() = assertDisabledLooksTheSame(dark = true)

    private fun assertDisabledLooksTheSame(dark: Boolean) {
        var enabled by mutableStateOf(true)
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Box(Modifier.background(CodeTheme.colors.backgroundMain).padding(16.dp)) {
                    AppearanceThemePicker(selected = AppearanceOverride.Light, onSelected = {}, enabled = enabled)
                }
            }
        }
        composeRule.waitForIdle()
        val before = draw()

        enabled = false
        composeRule.waitForIdle()

        segment("Light").assertIsNotEnabled()
        assertTrue(before.sameAs(draw()), "the disabled picker is drawn differently")
    }

    private fun draw(): Bitmap {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        return Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            .also { root.draw(Canvas(it)) }
    }

    private fun segment(label: String) = composeRule.onNode(
        hasAnyAncestor(hasTestTag(AppearanceThemePickerTag)) and isToggleable() and hasText(label),
    )

    private fun outlined(): List<String> {
        val bitmap = draw()
        return listOf("System", "Light", "Dark").filter { label ->
            val bounds = segment(label).fetchSemanticsNode().boundsInRoot
            val x = bounds.center.x.roundToInt()
            val top = bounds.top.roundToInt()
            (top until top + (bounds.height / 4).roundToInt()).any { y ->
                isOutline(bitmap.getPixel(x, y))
            }
        }
    }

    private fun isOutline(argb: Int): Boolean =
        listOf(16, 8, 0).all { shift -> abs((outline shr shift and 0xFF) - (argb shr shift and 0xFF)) <= 8 }
}
