package com.flipcash.shared.chat.ui.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w412dp-h800dp-mdpi")
class AttachMenuTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val media = listOf(AttachRow.Photos, AttachRow.Camera)
    private var phase by mutableStateOf(AttachPhase.Menu)
    private val picks = mutableListOf<AttachRow>()

    @Test
    fun openingAndClosingKeepTheGlyphFixedAndBothRowsInsideTheClip() {
        compose.mainClock.autoAdvance = false
        var plus: LayoutCoordinates? = null
        var gone = false
        compose.setContent {
            FlipcashTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.offset(40.dp, 520.dp).size(30.dp).onGloballyPositioned { plus = it })
                    AttachSurface(
                        phase = phase,
                        rows = media,
                        plus = { plus },
                        landing = { null },
                        onRowClick = { picks += it },
                        onBack = {},
                        onDismissRequest = {},
                        onShutter = { _, _ -> },
                        onCaptured = {},
                        onCameraError = {},
                        onGone = { gone = true },
                    )
                }
            }
        }
        fun frames() = List(36) {
            compose.mainClock.advanceTimeByFrame()
            val panel = compose.onAllNodesWithTag("attach_menu").fetchSemanticsNodes()
                .singleOrNull()?.boundsInRoot ?: return@List null
            val glyph = compose.onNodeWithTag("attach_menu_plus").fetchSemanticsNode().boundsInRoot
            assertEquals(panel.bottomLeft, glyph.bottomLeft)
            assertEquals(30f, glyph.width)
            for (item in media) {
                val row = compose.onNodeWithTag(attachRowTag(item), useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                assertTrue(row.left > panel.left && row.top > panel.top &&
                    row.right < panel.right && row.bottom < panel.bottom && !row.isEmpty,
                    "$item clipped at $row in $panel")
            }
            panel
        }.filterNotNull().distinct()

        val opening = frames()
        assertEquals(240f, opening.last().width, "opening $opening")
        assertEquals(140f, opening.last().height)
        compose.onNodeWithTag(attachRowTag(AttachRow.Photos)).performTouchInput { click() }
        assertEquals(listOf(AttachRow.Photos), picks)
        compose.runOnIdle { phase = AttachPhase.Collapsed }
        val closing = frames()
        for (motion in listOf(opening, closing)) {
            assertTrue(motion.count { it.width in 31f..239f } > 2, "missing intermediate frames: $motion")
            assertTrue(motion.all { it.bottomLeft == opening.first().bottomLeft }, "drifted off +: $motion")
        }
        assertTrue(gone)
    }

    @Test
    fun menuUsesTheCashMenuWidthPaddingAndRowHeightForEveryRowCount() {
        var rows by mutableStateOf(media)
        compose.setContent {
            FlipcashTheme(darkTheme = false) {
                AttachMenu(rows, { picks += it }, Modifier.testTag("menu"))
            }
        }
        for (items in listOf(media, listOf(AttachRow.Cash), listOf(AttachRow.Cash) + media)) {
            compose.runOnIdle { rows = items }
            val menu = compose.onNodeWithTag("menu").fetchSemanticsNode().boundsInRoot
            assertEquals(240f, menu.width)
            assertEquals(20f + 60f * items.size, menu.height)
            items.forEachIndexed { index, item ->
                val row = compose.onNodeWithTag(attachRowTag(item))
                val y = menu.top + 10f + index * 60f
                assertEquals(Rect(menu.left + 10f, y, menu.right - 10f, y + 60f), row.fetchSemanticsNode().boundsInRoot)
                row.performTouchInput { click() }
            }
            assertEquals(items, picks.toList())
            picks.clear()
        }
    }

    @Test
    fun largeTypeKeepsTheLabelOnOneLineInAShortNarrowMenu() {
        compose.setContent {
            FlipcashTheme(darkTheme = true) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    Box(Modifier.size(190.dp, 108.dp)) {
                        AttachMenu(media, {}, Modifier.testTag("menu"))
                    }
                }
            }
        }
        val menu = compose.onNodeWithTag("menu").fetchSemanticsNode().boundsInRoot
        assertEquals(190f, menu.width)
        assertEquals(108f, menu.height)
        for (label in listOf("Photos", "Camera")) {
            val layouts = mutableListOf<TextLayoutResult>()
            val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true)
            assertEquals(1, layouts.single().lineCount)
        }
    }
}
