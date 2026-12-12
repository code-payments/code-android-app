package com.flipcash.shared.amountentry

import android.graphics.Bitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.ui.ConfirmationStyle
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders amount entry with the swipe at rest and with a finger holding it partway, to
 * `build/screenshots/amount_entry_swipe_<rest|held>.png`. A held drag never lifts, so nothing
 * commits. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class AmountEntrySwipeScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeController(
        config: AmountEntryConfig = AmountEntryConfig(
            canConfirm = true,
            hint = AmountEntryHint.Info("Enter up to \$250.00"),
            action = AmountEntryAction(
                label = AmountEntryLabel.Plain(LABEL),
                style = ConfirmationStyle.Slide,
            ),
        ),
    ) : AmountEntryController {
        override val state = MutableStateFlow(AmountEntryDelegate.State())
        override val config = MutableStateFlow(config)

        override fun onNumber(number: Int) = Unit
        override fun onDecimal() = Unit
        override fun onBackspace() = Unit
    }

    @Test
    fun rest() = render("rest", held = 0f)

    @Test
    fun held() = render("held", held = 0.6f)

    @Test
    fun largeHeaderButton() = render(
        name = "large_header",
        held = 0f,
        largeHeader = true,
        controller = FakeController(
            config = AmountEntryConfig(
                canConfirm = false,
                hint = AmountEntryHint.Info("\$100.00 available"),
                action = AmountEntryAction(
                    label = AmountEntryLabel.Plain("Next"),
                    style = ConfirmationStyle.Button,
                ),
            ),
        ),
        showAppBar = true,
    )

    private fun render(
        name: String,
        held: Float,
        largeHeader: Boolean = false,
        controller: FakeController = FakeController(),
        showAppBar: Boolean = false,
    ) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DesignSystem {
                AmountEntryScreen(
                    controller = controller,
                    onConfirm = {},
                    largeHeader = largeHeader,
                    appBar = if (showAppBar) {
                        {
                            AppBarWithTitle(
                                title = "Amount to Send",
                                titleAlignment = Alignment.CenterHorizontally,
                                endContent = { AppBarDefaults.Close(onClick = {}) },
                            )
                        }
                    } else null,
                )
            }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }
        if (held > 0f) {
            composeRule.onNodeWithText(LABEL).performTouchInput {
                down(center)
                val distance = with(density) { 300.dp.toPx() } * held
                val steps = 12
                repeat(steps) { moveBy(Offset(distance / steps, 0f)) }
            }
            repeat(30) { composeRule.mainClock.advanceTimeByFrame() }
        }

        val image = composeRule.onRoot().captureToImage()
        val file = File(File("build/screenshots").apply { mkdirs() }, "amount_entry_swipe_$name.png")
        file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${image.width}x${image.height})")
    }

    private companion object {
        const val LABEL = "Swipe to Send"
    }
}
