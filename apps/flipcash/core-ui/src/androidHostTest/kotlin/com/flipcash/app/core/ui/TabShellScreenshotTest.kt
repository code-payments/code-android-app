package com.flipcash.app.core.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.navigation.NavBarButton
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.app.theme.internal.FlipcashLightColors
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.LargeTitleTopAppBar
import com.getcode.ui.components.rememberLargeTitleScrollBehavior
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
 * The tab shell's chrome in both appearances, written to `build/screenshots/` to set beside iOS:
 * the floating tab bar on its tonal surface (classic, badged, and Group Money), and the M3 top app
 * bars (a pushed screen's, a sheet-style centred one, and a tab home's large title open and
 * collapsed). Key pixels are checked: the bar's capsule takes `backgroundSecondary`, and the top
 * app bars are transparent over the screen.
 *
 * Left at mdpi, so a dp is a pixel. The `_fontScale2` captures render both at twice the text size.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-mdpi")
class TabShellScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun tabBar_dark() = tabBar(dark = true)

    @Test
    fun tabBar_light() = tabBar(dark = false)

    @Test
    fun topAppBars_dark() = topAppBars(dark = true)

    @Test
    fun topAppBars_light() = topAppBars(dark = false)

    @Test
    fun tabBar_fontScale2() = tabBar(dark = true, fontScale = 2f)

    @Test
    fun topAppBars_fontScale2() = topAppBars(dark = true, fontScale = 2f)

    /** The share-to-chat sheet's header, as SharePickerScreen draws it: M3's 64dp bar. */
    @Test
    fun shareSheetHeader_dark() {
        capture(dark = true, name = "share_sheet_header") {
            AppBarWithTitle(
                modifier = Modifier.testTag(BAR),
                title = "Share to Chat",
                titleAlignment = Alignment.CenterHorizontally,
                endContent = { AppBarDefaults.Close {} },
            )
        }
        val height = composeRule.onNodeWithTag(BAR).fetchSemanticsNode().size.height
        // mdpi, no status bar inside the capture: the bar's own height in px is its dp.
        assertTrue("share header is ${height}dp tall", height == 64)
    }

    private fun tabBar(dark: Boolean, fontScale: Float = 1f) {
        val pixels = capture(dark, "tab_bar", fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                NavigationBar(
                    modifier = Modifier.testTag(BAR),
                    state = rememberNavigationBarState(selectedTab = NavBarButton.Wallet, chatListUnreadCount = 3),
                )
                NavigationBar(
                    state = rememberNavigationBarState(selectedTab = NavBarButton.Chats, chatListUnreadCount = 120),
                )
                NavigationBar(
                    state = rememberNavigationBarState(selectedTab = NavBarButton.Chats),
                    shell = NavBarShell.GroupMoney,
                )
                NavigationBar(
                    state = rememberNavigationBarState(selectedTab = NavBarButton.Wallet),
                    shell = NavBarShell.GroupMoney,
                )
            }
        }
        // Just inside the capsule's leading end, level with its centre: the tonal surface. The
        // capsule is centred in the row, so its end is the first pixel that isn't the page's.
        val y = 29
        val page = pixels[0, y]
        val start = (0 until pixels.width).first { x ->
            val c = pixels[x, y]
            abs(c.red - page.red) > TOLERANCE || abs(c.green - page.green) > TOLERANCE ||
                abs(c.blue - page.blue) > TOLERANCE
        }
        val surface = pixels[start + 8, y]
        assertNear("tab bar surface", scheme(dark).backgroundSecondary, surface)
    }

    private fun topAppBars(dark: Boolean, fontScale: Float = 1f) {
        var collapsedState: TopAppBarState? = null
        val pixels = capture(dark, "top_app_bars", fontScale, afterSetUp = {
            // Collapse the second large title once the bar has measured its range.
            composeRule.runOnIdle {
                collapsedState?.let { it.heightOffset = it.heightOffsetLimit }
            }
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // A pushed screen: back arrow, start title, overflow.
                AppBarWithTitle(
                    title = "Settings",
                    onBackIconClicked = {},
                    endContent = { AppBarDefaults.Overflow {} },
                )
                // A centred title between the screen's own controls.
                AppBarWithTitle(
                    title = "Archived",
                    titleAlignment = Alignment.CenterHorizontally,
                    onBackIconClicked = {},
                    endContent = { AppBarDefaults.Share {} },
                )
                // A tab home's large title, open.
                LargeTitleTopAppBar(
                    modifier = Modifier.testTag(BAR),
                    title = "Chat",
                    scrollBehavior = rememberLargeTitleScrollBehavior(),
                    actions = {
                        AppBarDefaults.Add {}
                        AppBarDefaults.Overflow {}
                    },
                )
                // The same title collapsed, centred in the bar's row.
                val state = rememberTopAppBarState()
                collapsedState = state
                LargeTitleTopAppBar(
                    title = "Chat",
                    scrollBehavior = rememberLargeTitleScrollBehavior(state = state),
                    actions = {
                        AppBarDefaults.Add {}
                        AppBarDefaults.Overflow {}
                    },
                )
            }
        }
        // Between the large title and the actions, the bar draws nothing of its own.
        val clear = pixels[pixels.width / 2, 2]
        assertNear("top app bar container", scheme(dark).backgroundMain, clear)
    }

    private fun capture(
        dark: Boolean,
        name: String,
        fontScale: Float = 1f,
        afterSetUp: () -> Unit = {},
        content: @Composable () -> Unit,
    ): androidx.compose.ui.graphics.PixelMap {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            val density = LocalDensity.current
            FlipcashTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                Box(
                    modifier = Modifier
                        .background(CodeTheme.colors.backgroundMain)
                        .width(400.dp)
                        .padding(vertical = 16.dp)
                        .testTag(ROOT),
                ) {
                    content()
                }
                }
            }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }
        afterSetUp()
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }

        val root = composeRule.onNodeWithTag(ROOT).captureToImage()
        val outDir = File("build/screenshots").apply { mkdirs() }
        val scale = if (fontScale == 1f) "" else "_fontScale${fontScale.toInt()}"
        val file = File(outDir, "tab_shell_${name}_${if (dark) "dark" else "light"}$scale.png")
        file.outputStream().use { root.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${root.width}x${root.height})")
        return composeRule.onNodeWithTag(BAR).captureToImage().toPixelMap()
    }

    private fun scheme(dark: Boolean) = if (dark) FlipcashDarkColors else FlipcashLightColors

    private fun assertNear(what: String, expected: Color, actual: Color) {
        val close = abs(expected.red - actual.red) <= TOLERANCE &&
            abs(expected.green - actual.green) <= TOLERANCE &&
            abs(expected.blue - actual.blue) <= TOLERANCE
        assertTrue("$what: expected $expected, was $actual", close)
    }

    private companion object {
        const val ROOT = "root"
        const val BAR = "bar"
        const val TOLERANCE = 0.02f
    }
}
