package com.flipcash.app.myaccount.internal.appearance

import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import com.flipcash.app.theme.FlipcashPreview
import kotlinx.coroutines.flow.MutableStateFlow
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

    private class RecordingStore : AppearanceStore {
        override val settings = MutableStateFlow<AppearanceSettings?>(AppearanceSettings())
        override val canSave = MutableStateFlow(false)
        var saveSucceeds = true
        var saves = 0
        var discards = 0

        override suspend fun load(): AppearanceSettings = AppearanceSettings()

        override fun preview(draft: AppearanceSettings) {
            settings.value = draft
            canSave.value = draft != AppearanceSettings()
        }

        override fun discard() {
            discards++
        }

        override suspend fun save(): Boolean {
            saves++
            return saveSucceeds
        }
    }

    private val store = RecordingStore()
    private var open by mutableStateOf(true)
    private var dismissals = 0
    private var disposals = 0

    private fun show() {
        val viewModel = AppearanceTrayViewModel(store)
        composeRule.setContent {
            FlipcashPreview(showBackground = true) {
                if (open) {
                    AppearanceTray(onDismiss = { dismissals++; open = false }, viewModel = viewModel)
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
