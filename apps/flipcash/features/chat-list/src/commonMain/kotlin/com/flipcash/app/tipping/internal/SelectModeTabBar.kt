package com.flipcash.app.tipping.internal

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.navigation.HideTabBar
import com.flipcash.app.core.navigation.LocalTabBarPadding
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import com.getcode.ui.components.glass.FloatingChrome

/**
 * Select mode takes the tab bar away, as iOS's edit mode does, and gives its space to the list.
 *
 * Hides the hoisted bar for as long as [isSelecting] holds and returns the list's bottom inset,
 * which eases from the bar's height to zero and back. The bar slides on [FloatingChrome.slideSpec],
 * so the inset runs on the same spring and the last row follows the bar's edge instead of jumping
 * when the mode flips. That spring overshoots slightly, so the inset is held at zero or more for the
 * padding it feeds. With system animations off it snaps.
 */
@Composable
internal fun selectModeTabBarInset(isSelecting: Boolean): State<Dp> {
    HideTabBar(hidden = isSelecting)
    val barHeight = LocalTabBarPadding.current.calculateBottomPadding()
    val reducedMotion = rememberReducedMotion()
    val inset = animateDpAsState(
        targetValue = if (isSelecting) 0.dp else barHeight,
        animationSpec = if (reducedMotion) snap() else FloatingChrome.slideSpec(),
        label = "select mode tab bar inset",
    )
    return remember(inset) { derivedStateOf { inset.value.coerceAtLeast(0.dp) } }
}
