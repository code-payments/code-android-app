package com.getcode.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.R
import com.getcode.util.resources.icons.CentralIcon
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders [ListRow] in each state (icon and chevron, disabled toggle with a reason, beta badge,
 * destructive, no leading slot, selected radio) under [ListSectionTitle]s to
 * `build/screenshots/list_rows.png`, and the region picker's rows to `region_rows.png`, to set
 * beside iOS's ListRow preview and CurrencySelectionScreen. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-xhdpi")
class ListRowScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersRowStates() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DesignSystem {
                Column(Modifier.width(360.dp).background(CodeTheme.colors.backgroundMain)) {
                    ListSectionTitle("Security")
                    ListRow("Access Key", onClick = {}, leading = { ListRowIcon(CentralIcon.key1) }) {
                        ListRowDefaults.Chevron()
                    }
                    ListRow(
                        "Require Biometrics",
                        onClick = {},
                        subtitle = "Set up a fingerprint first",
                        enabled = false,
                        toggled = false,
                        showDivider = false,
                        leading = { ListRowIcon(CentralIcon.lock) },
                    ) { ListRowDefaults.Toggle(checked = false, enabled = false) }
                    ListSectionTitle("Advanced")
                    ListRow("Switch Accounts", onClick = {}, leading = { ListRowIcon(CentralIcon.group1) }) {
                        BetaIndicator()
                        ListRowDefaults.Chevron()
                    }
                    ListRow(
                        "Delete Account",
                        onClick = {},
                        tone = ListRowTone.Destructive,
                        showDivider = false,
                        leading = { ListRowIcon(CentralIcon.trashCan) },
                    )
                    ListSectionTitle("Labs")
                    ListRow("A row with no leading slot", onClick = {}, toggled = true) {
                        ListRowDefaults.Toggle(checked = true)
                    }
                    ListRow("A selected choice", onClick = {}, selected = true, showDivider = false)
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        capture("list_rows.png")
    }

    /**
     * The region picker's rows (circle flag, radio trailing, the last of a group without a divider,
     * a region with no rate disabled) to `build/screenshots/region_rows.png`.
     */
    @Test
    fun rendersRegionChoices() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DesignSystem {
                Column(Modifier.width(360.dp).background(CodeTheme.colors.backgroundMain)) {
                    ListSectionTitle("Recent Regions")
                    RegionRow("Canadian Dollar", R.drawable.ic_flag_ca, selected = false)
                    RegionRow("US Dollar", R.drawable.ic_flag_us, selected = true, showDivider = false)
                    ListSectionTitle("Other Regions")
                    RegionRow("British Pound", R.drawable.ic_flag_gb, selected = false)
                    RegionRow("Euro", R.drawable.ic_flag_eu, selected = false, enabled = false, showDivider = false)
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        capture("region_rows.png")
    }

    @Composable
    private fun RegionRow(
        title: String,
        flag: Int,
        selected: Boolean,
        enabled: Boolean = true,
        showDivider: Boolean = true,
    ) {
        ListRow(
            title = title,
            onClick = {},
            enabled = enabled,
            selected = selected,
            showDivider = showDivider,
            leading = {
                Image(
                    painter = painterResource(flag),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(ListRowMetrics.flagSize)
                        .clip(CircleShape)
                        .border(ListRowMetrics.flagRingWidth, CodeTheme.colors.rowSeparator, CircleShape),
                )
            },
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = CodeTheme.colors.textMain,
                    unselectedColor = CodeTheme.colors.textSecondary,
                ),
            )
        }
    }

    private fun capture(name: String) {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, name)
        file.outputStream().use { bitmap.trimmed().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath}")
    }

    private fun Bitmap.trimmed(): Bitmap {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        var left = width; var top = height; var right = -1; var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (pixels[y * width + x] ushr 24 == 0) continue
            if (x < left) left = x
            if (x > right) right = x
            if (y < top) top = y
            if (y > bottom) bottom = y
        }
        if (right < left || bottom < top) return this
        return Bitmap.createBitmap(this, left, top, right - left + 1, bottom - top + 1)
    }
}
