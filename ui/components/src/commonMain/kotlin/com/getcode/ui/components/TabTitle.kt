package com.getcode.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme

/**
 * A tab home's top bar: only its [actions], at the end of a [TabTitleDefaults.RowHeight] row
 * [TabTitleDefaults.TopSpace] under the status bar. The actions' end padding puts a 40dp control
 * circle on the 16dp keyline, where iOS draws its trailing bar button, rather than M3's 4dp slot
 * padding, which leaves the circle 8dp from the edge. The tab's title is not in the bar but in the list under it ([TabLargeTitle]), so
 * it scrolls away with the list while the actions stay put.
 *
 * The bar is transparent: a list passing under it shows through, and the screen's TopScrollEdge
 * blurs it there. Pad the list by the bar's height less [TabTitleDefaults.RowHeight], so the title
 * row comes to rest in the bar's row, beside the actions.
 */
@Composable
fun TabTopAppBar(
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    CompositionLocalProvider(LocalContentColor provides CodeTheme.colors.textMain) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = TabTitleDefaults.TopSpace)
                .height(TabTitleDefaults.RowHeight)
                .padding(end = ActionsEndPadding),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

/**
 * A tab home's large title, drawn as the first row of the tab's list so it scrolls up and out with
 * the list and is back in place whenever the list is at its top. The row is as tall as
 * [TabTopAppBar]'s, so at rest the title reads from the 16dp keyline, centred on the bar's actions.
 *
 * The style is M3's large flexible bar's open title, `displaySmall` (36sp), in SemiBold, the family's
 * heaviest weight, where iOS draws its tab titles Bold. Its 44sp line fits the 64dp row.
 *
 * @param listHorizontalPadding The list's own start and end content padding. The row reaches
 * through it, so the title stays on the screen's keyline in a padded list.
 * @param trailingSpace Room kept clear at the end for the bar's actions, so a long title ellipsizes
 * before them rather than running under them.
 * @param visible False fades the title out but keeps its row, so the rows below don't move: the
 * chat list's select mode, whose bar takes the title's place.
 */
@Composable
fun TabLargeTitle(
    title: String,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    listHorizontalPadding: Dp = 0.dp,
    trailingSpace: Dp = TabTitleDefaults.TrailingSpaceBesideAction,
    visible: Boolean = true,
) {
    Box(
        modifier = modifier
            .bleedHorizontally(listHorizontalPadding)
            .fillMaxWidth()
            .heightIn(min = TabTitleDefaults.RowHeight)
            .padding(start = TabTitleDefaults.Keyline, end = trailingSpace),
        contentAlignment = Alignment.CenterStart,
    ) {
        AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
            Text(
                modifier = Modifier
                    .semantics { heading() }
                    .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier),
                text = title,
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.SemiBold),
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * `fillParentMaxSize` for a full-height row under a [TabLargeTitle] (an empty state, a loading
 * spacer): the list's view less the title's row, so the row fills what shows below the title at
 * rest and the list does not scroll by the title's height.
 */
fun LazyItemScope.fillParentMaxSizeBelowTabTitle(): Modifier =
    Modifier
        .fillParentMaxSize()
        .layout { measurable, constraints ->
            val height = (constraints.maxHeight - TabTitleDefaults.RowHeight.roundToPx())
                .coerceAtLeast(0)
            val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
            layout(placeable.width, height) { placeable.place(0, 0) }
        }

object TabTitleDefaults {
    /** The bar's row under the status bar, and the title's row in the list: M3's small bar height. */
    val RowHeight: Dp = 64.dp

    /**
     * Space between the status bar and the bar's row, so the title and actions sit as far below the
     * status bar's text as iOS's do.
     */
    val TopSpace: Dp = 8.dp

    /** Where the title starts from the screen's edge. */
    val Keyline: Dp = 16.dp

    /** What one 48dp action takes at the bar's end, with the bar's end padding. */
    val TrailingSpaceBesideAction: Dp = 48.dp + ActionsEndPadding
}

/** Widens a row by [padding] on each side and shifts it back, so it spans its parent's padding. */
private fun Modifier.bleedHorizontally(padding: Dp): Modifier =
    if (padding == 0.dp) this
    else layout { measurable, constraints ->
        val extra = padding.roundToPx()
        val placeable = measurable.measure(
            constraints.copy(
                minWidth = constraints.minWidth + 2 * extra,
                maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + 2 * extra else constraints.maxWidth,
            ),
        )
        layout(placeable.width - 2 * extra, placeable.height) { placeable.placeRelative(-extra, 0) }
    }

// A 48dp IconButton draws its 40dp circle 4dp in from its edge, so 12dp puts the circle on 16dp.
private val ActionsEndPadding = 12.dp
