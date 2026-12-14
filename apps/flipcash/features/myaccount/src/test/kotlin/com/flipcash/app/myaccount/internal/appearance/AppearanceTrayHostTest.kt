package com.flipcash.app.myaccount.internal.appearance

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.theme.FlipcashPreview
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The presented tray's draft lifecycle (spec T13, T14, T16): it closes itself only after a
 * successful Save, and drops the draft however it is taken down, the activity being recreated
 * included. What the store does with a preview, a discard and a save is its own test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class AppearanceTrayHostTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val store = RecordingAppearanceStore()
    private var open by mutableStateOf(true)
    private var dismissals = 0
    private var disposals = 0
    private var removesOnDismiss = true

    private val viewModel = AppearanceTrayViewModel(store)

    private val content: @Composable () -> Unit = {
        FlipcashPreview(showBackground = true) {
            if (open) {
                AppearanceTray(
                    onDismiss = { dismissals++; if (removesOnDismiss) open = false },
                    viewModel = viewModel,
                )
                DisposableEffect(Unit) { onDispose { disposals++ } }
            }
        }
    }

    private fun show() {
        composeRule.setContent(content)
        composeRule.waitForIdle()
    }

    /** As in production, where the app rebuilds from its loading screen and the tray is not in it. */
    private fun recreateActivity() {
        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()
        assertTrue(disposals > 0, "the tray was never taken down, so this proves nothing")
        composeRule.onNodeWithTag(AppearanceSaveTag).assertDoesNotExist()
    }

    private fun reopenTray() {
        composeRule.activityRule.scenario.onActivity { it.setContent(content = content) }
        composeRule.waitForIdle()
    }

    private fun assertTrayShowsStoredChoices() {
        themeSegment("System").assertIsOn()
        composeRule.onNodeWithTag(AppearanceDeviceColorsTag).assertIsOn()
        composeRule.onNodeWithTag(AppearanceSaveTag).assertIsNotEnabled()
    }

    private fun themeSegment(label: String) = composeRule.onNode(
        hasAnyAncestor(hasTestTag(AppearanceThemePickerTag)) and isToggleable() and hasText(label),
    )

    private fun click(text: String) {
        composeRule.onNodeWithText(text).performClick()
        composeRule.waitForIdle()
    }

    private fun save() {
        composeRule.onNodeWithTag(AppearanceSaveTag).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun `a failed Save leaves the tray up, and a successful one closes it`() {
        store.saveSucceeds = false
        show()
        click("Dark")

        save()
        assertEquals(1, store.saves)
        assertEquals(0, dismissals)
        assertEquals(0, store.discards, "the draft a retry needs was dropped")

        store.saveSucceeds = true
        save()
        assertEquals(2, store.saves)
        assertEquals(1, dismissals)
    }

    @Test
    fun `the controls are off while a Save writes, and come back when it fails`() {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        show()
        click("Dark")
        save()

        assertControlsEnabled(false)
        click("Light")
        composeRule.onNodeWithTag(AppearanceDeviceColorsTag).performClick()
        save()
        assertEquals(1, store.previews.size, "a pick got through during the write")
        assertEquals(1, store.saves)

        write.complete(false)
        composeRule.waitForIdle()

        assertControlsEnabled(true)
        assertEquals(AppearanceOverride.Dark, store.settings.value?.theme, "the draft a retry needs changed")
        store.write = null
        save()
        assertEquals(2, store.saves)
        assertEquals(1, dismissals)
    }

    @Test
    fun `the controls stay off from a successful write until the tray is down`() {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        show()
        click("Dark")
        save()

        composeRule.mainClock.autoAdvance = false
        write.complete(true)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        assertEquals(0, dismissals, "the tray is already down, so this proves nothing")
        assertControlsEnabled(false)
        viewModel.selectTheme(AppearanceOverride.Light)
        viewModel.setDeviceColors(false)
        assertEquals(1, store.previews.size)

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(1, dismissals)
    }

    private fun assertControlsEnabled(enabled: Boolean) {
        val nodes = listOf("System", "Light", "Dark").map { themeSegment(it) } +
            composeRule.onNodeWithTag(AppearanceDeviceColorsTag)
        nodes.forEach { if (enabled) it.assertIsEnabled() else it.assertIsNotEnabled() }
    }

    @Test
    fun `a Save that lands with the tray dragged most of the way down still closes it, once`() =
        assertSaveClosesDuringDrag(dragged = 700f)

    @Test
    fun `a Save that lands with the tray barely dragged still closes it, once`() =
        assertSaveClosesDuringDrag(dragged = 60f)

    /** The write finishes while a finger holds the tray [dragged] px down, then springs it back. */
    private fun assertSaveClosesDuringDrag(dragged: Float) {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        show()
        click("Dark")
        save()

        composeRule.onNodeWithText("Appearance").performTouchInput {
            down(center)
            moveBy(Offset(0f, dragged))
        }
        composeRule.waitForIdle()
        write.complete(true)
        composeRule.waitForIdle()
        composeRule.onRoot().performTouchInput {
            moveBy(Offset(0f, -dragged))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, dismissals)
        assertTrue(viewModel.controlsEnabled.value, "the controls are still held for a tray that is gone")
    }

    @Test
    fun `a Save that finishes after the sheet has closed does not tell the host again`() {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        removesOnDismiss = false
        show()
        click("Dark")
        save()
        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissals)

        write.complete(true)
        composeRule.waitForIdle()

        assertEquals(1, dismissals)
    }

    @Test
    fun `the host taking the tray down as a Save closes it is not told the tray closed`() {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        show()
        click("Dark")
        save()

        composeRule.mainClock.autoAdvance = false
        write.complete(true)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(0, dismissals, "the tray is already down, so this proves nothing")

        open = false
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertTrue(disposals > 0)
        assertEquals(0, dismissals)
    }

    @Test
    fun `closing with the X drops the draft`() {
        show()
        click("Dark")

        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissals)
        assertEquals(1, store.discards)
        assertEquals(0, store.saves)
    }

    @Test
    fun `the host taking the tray down drops the draft`() {
        show()
        click("Dark")

        open = false
        composeRule.waitForIdle()

        assertEquals(1, store.discards)
    }

    @Test
    fun `a recreated activity drops the draft, and a reopened tray starts clean`() {
        show()
        click("Dark")
        composeRule.onNodeWithTag(AppearanceDeviceColorsTag).performClick()
        composeRule.waitForIdle()
        assertEquals(AppearanceSettings(AppearanceOverride.Dark, deviceColors = false), store.settings.value)

        recreateActivity()

        assertEquals(1, store.discards)
        assertEquals(AppearanceSettings(), store.settings.value)
        reopenTray()
        assertTrayShowsStoredChoices()
    }

    @Test
    fun `a recreated activity leaves a running Save to finish`() {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        show()
        click("Dark")
        save()

        recreateActivity()
        assertEquals(1, store.discards)
        write.complete(false)
        composeRule.waitForIdle()

        assertEquals(1, store.saves)
        assertEquals(0, dismissals)
        assertTrue(viewModel.controlsEnabled.value)
        assertEquals(AppearanceSettings(), store.settings.value)
        reopenTray()
        assertTrayShowsStoredChoices()
    }

    @Test
    fun `a swipe that springs back keeps the draft`() {
        show()
        click("Dark")

        composeRule.onNodeWithText("Appearance").performTouchInput {
            down(center)
            moveBy(Offset(0f, 60f))
        }
        composeRule.waitForIdle()
        composeRule.onRoot().performTouchInput {
            moveBy(Offset(0f, -60f))
            up()
        }
        composeRule.waitForIdle()

        assertEquals(0, dismissals)
        assertEquals(0, disposals)
        assertEquals(0, store.discards)
        assertEquals(AppearanceOverride.Dark, store.settings.value?.theme)
    }
}
