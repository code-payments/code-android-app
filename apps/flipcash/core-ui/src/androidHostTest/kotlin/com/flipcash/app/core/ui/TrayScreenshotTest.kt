package com.flipcash.app.core.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.tray.Tray
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayIcon
import com.getcode.ui.components.tray.TrayMetrics
import com.getcode.ui.components.tray.TrayOptionRow
import com.getcode.ui.components.tray.TrayStyle
import com.getcode.util.resources.icons.CentralIcon
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the tray kinds (two actions, stacked actions, destructive, error, success, option rows)
 * in two rows of three to `build/screenshots/trays_<appearance>_<scale>.png`, in both appearances at font
 * scale 1 and 2, and one tray on its in-window sheet over a screen to `trays_sheet.png`,
 * to set beside iOS's tray PR. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1300dp-h1400dp-xhdpi")
class TrayScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dark_1x() = renderGallery(dark = true, fontScale = 1f)

    @Test
    fun dark_2x() = renderGallery(dark = true, fontScale = 2f)

    @Test
    fun light_1x() = renderGallery(dark = false, fontScale = 1f)

    @Test
    fun sheet() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = true) {
                Box(
                    Modifier
                        .width(PHONE_WIDTH)
                        .fillMaxSize()
                        .background(CodeTheme.colors.backgroundMain)
                        .testTag(ROOT),
                ) {
                    Text(
                        "Screen behind the tray",
                        Modifier.padding(24.dp),
                        color = CodeTheme.colors.textMain,
                    )
                    InWindowTraySheet(state = rememberInWindowSheetState(), onDismissRequest = {}) {
                        TwoActions()
                    }
                }
            }
        }
        repeat(120) { composeRule.mainClock.advanceTimeByFrame() }
        write("trays_sheet")
    }

    private fun renderGallery(dark: Boolean, fontScale: Float) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    Column(
                        modifier = Modifier
                            .testTag(ROOT)
                            .background(CodeTheme.colors.backgroundMain)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Cell { TwoActions() }
                        Cell {
                            Tray(
                                title = "A Long Action",
                                message = "When a title won't fit whole in its half, the actions stack.",
                                icon = TrayIcon.Central(CentralIcon.circleInfo),
                                onClose = {},
                                actions = listOf(
                                    TrayAction("Not Now", TrayAction.Role.Secondary) {},
                                    TrayAction("Continue to Withdrawal Confirmation") {},
                                ),
                            )
                        }
                        Cell {
                            Tray(
                                title = "Leave Chat?",
                                message = "You won't get new messages from this chat.",
                                icon = TrayIcon.Destructive,
                                onClose = {},
                                actions = listOf(
                                    TrayAction("Cancel", TrayAction.Role.Secondary) {},
                                    TrayAction("Leave", TrayAction.Role.Destructive) {},
                                ),
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Cell {
                            Tray(
                                title = "Something Went Wrong",
                                message = "Your cash wasn't sent. Please try again.",
                                icon = TrayIcon.Destructive,
                                style = TrayStyle.Error,
                                onClose = {},
                                actions = listOf(TrayAction("OK") {}),
                            )
                        }
                        Cell {
                            Tray(
                                title = "Sent",
                                message = "Your cash is on its way.",
                                icon = TrayIcon.Success,
                                style = TrayStyle.Success,
                                onClose = null,
                                actions = listOf(TrayAction("OK", isLoading = true) {}),
                            )
                        }
                        Cell {
                            Tray(
                                title = "Mute Notifications",
                                icon = TrayIcon.Central(CentralIcon.bellOff),
                                onClose = {},
                                actions = listOf(TrayAction("Mute") {}),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(TrayMetrics.RowGap)) {
                                    TrayOptionRow("1 Hour", onClick = {}, icon = CentralIcon.clock, isSelected = true)
                                    TrayOptionRow("Always", onClick = {}, icon = CentralIcon.clock)
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
        repeat(60) { composeRule.mainClock.advanceTimeByFrame() }
        write("trays_${if (dark) "dark" else "light"}_${fontScale.toInt()}x")
    }

    @Composable
    private fun Cell(content: @Composable () -> Unit) {
        Box(Modifier.width(PHONE_WIDTH)) { content() }
    }

    @Composable
    private fun TwoActions() {
        Tray(
            title = "End-to-End Encrypted",
            message = "Messages in this chat are encrypted on your phone and can only be read by the people in it.",
            icon = TrayIcon.Central(CentralIcon.lock),
            onClose = {},
            actions = listOf(
                TrayAction("Learn More", TrayAction.Role.Secondary) {},
                TrayAction("OK") {},
            ),
        )
    }

    private fun write(name: String) {
        val image = composeRule.onNodeWithTag(ROOT).captureToImage()
        val file = File(File("build/screenshots").apply { mkdirs() }, "$name.png")
        file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${image.width}x${image.height})")
    }

    private companion object {
        const val ROOT = "trays"
        val PHONE_WIDTH = 412.dp
    }
}
