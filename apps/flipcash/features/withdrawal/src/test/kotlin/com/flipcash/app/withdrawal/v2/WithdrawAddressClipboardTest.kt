package com.flipcash.app.withdrawal.v2

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import com.flipcash.features.withdrawal.R
import com.getcode.theme.DesignSystem
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * F3: whether Paste is enabled follows the clipboard's description, which is read again when the screen
 * resumes and when the window regains focus, so a copy made in another app is seen. The clip itself is
 * read once, on the Paste tap, and never before.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawAddressClipboardTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private var hasText = false
    private var windowFocused by mutableStateOf(true)
    private val windowInfo = object : WindowInfo {
        override val isWindowFocused: Boolean get() = windowFocused
    }
    private val clipboard = mockk<ClipboardManager>(relaxed = true).also { cm ->
        every { cm.primaryClipDescription } answers {
            if (hasText) ClipDescription("copied", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN)) else null
        }
        every { cm.primaryClip } returns ClipData.newPlainText("copied", "SomeAddress1111")
    }
    private val vm by lazy {
        WithdrawAddressViewModel(
            resources = mockk(relaxed = true),
            transactions = mockk(relaxed = true),
            clipboardManager = clipboard,
        )
    }
    private val paste get() = composeTestRule.onNodeWithText(
        composeTestRule.activity.getString(R.string.withdrawV2_address_paste),
    )

    private fun show() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalWindowInfo provides windowInfo) {
                DesignSystem {
                    AddressStep(WithdrawAmountResult(6_000_000, "USD", 250_000), {}, {}, {}, vm = vm)
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun pauseAndResume() {
        val scenario = composeTestRule.activityRule.scenario
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        composeTestRule.waitForIdle()
    }

    @Test
    fun `a copy made while the app was in the background enables Paste on resume`() {
        show()
        paste.assertIsNotEnabled()
        hasText = true
        pauseAndResume()
        paste.assertIsEnabled()
        verify(exactly = 0) { clipboard.primaryClip }
    }

    @Test
    fun `a copy made while the window was unfocused enables Paste when focus returns`() {
        show()
        paste.assertIsNotEnabled()
        windowFocused = false
        composeTestRule.waitForIdle()
        hasText = true
        paste.assertIsNotEnabled()
        windowFocused = true
        composeTestRule.waitForIdle()
        paste.assertIsEnabled()
        verify(exactly = 0) { clipboard.primaryClip }
    }

    @Test
    fun `the clip is read once, on the Paste tap, after any number of refreshes`() {
        hasText = true
        show()
        pauseAndResume()
        windowFocused = false
        composeTestRule.waitForIdle()
        windowFocused = true
        composeTestRule.waitForIdle()
        verify(exactly = 0) { clipboard.primaryClip }
        paste.assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        verify(exactly = 1) { clipboard.primaryClip }
    }
}
