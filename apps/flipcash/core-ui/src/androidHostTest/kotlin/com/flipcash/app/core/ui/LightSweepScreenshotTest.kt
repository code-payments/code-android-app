package com.flipcash.app.core.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.ui.flow.FlowStepper
import com.flipcash.app.core.ui.flow.StepperItem
import com.flipcash.app.core.ui.onboarding.AddMoneyRow
import com.flipcash.app.core.ui.processing.ProcessingLoadingIndicator
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.Badge
import com.getcode.ui.components.CapsuleProgressBar
import com.getcode.ui.components.ChoiceRow
import com.getcode.ui.components.CircularIconButton
import com.getcode.ui.components.FilterChip
import com.getcode.ui.components.NotificationDot
import com.getcode.ui.components.Pill
import com.getcode.ui.components.SearchInput
import com.getcode.ui.components.SlidingChipRow
import com.getcode.ui.components.TextInput
import com.getcode.ui.components.chat.AnonymousAvatar
import com.getcode.ui.components.chat.TypingDots
import com.getcode.ui.components.glass.floatingGlass
import com.getcode.ui.components.text.AmountArea
import com.getcode.ui.theme.CodeCheckbox
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.ui.theme.CodeKeyPad
import com.getcode.ui.theme.CodeRadioButton
import com.getcode.ui.theme.CodeSegmentedControl
import com.getcode.ui.theme.CodeToggleSwitch
import com.getcode.view.LoadingSuccessState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the shared components the light sweep (redesign PR 15a) moved onto colour slots, in the
 * dark and the light appearance, to `build/screenshots/light_sweep_<sheet>_<appearance>.png`. A
 * reviewer compares the dark set before and after (it must not change) and reads the light set
 * for contrast.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-xhdpi")
class LightSweepScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test fun controls_dark() = capture(dark = true, "controls") { Controls() }
    @Test fun controls_light() = capture(dark = false, "controls") { Controls() }
    @Test fun chips_dark() = capture(dark = true, "chips") { Chips() }
    @Test fun chips_light() = capture(dark = false, "chips") { Chips() }
    @Test fun inputs_dark() = capture(dark = true, "inputs") { Inputs() }
    @Test fun inputs_light() = capture(dark = false, "inputs") { Inputs() }
    @Test fun amount_dark() = capture(dark = true, "amount") { Amount() }
    @Test fun amount_light() = capture(dark = false, "amount") { Amount() }
    @Test fun rows_dark() = capture(dark = true, "rows") { Rows() }
    @Test fun rows_light() = capture(dark = false, "rows") { Rows() }
    @Test fun surfaces_dark() = capture(dark = true, "surfaces") { Surfaces() }
    @Test fun surfaces_light() = capture(dark = false, "surfaces") { Surfaces() }
    @Test fun art_dark() = capture(dark = true, "art") { Art() }
    @Test fun art_light() = capture(dark = false, "art") { Art() }

    @Composable
    private fun ColumnScope.Controls() {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CodeToggleSwitch(checked = true, onCheckedChange = {})
            CodeToggleSwitch(checked = false, onCheckedChange = {})
            CodeToggleSwitch(checked = true, enabled = false, onCheckedChange = {})
            CodeToggleSwitch(checked = false, enabled = false, onCheckedChange = {})
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CodeCheckbox(checked = true, onCheckedChange = {})
            CodeCheckbox(checked = false, onCheckedChange = {})
            CodeCheckbox(checked = true, enabled = false, onCheckedChange = {})
            CodeRadioButton(selected = true, onClick = {})
            CodeRadioButton(selected = false, onClick = {})
            CodeRadioButton(selected = true, enabled = false, onClick = {})
        }
        CodeSegmentedControl(
            options = listOf("System", "Light", "Dark"),
            selected = "Light",
            onSelectionChanged = {},
            modifier = Modifier.fillMaxWidth(),
        ) { Text(text = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CodeCircularProgressIndicator(progress = 0.6f, modifier = Modifier.size(32.dp))
            NotificationDot()
            Badge(count = 3)
            Pill(text = "Pill")
        }
        CapsuleProgressBar(fraction = 0.4f, color = CodeTheme.colors.textMain)
    }

    @Composable
    private fun ColumnScope.Chips() {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(label = "All", selected = true, onClick = {}, count = 4)
            FilterChip(label = "Unread", selected = false, onClick = {})
        }
        SlidingChipRow(
            options = listOf("$5", "$10", "$20", "$50"),
            selected = "$10",
            onSelect = {},
            label = { it },
        )
    }

    @Composable
    private fun ColumnScope.Inputs() {
        TextInput(state = rememberTextFieldState("Typed text"), modifier = Modifier.fillMaxWidth())
        TextInput(state = rememberTextFieldState(), placeholder = "Placeholder", modifier = Modifier.fillMaxWidth())
        SearchInput(state = rememberTextFieldState("Search"), modifier = Modifier.fillMaxWidth())
        DisplayTextInput(state = rememberTextFieldState(), placeholder = "Group name", modifier = Modifier.fillMaxWidth())
    }

    @Composable
    private fun ColumnScope.Amount() {
        AmountArea(amountPrefix = "$", amountText = "12.34", captionText = "Enter an amount", isClickable = true)
        CodeKeyPad(modifier = Modifier.fillMaxWidth().height(240.dp), onNumber = {}, onClear = {}, isDecimal = true)
    }

    @Composable
    private fun ColumnScope.Rows() {
        ChoiceRow(label = "Choose a photo", icon = rememberVectorPainter(Icons.Default.Person), onClick = {})
        AddMoneyRow(onClick = {})
        FlowStepper(
            items = listOf(
                StepperItem(rememberVectorPainter(Icons.Default.Person), "Name it", "Pick a name"),
                StepperItem(rememberVectorPainter(Icons.Default.Settings), "Fund it", "Add money", weight = 0f),
            ),
            // A weighted step needs a bounded height to draw its connector.
            modifier = Modifier.fillMaxWidth().height(220.dp),
        )
    }

    @Composable
    private fun ColumnScope.Surfaces() {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularIconButton(onClick = {}) { Icon(Icons.Default.Settings, contentDescription = null) }
            Box(Modifier.size(width = 120.dp, height = 44.dp).floatingGlass(hazeState = null))
            TypingDots()
            AnonymousAvatar(data = List(16) { it.toByte() }, modifier = Modifier.size(40.dp))
        }
        NotificationPreview(title = "Flipcash", body = "You received $5.00")
        SwitchPreview(checked = true)
    }

    @Composable
    private fun ColumnScope.Art() {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            ProcessingLoadingIndicator(LoadingSuccessState(loading = true), Modifier.size(64.dp))
            ProcessingLoadingIndicator(LoadingSuccessState(success = true), Modifier.size(64.dp))
            ProcessingLoadingIndicator(LoadingSuccessState(error = true), Modifier.size(64.dp))
        }
        ConversionGraphic(from = ConversionCoin.Dollars, to = ConversionCoin.UsdcOnSolana)
        Box(Modifier.width(240.dp).height(150.dp)) { DeviceFrame {} }
    }

    private fun capture(dark: Boolean, name: String, content: @Composable ColumnScope.() -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Column(
                    modifier = Modifier
                        .width(400.dp)
                        .testTag(TAG)
                        .background(CodeTheme.colors.backgroundMain)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content,
                )
            }
        }
        repeat(90) { composeRule.mainClock.advanceTimeByFrame() }
        val image = composeRule.onNodeWithTag(TAG).captureToImage()
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, "light_sweep_${name}_${if (dark) "dark" else "light"}.png")
        file.outputStream().use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${image.width}x${image.height})")
    }

    private companion object {
        const val TAG = "light-sweep-sheet"
    }
}
