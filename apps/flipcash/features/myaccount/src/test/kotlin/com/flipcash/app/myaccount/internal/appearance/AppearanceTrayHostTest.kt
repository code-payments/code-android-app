package com.flipcash.app.myaccount.internal.appearance

import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
 * successful Save, and drops the draft however it is taken down, except by the activity being
 * recreated. What the store does with a preview, a discard and a save is its own test.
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

    private fun show() {
        composeRule.setContent {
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
        composeRule.waitForIdle()
    }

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
        val nodes = listOf("System", "Light", "Dark").map { label ->
            composeRule.onNode(
                hasAnyAncestor(hasTestTag(AppearanceThemePickerTag)) and isToggleable() and hasText(label),
            )
        } + composeRule.onNodeWithTag(AppearanceDeviceColorsTag)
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
    fun `a recreated activity keeps the draft`() {
        show()
        click("Dark")

        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()

        assertTrue(disposals > 0, "the tray was never taken down, so this proves nothing")
        assertEquals(0, store.discards)
    }
}
