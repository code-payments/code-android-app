package com.getcode.ui.core

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.ButtonMetrics

/**
 * Pads a screen's bottom actions [length] above the 3-button navigation bar or the keyboard, or
 * above the device's bottom edge when neither covers it; iOS's `bottomEdgePadding()`.
 *
 * In gesture navigation the gap is measured from the glass, not from the handle's inset, and is at
 * least [ButtonMetrics.BottomEdgeInsetGesture], so the last button clears the handle. Apply it to the
 * view that meets the bottom of the screen, in place of `navigationBarsPadding()` and a bottom
 * padding. It takes the keyboard's inset itself, so the keyboard lifts the actions once: an
 * `imePadding()` under it adds nothing, and an ancestor must not pad for the navigation bar.
 *
 * The space this takes depends on the navigation mode, so a list, fade or toast behind a pinned
 * action measures the action rather than adding up its height.
 */
@Composable
fun Modifier.bottomEdgePadding(length: Dp = ButtonMetrics.BottomEdgeInset): Modifier {
    // In gesture navigation the handle is drawn inside the bottom 24 dp, so 20 dp leaves the button
    // about 10 dp above it. Raise the floor to the gesture inset as a minimum inset, so the keyboard
    // and the 3-button bar, which are taller, win and nothing jumps as the keyboard opens.
    val hasHandle = WindowInsets.navigationBars.getBottom(LocalDensity.current) > 0
    val handleClearance = if (hasHandle) (ButtonMetrics.BottomEdgeInsetGesture - length).coerceAtLeast(0.dp) else 0.dp
    return windowInsetsPadding(WindowInsets.bottomEdge.union(WindowInsets(bottom = handleClearance)))
        .padding(bottom = length)
}

/**
 * What covers the bottom of the window and takes taps: the 3-button navigation bar or the keyboard,
 * whichever is taller, and nothing for the gesture handle. [bottomEdgePadding] pads by it.
 */
val WindowInsets.Companion.bottomEdge: WindowInsets
    @Composable get() = tappableElement.union(ime).only(WindowInsetsSides.Bottom)

/**
 * [bottomEdgePadding] for a screen whose last action is a text link, so the link's label sits clear
 * of the gesture handle; iOS's `bottomEdgePaddingUnderTextLink()`.
 */
@Composable
fun Modifier.bottomEdgePaddingUnderTextLink(): Modifier =
    bottomEdgePadding(ButtonMetrics.BottomEdgeInsetUnderTextLink)
