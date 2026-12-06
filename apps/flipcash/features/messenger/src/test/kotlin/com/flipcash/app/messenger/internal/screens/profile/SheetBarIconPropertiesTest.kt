package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.ProvideColorScheme
import com.getcode.theme.SystemBarIcons
import com.getcode.theme.SystemBarIconsState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * An M3 sheet's own dialog window takes the screen beneath's status bar icons and its own scheme's
 * navigation bar icons, and keeps them when the sheet recomposes, which is when M3 rewrites them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
class SheetBarIconPropertiesTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var recompose by mutableIntStateOf(0)

    private fun showSheet(sheetStaysDark: Boolean) {
        val bars = SystemBarIconsState(appIsDark = false)
        compose.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides bars) {
                FlipcashTheme(darkTheme = false) {
                    // The screen beneath asks for light status icons, as a cover photo does.
                    SystemBarIcons(lightStatusBarIcons = true, lightNavigationBarIcons = null)
                    val sheet = @androidx.compose.runtime.Composable {
                        @Suppress("UNUSED_EXPRESSION")
                        recompose
                        ModalBottomSheet(
                            onDismissRequest = {},
                            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                            containerColor = CodeTheme.colors.backgroundMain,
                            properties = sheetBarIconProperties(),
                        ) { Text("sheet") }
                    }
                    if (sheetStaysDark) ProvideColorScheme(FlipcashDarkColors) { sheet() } else sheet()
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertSheetWindowIcons(lightStatus: Boolean, lightNavigation: Boolean) {
        val window = assertNotNull(ShadowDialog.getLatestDialog()?.window, "the sheet opened no dialog")
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        // `isAppearanceLight*Bars` is set for dark icons, over a light backdrop.
        assertEquals(!lightStatus, controller.isAppearanceLightStatusBars, "status bar icons")
        assertEquals(!lightNavigation, controller.isAppearanceLightNavigationBars, "navigation bar icons")
    }

    @Test
    fun `a light sheet over a cover photo keeps light status icons through a recomposition`() {
        showSheet(sheetStaysDark = false)
        assertSheetWindowIcons(lightStatus = true, lightNavigation = false)

        recompose++
        compose.waitForIdle()
        assertSheetWindowIcons(lightStatus = true, lightNavigation = false)
    }

    @Test
    fun `a sheet that stays dark draws light navigation icons over itself`() {
        showSheet(sheetStaysDark = true)
        assertSheetWindowIcons(lightStatus = true, lightNavigation = true)
    }
}
