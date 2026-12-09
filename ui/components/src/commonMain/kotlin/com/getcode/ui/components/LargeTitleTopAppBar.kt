package com.getcode.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.TwoRowsTopAppBar
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.getcode.theme.CodeTheme

/**
 * A tab home's title bar: [title] large at the start, under the bar's controls, collapsing as the
 * content scrolls into a small title centred in the controls' row. [navigationIcon] and [actions]
 * stay in that row throughout.
 *
 * This is M3's [TwoRowsTopAppBar] at the large flexible bar's heights, driven by [scrollBehavior]:
 * pass [rememberLargeTitleScrollBehavior] and attach its `nestedScrollConnection` to a parent of
 * the scrolling content, so the title follows the scroll position and opens again once the content
 * is back at its start. Null leaves the title open.
 *
 * The bar centres both rows' titles; the open one fills its row and reads from the start, so only
 * the collapsed one shows centred. The bar is transparent, so a list passing under it shows
 * through, and pads itself below the status bar. Each row keeps M3's title size and takes SemiBold,
 * the family's heaviest weight, where iOS draws its tab titles Bold. [titleTestTag] tags the title
 * text for UI tests.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LargeTitleTopAppBar(
    title: String,
    scrollBehavior: TopAppBarScrollBehavior?,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    TwoRowsTopAppBar(
        title = { expanded ->
            Text(
                modifier = Modifier
                    .then(if (expanded) Modifier.fillMaxWidth() else Modifier)
                    .semantics { heading() }
                    .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier),
                text = title,
                // The bar hands each row its own M3 style; only the weight is Flipcash's.
                style = LocalTextStyle.current.copy(fontWeight = FontWeight.SemiBold),
                textAlign = if (expanded) TextAlign.Start else TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        titleHorizontalAlignment = Alignment.CenterHorizontally,
        collapsedHeight = TopAppBarDefaults.LargeAppBarCollapsedHeight,
        expandedHeight = TopAppBarDefaults.LargeFlexibleAppBarWithoutSubtitleExpandedHeight,
        windowInsets = WindowInsets.statusBars,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
            navigationIconContentColor = CodeTheme.colors.textMain,
            titleContentColor = CodeTheme.colors.textMain,
            actionIconContentColor = CodeTheme.colors.textMain,
        ),
        scrollBehavior = scrollBehavior,
    )
}

/**
 * M3's exit-until-collapsed behavior for a [LargeTitleTopAppBar]: a scroll into the content
 * collapses the title first, and the title opens again once the content is back at its start.
 * Attach its `nestedScrollConnection` to a parent of the scrolling content.
 *
 * Until a bar has measured how far it can collapse, M3's behavior takes every scroll, so a screen
 * whose bar is missing or ignores the behavior could not scroll at all. This one leaves scrolls to
 * the content until then. [canScroll] false also leaves them to the content: pass it when the bar
 * can be swapped out (select mode) while the connection stays on the content.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberLargeTitleScrollBehavior(
    canScroll: () -> Boolean = { true },
    state: TopAppBarState = rememberTopAppBarState(),
): TopAppBarScrollBehavior {
    val enabled by rememberUpdatedState(canScroll)
    return TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = state,
        canScroll = { enabled() && state.heightOffsetLimit != -Float.MAX_VALUE },
    )
}
