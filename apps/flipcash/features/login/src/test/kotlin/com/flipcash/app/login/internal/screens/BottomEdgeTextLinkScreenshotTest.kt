package com.flipcash.app.login.internal.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.ui.core.bottomEdgePaddingUnderTextLink
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals

/**
 * Renders a primary button over a text link, padded by `bottomEdgePaddingUnderTextLink()`, under
 * gesture and 3-button navigation and with the keyboard up, to
 * `build/screenshots/bottom_edge_text_link_<case>.png` with the system's bottom chrome drawn over it,
 * and holds the gap under the text link's box to 32 dp above whatever takes taps at the bottom.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class BottomEdgeTextLinkScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun gesture() = render(Case.Gesture)

    @Test
    fun threeButton() = render(Case.ThreeButton)

    @Test
    fun keyboard() = render(Case.Keyboard)

    private enum class Case(val navigationDp: Int, val tappableDp: Int, val imeDp: Int) {
        /** The gesture handle: a navigation-bar inset, but nothing tappable. */
        Gesture(navigationDp = 24, tappableDp = 0, imeDp = 0),

        /** Back, home and recents: the whole bar is tappable. */
        ThreeButton(navigationDp = 48, tappableDp = 48, imeDp = 0),

        /** Gesture navigation with the keyboard up; the keyboard's inset includes the bar under it. */
        Keyboard(navigationDp = 24, tappableDp = 0, imeDp = 320),
    }

    private fun render(case: Case) {
        var view: View? = null
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            view = LocalView.current
            FlipcashTheme {
                Column(modifier = Modifier.fillMaxSize().padding(horizontal = CodeTheme.dimens.inset)) {
                    Text(
                        modifier = Modifier.statusBarsPadding().padding(top = CodeTheme.dimens.grid.x4),
                        text = "Turn on notifications",
                        style = CodeTheme.typography.screenTitle,
                        color = CodeTheme.colors.textMain,
                    )
                    Spacer(Modifier.weight(1f))
                    Column(
                        modifier = Modifier.bottomEdgePaddingUnderTextLink(),
                        verticalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap),
                    ) {
                        FlipcashButton(modifier = Modifier.fillMaxWidth(), text = "Allow", onClick = {})
                        FlipcashButton(
                            modifier = Modifier.fillMaxWidth().testTag(TEXT_LINK),
                            text = "Not Now",
                            style = FlipcashButtonStyle.TextLink,
                            onClick = {},
                        )
                    }
                }
            }
        }
        val density = composeRule.activity.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(STATUS_DP), 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px(case.navigationDp)))
                    .setInsets(WindowInsetsCompat.Type.tappableElement(), Insets.of(0, px(STATUS_DP), 0, px(case.tappableDp)))
                    .setInsets(WindowInsetsCompat.Type.mandatorySystemGestures(), Insets.of(0, px(STATUS_DP), 0, px(case.navigationDp)))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(case.imeDp)))
                    .setVisible(WindowInsetsCompat.Type.ime(), case.imeDp > 0)
                    .build(),
            )
        }
        repeat(60) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val linkBottom = composeRule.onNodeWithTag(TEXT_LINK).getBoundsInRoot().bottom
        val gap = root.height / density - linkBottom.value
        println("BOTTOM_EDGE ${case.name}: text link box ends ${gap}dp above the window's bottom")
        capture("bottom_edge_text_link_${case.name.replaceFirstChar { it.lowercase() }}.png", case, ::px)
        val covered = maxOf(case.tappableDp, case.imeDp)
        assertEquals(covered + ButtonMetrics.BottomEdgeInsetUnderTextLink.value, gap, absoluteTolerance = 0.5f)
    }

    private fun capture(name: String, case: Case, px: (Int) -> Int) {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // The app's window is dark under its edge-to-edge content.
        canvas.drawColor(android.graphics.Color.BLACK)
        root.draw(canvas)
        drawSystemChrome(canvas, root.width, root.height, case, px)
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }

    /** The keyboard's block, then the gesture handle or the 3-button bar over the bottom inset. */
    private fun drawSystemChrome(canvas: Canvas, width: Int, height: Int, case: Case, px: (Int) -> Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() }
        if (case.imeDp > 0) {
            val keyboard = Paint().apply { color = 0xFF2A2A2A.toInt() }
            canvas.drawRect(0f, (height - px(case.imeDp)).toFloat(), width.toFloat(), height.toFloat(), keyboard)
        }
        if (case.tappableDp > 0) {
            val band = Paint().apply { color = 0x33FFFFFF }
            canvas.drawRect(0f, (height - px(case.navigationDp)).toFloat(), width.toFloat(), height.toFloat(), band)
            val centerY = height - px(case.navigationDp) / 2f
            listOf(0.25f, 0.5f, 0.75f).forEach { x -> canvas.drawCircle(width * x, centerY, px(8).toFloat(), paint) }
        } else {
            val handleWidth = px(108)
            val top = height - px(case.navigationDp) / 2f - px(2)
            canvas.drawRoundRect(
                (width - handleWidth) / 2f, top, (width + handleWidth) / 2f, top + px(4),
                px(2).toFloat(), px(2).toFloat(), paint,
            )
        }
    }

    private companion object {
        const val STATUS_DP = 24
        const val TEXT_LINK = "text_link"
    }
}
