package com.flipcash.app.myaccount.internal.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.animation.LocalSharedTransitionScope
import com.getcode.theme.CodeTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the version card in each state, dark beside light, to
 * `build/screenshots/light_sweep/`. Not an assertion test: the dark half must match the dark
 * render from before the light sweep.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h2400dp-xhdpi")
class LightSweepScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /**
     * Draws [content] twice, dark on the left and light on the right, each on its own page ground,
     * and writes the pair to `build/screenshots/light_sweep/<name>.png`.
     */
    private fun shoot(name: String, width: Dp = 360.dp, content: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Row {
                listOf(true, false).forEach { dark ->
                    FlipcashTheme(darkTheme = dark) {
                        SharedTransitionLayout {
                            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                                Box(
                                    Modifier
                                        .width(width)
                                        .background(CodeTheme.colors.backgroundMain)
                                        .padding(16.dp),
                                ) { content() }
                            }
                        }
                    }
                }
            }
        }
        repeat(20) { composeRule.mainClock.advanceTimeByFrame() }
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val out = File("build/screenshots/light_sweep").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { bitmap.trimmed().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun Bitmap.trimmed(): Bitmap {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        var right = -1
        var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (pixels[y * width + x] ushr 24 == 0) continue
            if (x > right) right = x
            if (y > bottom) bottom = y
        }
        if (right < 0 || bottom < 0) return this
        return Bitmap.createBitmap(this, 0, 0, right + 1, bottom + 1)
    }

    @Test
    fun versionCards() = shoot("myaccount__version_card") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(
                VersionCardState.UpToDate,
                VersionCardState.Debug,
                VersionCardState.Available("2026.12.1"),
                VersionCardState.Downloading("2026.12.1", 0.4f),
                VersionCardState.Ready("2026.12.1"),
            ).forEach { state ->
                VersionCard(
                    state = state,
                    versionName = "2026.12.0",
                    versionCode = 1234,
                    releaseTrack = "beta",
                    onClick = {},
                    onUpdate = {},
                    onRestart = {},
                )
            }
        }
    }

}
