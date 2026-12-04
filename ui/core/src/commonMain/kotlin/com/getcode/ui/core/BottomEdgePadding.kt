package com.getcode.ui.core

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.getcode.theme.ButtonMetrics

/**
 * Pads a screen's bottom actions [length] above the device's bottom edge, or above the 3-button
 * navigation bar or the keyboard when one covers it; iOS's `bottomEdgePadding()`.
 *
 * The gesture handle takes no taps, so in gesture navigation the last button sits [length] from the
 * glass, as far from the bottom as from the sides. Apply it to the view that meets the bottom of the
 * screen, in place of `navigationBarsPadding()` and a bottom padding. It takes the keyboard's inset
 * itself, so the keyboard lifts the actions once: an `imePadding()` under it adds nothing, and an
 * ancestor must not pad for the navigation bar.
 */
@Composable
fun Modifier.bottomEdgePadding(length: Dp = ButtonMetrics.BottomEdgeInset): Modifier =
    windowInsetsPadding(WindowInsets.bottomEdge).padding(bottom = length)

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
