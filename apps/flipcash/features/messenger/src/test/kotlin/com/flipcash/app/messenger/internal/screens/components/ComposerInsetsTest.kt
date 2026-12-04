package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The bar's input row and the jump-to-bottom button both place from [ComposerInsets.sidePx], so the
 * value is what keeps the jump button over the `$` button while the keyboard moves.
 */
class ComposerInsetsTest {

    private val density = Density(1f)

    private class FakeInsets(var bottom: Int) : WindowInsets {
        override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
        override fun getTop(density: Density) = 0
        override fun getRight(density: Density, layoutDirection: LayoutDirection) = 0
        override fun getBottom(density: Density) = bottom
    }

    private fun insets(
        now: Int,
        source: Int = now,
        target: Int = now,
        navigation: Int = NAV,
        compact: Dp = 24.dp,
        normal: Dp = 16.dp,
        restDrop: Dp = REST_DROP.dp,
    ) = ComposerInsets(
        FakeInsets(now),
        FakeInsets(source),
        FakeInsets(target),
        FakeInsets(navigation),
        compact,
        normal,
        restDrop,
    )

    private fun ComposerInsets.px(hasComposer: Boolean) = with(density) { with(this@px) { sidePx(hasComposer) } }

    private fun ComposerInsets.lift(composer: Boolean = true): Int {
        sinksIntoNavigation = composer
        return with(density) { with(this@lift) { liftPx() } }
    }

    @Test
    fun `keyboard down leaves the compact margin`() {
        assertEquals(24, insets(now = 0, source = 0, target = 800).px(hasComposer = true))
    }

    @Test
    fun `keyboard fully up opens out to the normal margin`() {
        assertEquals(16, insets(now = 800, source = 0, target = 800).px(hasComposer = true))
    }

    @Test
    fun `halfway through the animation is halfway between the margins`() {
        assertEquals(20, insets(now = 400, source = 0, target = 800).px(hasComposer = true))
    }

    @Test
    fun `no composer is always the normal margin`() {
        assertEquals(16, insets(now = 0, source = 0, target = 800).px(hasComposer = false))
    }

    @Test
    fun `resting height plus lift matches the bar the keyboard used to pad`() {
        // The scaffold used to pad the whole screen by the keyboard and the bar by the navigation
        // inset the keyboard left uncovered, less its drop. Now the bar keeps one resting height
        // and is lifted, and the two must put its top edge in the same place on every frame.
        val content = 200
        for (navigation in listOf(0, 24, 72)) {
            val restDrop = minOf(REST_DROP, navigation)
            for (ime in listOf(0, 10, 24, 50, 72, 400, 900)) {
                for (drop in 0..restDrop) {
                    val padded = ime + content + maxOf(navigation - ime, 0) - drop
                    val resting = content + navigation - restDrop
                    assertEquals(
                        padded,
                        resting + composerLiftPx(ime, navigation, restDrop, drop),
                        "ime=$ime navigation=$navigation drop=$drop",
                    )
                }
            }
        }
    }

    @Test
    fun `keyboard down lifts nothing`() {
        assertEquals(0, insets(now = 0, source = 0, target = 0).lift())
        assertEquals(0, insets(now = 0, source = 0, target = 0).lift(composer = false))
    }

    @Test
    fun `keyboard up lifts the composer clear of it and out of the navigation bar`() {
        assertEquals(900 - NAV + REST_DROP, insets(now = 900, source = 0, target = 900).lift())
    }

    @Test
    fun `keyboard up lifts a bar with no composer by the keyboard over the navigation bar`() {
        assertEquals(900 - NAV, insets(now = 900, source = 0, target = 900).lift(composer = false))
    }

    @Test
    fun `a keyboard shorter than the navigation bar only gives back the drop`() {
        // Halfway open, the drop has eased to half the rest drop; the keyboard still sits under the bar.
        assertEquals(REST_DROP / 2, insets(now = 20, source = 0, target = 40).lift())
    }

    private companion object {
        const val NAV = 72
        const val REST_DROP = 8
    }
}
