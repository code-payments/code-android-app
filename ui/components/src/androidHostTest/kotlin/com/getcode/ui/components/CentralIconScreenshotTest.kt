package com.getcode.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.icons.CentralIcon
import org.jetbrains.compose.resources.painterResource
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders every Central icon at 24 dp, a sample at each token size, and the mirrored glyphs left to
 * right and right to left, and the tray set's light glyphs at 64 dp, to `build/screenshots/central_icons.png`, to set beside iOS's asset
 * catalog. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w820dp-h1160dp-xhdpi")
class CentralIconScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val samples = listOf(
        CentralIcon.chevronRightMedium,
        CentralIcon.chevronDownMedium,
        CentralIcon.checkmark1,
        CentralIcon.crossMedium,
        CentralIcon.plusLarge,
        CentralIcon.shareOs,
        CentralIcon.settingsGear2,
        CentralIcon.circleXFilled,
        CentralIcon.lock,
        CentralIcon.emojiAddReaction,
        CentralIcon.send,
    )

    private val mirrored = listOf(
        CentralIcon.arrowLeft,
        CentralIcon.arrowRight,
        CentralIcon.arrowBoxLeft,
        CentralIcon.arrowShareLeft,
        CentralIcon.arrowShareLeftFilled,
        CentralIcon.arrowShareRight,
        CentralIcon.chevronLeftMedium,
        CentralIcon.chevronRightMedium,
        CentralIcon.paperPlaneTopRight,
        CentralIcon.send,
    )

    @Test
    fun rendersEveryGlyph() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DesignSystem {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CodeTheme.colors.backgroundMain)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    CentralIcon.entries.chunked(COLUMNS).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { icon -> Cell(icon) }
                        }
                    }
                    FlipcashIconDefaults.Sizes.forEach { size ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label("${size.value.toInt()} dp", Modifier.width(48.dp))
                            samples.forEach { FlipcashIcon(it, size = size) }
                        }
                    }
                    // The tray set's 1.5 px glyphs at the tray's 64 dp, each beside its 2 px glyph.
                    CentralIcon.entries.filter { it.light != null }.chunked(3).forEachIndexed { index, icons ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label(if (index == 0) "light" else "", Modifier.width(48.dp))
                            icons.forEach { icon ->
                                Image(
                                    painter = painterResource(icon.light!!),
                                    contentDescription = null,
                                    modifier = Modifier.size(64.dp),
                                    colorFilter = ColorFilter.tint(CodeTheme.colors.textMain),
                                )
                                FlipcashIcon(icon, size = 64.dp)
                            }
                        }
                    }
                    listOf(LayoutDirection.Ltr, LayoutDirection.Rtl).forEach { direction ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label(direction.name.uppercase(), Modifier.width(48.dp))
                            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    mirrored.forEach { FlipcashIcon(it) }
                                }
                            }
                        }
                    }
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }

        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val file = File(File("build/screenshots").apply { mkdirs() }, "central_icons.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }

    @Composable
    private fun Cell(icon: CentralIcon) {
        Column(
            modifier = Modifier.width(84.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlipcashIcon(icon)
            Label(icon.name)
        }
    }

    @Composable
    private fun Label(text: String, modifier: Modifier = Modifier) {
        BasicText(
            text = text,
            modifier = modifier,
            style = CodeTheme.typography.caption.copy(color = CodeTheme.colors.textSecondary, fontSize = 9.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    private companion object {
        const val COLUMNS = 9
    }
}
