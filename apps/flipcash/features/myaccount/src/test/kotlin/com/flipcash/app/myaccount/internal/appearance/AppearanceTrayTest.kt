package com.flipcash.app.myaccount.internal.appearance

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.theme.FlipcashPreview
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Appearance tray's card (spec T9, T13, C2): System, Light and Dark as one single-select group
 * that reports a pick and leaves the tray open, the preview and the "Use device colors" switch only
 * where the device has wallpaper colours, and Save below them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class AppearanceTrayTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val picks = mutableListOf<AppearanceOverride>()
    private val switches = mutableListOf<Boolean>()
    private var closes = 0
    private var saves = 0
    private var canSave by mutableStateOf(false)

    private fun show(
        theme: AppearanceOverride = AppearanceOverride.System,
        deviceColors: Boolean = true,
        deviceColorsSupported: Boolean = true,
    ) {
        composeRule.setContent {
            FlipcashPreview(showBackground = true) {
                var selected by remember { mutableStateOf(theme) }
                var colors by remember { mutableStateOf(deviceColors) }
                AppearanceTrayCard(
                    theme = selected,
                    deviceColors = colors,
                    deviceColorsSupported = deviceColorsSupported,
                    onThemeSelected = { picks += it; selected = it },
                    onDeviceColorsChanged = { switches += it; colors = it },
                    canSave = canSave,
                    onSave = { saves++ },
                    onClose = { closes++ },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private val options = listOf("System", "Light", "Dark")

    private fun segment(label: String) = composeRule.onNode(
        hasAnyAncestor(hasTestTag(AppearanceThemePickerTag)) and isToggleable() and
            hasText(label),
    )

    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    private val on = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
    private val off = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)

    @Test
    fun `the tray is titled Appearance with a Save below the controls`() {
        show()

        // The header may cross-fade a copy of its title, so ask for at least one.
        composeRule.onAllNodesWithText("Appearance").onFirst().assertIsDisplayed()
        val save = composeRule.onNodeWithTag(AppearanceSaveTag).assertIsDisplayed().fetchSemanticsNode()
        val lowest = composeRule.onNodeWithTag(AppearanceDeviceColorsTag).fetchSemanticsNode()
        assertTrue(save.boundsInRoot.top >= lowest.boundsInRoot.bottom, "Save is not below the switch")
        composeRule.onNodeWithText("Save").assertIsDisplayed()
    }

    @Test
    fun `Save is off until there is something to save`() {
        show()

        composeRule.onNodeWithTag(AppearanceSaveTag).assertIsNotEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(0, saves)

        canSave = true
        composeRule.onNodeWithTag(AppearanceSaveTag).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(1, saves)
        assertEquals(0, closes, "the card closes only when its host says so")
    }

    /** M8: at 200% text the card still ends in a whole, reachable Save. */
    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 2f)
    fun `at 200 percent text on a short phone Save is still on screen`() {
        canSave = true
        show()

        composeRule.onNodeWithTag(AppearanceSaveTag).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, saves)
    }

    @Test
    fun `the picker offers System, Light and Dark in order, each a radio button`() {
        show()

        val lefts = options.map { label ->
            segment(label).assertIsDisplayed().assert(radio).fetchSemanticsNode().boundsInRoot.left
        }
        assertEquals(lefts.sorted(), lefts, "segments out of order: $lefts")
    }

    @Test
    fun `the segments share the row's width equally`() {
        show()

        val widths = options.map { segment(it).fetchSemanticsNode().boundsInRoot.width }
        widths.forEach { assertEquals(widths.first(), it, 1f, "unequal segments: $widths") }
    }

    /**
     * Verify found "System" drawn as "Syst…" at 200% text on API 30 and 36. Semantics still report
     * the full string when the label is ellipsized, so this reads each label's laid-out text instead.
     */
    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `at 200 percent text on a narrow phone every label is drawn whole`() {
        show()

        options.forEach { label ->
            val text = composeRule.onNode(
                hasText(label) and hasAnyAncestor(hasTestTag(AppearanceThemePickerTag)) and
                    hasAnyAncestor(isToggleable()),
                useUnmergedTree = true,
            )
            val layouts = mutableListOf<TextLayoutResult>()
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(1, layout.lineCount, "$label wrapped")
            assertFalse(layout.isLineEllipsized(0), "$label is ellipsized")
            assertFalse(layout.hasVisualOverflow, "$label overflows its box")

            val drawn = text.fetchSemanticsNode().boundsInRoot
            val segment = segment(label).fetchSemanticsNode().boundsInRoot
            assertTrue(
                drawn.left >= segment.left && drawn.right <= segment.right,
                "$label at $drawn spills out of its segment $segment",
            )
        }
        val widths = options.map { segment(it).fetchSemanticsNode().boundsInRoot.width }
        widths.forEach { assertEquals(widths.first(), it, 1f, "unequal segments: $widths") }
    }

    @Test
    fun `exactly the stored theme is selected`() {
        show(theme = AppearanceOverride.Light)

        segment("Light").assert(on)
        segment("System").assert(off)
        segment("Dark").assert(off)
    }

    @Test
    fun `a pick is reported at once and the tray stays open`() {
        show()

        segment("Dark").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(AppearanceOverride.Dark), picks)
        assertEquals(0, closes)
        assertEquals(0, saves)
        segment("Dark").assert(on)
        segment("System").assert(off)
        composeRule.onNodeWithTag(AppearanceThemePickerTag).assertIsDisplayed()
    }

    @Test
    fun `tapping the selected segment keeps it selected`() {
        show(theme = AppearanceOverride.Dark)

        segment("Dark").performClick()
        composeRule.waitForIdle()

        segment("Dark").assert(on)
        assertEquals(0, closes)
    }

    @Test
    fun `with wallpaper colours the preview and the switch show, and the row toggles`() {
        show(deviceColors = true, deviceColorsSupported = true)

        composeRule.onNodeWithTag(AppearancePreviewTag).assertExists()
        composeRule.onNodeWithText("See you at 7").assertDoesNotExist() // decorative: no semantics
        composeRule.onNodeWithTag(AppearanceDeviceColorsTag)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(on)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(false), switches)
        composeRule.onNodeWithTag(AppearanceDeviceColorsTag).assert(off)
        assertEquals(0, closes)
    }

    @Test
    fun `without wallpaper colours only the theme picker shows`() {
        show(deviceColorsSupported = false)

        composeRule.onNodeWithTag(AppearanceThemePickerTag).assertIsDisplayed()
        composeRule.onNodeWithTag(AppearancePreviewTag).assertDoesNotExist()
        composeRule.onNodeWithTag(AppearanceDeviceColorsTag).assertDoesNotExist()
        composeRule.onNodeWithText("Use device colors").assertDoesNotExist()
    }
}
