package com.flipcash.shared.common.ui.profile

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.ui.components.TopScrollEdge
import dev.chrisbanes.haze.HazeState

/**
 * [TopScrollEdge] for a profile, whose cover runs under the status bar and app bar. Like iOS
 * (`hidesTopScrollEdge(untilOffset:)`), it only shows once the cover has scrolled halfway up, so
 * the cover reads clean at rest.
 */
@Composable
fun ProfileTopScrollEdge(
    hazeState: HazeState,
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
) {
    TopScrollEdge(
        hazeState = hazeState,
        scrollState = scrollState,
        height = profileTopScrollEdgeHeight(),
        modifier = modifier,
        threshold = ProfileCoverHeight / 2,
    )
}

/** [ProfileTopScrollEdge] for a profile in a lazy list whose first item is the header. */
@Composable
fun ProfileTopScrollEdge(
    hazeState: HazeState,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    TopScrollEdge(
        hazeState = hazeState,
        listState = listState,
        height = profileTopScrollEdgeHeight(),
        modifier = modifier,
        threshold = ProfileCoverHeight / 2,
    )
}

/**
 * Whether a profile's cover still runs under the status bar and the app bar at [scrollState]'s
 * offset, so the bar's controls and the status bar's icons sit on it.
 */
@Composable
fun isCoverUnderBar(scrollState: ScrollState): Boolean {
    val coverPastBarPx = with(LocalDensity.current) { (ProfileCoverHeight - profileTopScrollEdgeHeight()).toPx() }
    val underBar by remember(scrollState, coverPastBarPx) {
        derivedStateOf { scrollState.value < coverPastBarPx }
    }
    return underBar
}

/** [isCoverUnderBar] for a profile in a lazy list whose first item is the header. */
@Composable
fun isCoverUnderBar(listState: LazyListState): Boolean {
    val coverPastBarPx = with(LocalDensity.current) { (ProfileCoverHeight - profileTopScrollEdgeHeight()).toPx() }
    val underBar by remember(listState, coverPastBarPx) {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < coverPastBarPx
        }
    }
    return underBar
}

// The status bar and the app bar's row of buttons.
@Composable
private fun profileTopScrollEdgeHeight(): Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp
