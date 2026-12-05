package com.getcode.ui.components.tray

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The card springs its drawn height, but the size it reports (what a host sheet sizes its detent
 * from) jumps up at once to a taller card and drops only after a shorter one settles: the sheet
 * never measures every frame (#1929).
 */
@RunWith(RobolectricTestRunner::class)
class TrayCardResizeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var pageHeight by mutableStateOf(100.dp)

    private fun setPage(height: Dp) {
        pageHeight = height
        Snapshot.sendApplyNotifications()
    }
    private var reported = 0
    private val resize = TrayResizeState()

    private fun show() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DesignSystem {
                Box(Modifier.width(300.dp)) {
                    TrayCard(
                        style = TrayStyle.Standard,
                        header = { Box(Modifier.height(TrayMetrics.IconSize)) },
                        page = { Box(Modifier.fillMaxWidth().height(pageHeight)) },
                        actions = null,
                        modifier = Modifier.onSizeChanged { reported = it.height },
                        resize = resize,
                    )
                }
            }
        }
        repeat(5) { composeRule.mainClock.advanceTimeByFrame() }
    }

    /** Past the spring's end, then idle, so the settled height the effect writes is applied. */
    private fun settle() {
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    private fun cardHeightPx(page: Dp): Int = with(composeRule.density) {
        (TrayMetrics.Padding * 2 + TrayMetrics.IconSize + TrayMetrics.IconToTitle + page).roundToPx()
    }

    @Test
    fun `the card opens at its height without animating`() {
        show()

        assertEquals(cardHeightPx(100.dp), reported)
        assertEquals(cardHeightPx(100.dp).toFloat(), resize.surfaceHeight())
    }

    @Test
    fun `a taller page reports its height at once and springs the surface up to it`() {
        show()
        setPage(300.dp)
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }

        val tall = cardHeightPx(300.dp)
        assertEquals(tall, reported, "the reported height did not jump up at once")
        assertTrue(resize.surfaceHeight() < tall, "the surface did not animate")

        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(tall.toFloat(), resize.surfaceHeight())
        assertEquals(tall, reported)
    }

    @Test
    fun `a shorter page keeps the taller height until the surface settles`() {
        show()
        setPage(300.dp)
        composeRule.mainClock.advanceTimeBy(1_000)
        setPage(100.dp)
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }

        val tall = cardHeightPx(300.dp)
        val short = cardHeightPx(100.dp)
        assertEquals(tall, reported, "the reported height dropped before the surface settled")
        assertTrue(resize.surfaceHeight() > short, "the surface did not animate")

        settle()
        assertEquals(short.toFloat(), resize.surfaceHeight())
        assertEquals(short, reported)
    }
}
