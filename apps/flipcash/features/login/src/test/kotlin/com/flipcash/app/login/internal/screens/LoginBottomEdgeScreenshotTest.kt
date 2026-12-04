package com.flipcash.app.login.internal.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.flipcash.app.theme.FlipcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the intro and the can't-find-your-access-key screen under gesture and 3-button
 * navigation to `build/screenshots/login_<screen>_<nav>.png`, with the system's bottom chrome drawn
 * over them, to judge the bottom edge beside iOS's. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class LoginBottomEdgeScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun intro_gesture() = render("intro", Nav.Gesture) { intro() }

    @Test
    fun intro_threeButton() = render("intro", Nav.ThreeButton) { intro() }

    @Test
    fun photoAccessKey_gesture() = render("photo_access_key", Nav.Gesture) { PhotoAccessKeyScreen() }

    @Test
    fun photoAccessKey_threeButton() = render("photo_access_key", Nav.ThreeButton) { PhotoAccessKeyScreen() }

    @Composable
    private fun intro() = LoginRouterScreenContent(
        isLabsOpen = false,
        createAccount = {},
        login = {},
        onLogoTapped = {},
        openBetaFlags = {},
    )

    private enum class Nav(val navigationDp: Int, val tappableDp: Int) {
        /** The gesture handle: a navigation-bar inset, but nothing tappable. */
        Gesture(navigationDp = 24, tappableDp = 0),

        /** Back, home and recents: the whole bar is tappable. */
        ThreeButton(navigationDp = 48, tappableDp = 48),
    }

    private fun render(screen: String, nav: Nav, content: @Composable () -> Unit) {
        var view: View? = null
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            view = LocalView.current
            FlipcashTheme { content() }
        }
        val density = composeRule.activity.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(STATUS_DP), 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px(nav.navigationDp)))
                    .setInsets(WindowInsetsCompat.Type.tappableElement(), Insets.of(0, px(STATUS_DP), 0, px(nav.tappableDp)))
                    .setInsets(WindowInsetsCompat.Type.mandatorySystemGestures(), Insets.of(0, px(STATUS_DP), 0, px(nav.navigationDp)))
                    .build(),
            )
        }
        repeat(60) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()
        capture("login_${screen}_${nav.name.replaceFirstChar { it.lowercase() }}.png", nav, ::px)
    }

    private fun capture(name: String, nav: Nav, px: (Int) -> Int) {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // The app's window is dark under its edge-to-edge content.
        canvas.drawColor(android.graphics.Color.BLACK)
        root.draw(canvas)
        drawSystemChrome(canvas, root.width, root.height, nav, px)
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }

    /** The gesture handle, or the 3-button bar's band and glyphs, over the bottom inset. */
    private fun drawSystemChrome(canvas: Canvas, width: Int, height: Int, nav: Nav, px: (Int) -> Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() }
        when (nav) {
            Nav.Gesture -> {
                val handleWidth = px(108)
                val top = height - px(nav.navigationDp) / 2f - px(2)
                canvas.drawRoundRect(
                    (width - handleWidth) / 2f, top, (width + handleWidth) / 2f, top + px(4),
                    px(2).toFloat(), px(2).toFloat(), paint,
                )
            }
            Nav.ThreeButton -> {
                val band = Paint().apply { color = 0x33FFFFFF }
                canvas.drawRect(0f, (height - px(nav.navigationDp)).toFloat(), width.toFloat(), height.toFloat(), band)
                val centerY = height - px(nav.navigationDp) / 2f
                listOf(0.25f, 0.5f, 0.75f).forEach { x ->
                    canvas.drawCircle(width * x, centerY, px(8).toFloat(), paint)
                }
            }
        }
    }

    private companion object {
        const val STATUS_DP = 24
    }
}
