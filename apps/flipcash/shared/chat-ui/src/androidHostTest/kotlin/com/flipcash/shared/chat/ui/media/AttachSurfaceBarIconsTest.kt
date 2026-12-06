package com.flipcash.shared.chat.ui.media

import android.app.Dialog
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.StayDarkSystemBars
import com.getcode.theme.SystemBarIconsState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The attach surface's full-screen window stays added over the chat between opens, so the system
 * takes the bars' icons from it: it carries the icons the chat screen resolved, not its own theme's.
 */
@RunWith(RobolectricTestRunner::class)
class AttachSurfaceBarIconsTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun showChatComposer(appIsDark: Boolean, stayDarkOver: Boolean = false) {
        val bars = SystemBarIconsState(appIsDark = appIsDark)
        compose.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides bars) {
                FlipcashTheme(darkTheme = appIsDark) {
                    AttachSurface(
                        phase = AttachPhase.Collapsed,
                        rows = emptyList(),
                        plus = { null },
                        landing = { null },
                        onRowClick = {},
                        onBack = {},
                        onDismissRequest = {},
                        onShutter = { _, _ -> },
                        onCaptured = {},
                        onCameraError = {},
                        onGone = {},
                    )
                    // A surface composed after the composer that stays dark, as the photo viewer does.
                    if (stayDarkOver) StayDarkSystemBars()
                }
            }
        }
        compose.waitForIdle()
    }

    private fun attachWindows(): List<Dialog> = ShadowDialog.getShownDialogs().also {
        assertTrue(it.isNotEmpty(), "the attach surface added no window")
    }

    private fun assertWindowIcons(lightStatus: Boolean, lightNavigation: Boolean) {
        for (dialog in attachWindows()) {
            val window = dialog.window!!
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            // `isAppearanceLight*Bars` is set for dark icons, over a light backdrop.
            assertEquals(!lightStatus, controller.isAppearanceLightStatusBars, "status bar icons")
            assertEquals(!lightNavigation, controller.isAppearanceLightNavigationBars, "navigation bar icons")
        }
    }

    @Test
    fun `a light chat keeps dark bar icons under the hidden attach window`() {
        showChatComposer(appIsDark = false)
        assertWindowIcons(lightStatus = false, lightNavigation = false)
    }

    @Test
    fun `a dark chat keeps light bar icons under the hidden attach window`() {
        showChatComposer(appIsDark = true)
        assertWindowIcons(lightStatus = true, lightNavigation = true)
    }

    @Test
    fun `the attach window follows a stay-dark surface over a light chat`() {
        showChatComposer(appIsDark = false, stayDarkOver = true)
        assertWindowIcons(lightStatus = true, lightNavigation = true)
    }
}
