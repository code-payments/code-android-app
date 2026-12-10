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
 * A tab home's top bar: only its [actions], at the end of a [TabTitleDefaults.BarRowHeight] row
 * under the status bar. The tab's title is not in the bar but in the list under it
 * ([TabLargeTitle]), so it scrolls away with the list while the actions stay put.
 *
 * The bar is transparent: a list passing under it shows through, and the screen's TopScrollEdge
 * blurs it there. Pad the list by the bar's full height, so the title row comes to rest under the
 * bar's row, where M3's large flexible bar draws its open title.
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
                .height(TabTitleDefaults.BarRowHeight)
                .padding(end = ActionsEndPadding),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

/**
 * A tab home's large title, drawn as the first row of the tab's list so it scrolls up and out with
 * the list and is back in place whenever the list is at its top. At rest it sits under
 * [TabTopAppBar]'s row as M3's large flexible bar draws its open title: a
 * [TabTitleDefaults.TitleRowHeight] row with the text at its top on the 16dp keyline.
 *
 * The style is that bar's open title, `displaySmall` (36sp), in SemiBold, the family's heaviest
 * weight, where iOS draws its tab titles Bold. A larger font scale grows the row rather than
 * clipping the title.
 *
 * @param listHorizontalPadding The list's own start and end content padding. The row reaches
 * through it, so the title stays on the screen's keyline in a padded list.
 * @param visible False fades the title out but keeps its row, so the rows below don't move: the
 * chat list's select mode, whose bar takes the title's place.
 */
@Composable
fun TabLargeTitle(
    title: String,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    listHorizontalPadding: Dp = 0.dp,
    visible: Boolean = true,
) {
    Box(
        modifier = modifier
            .bleedHorizontally(listHorizontalPadding)
            .fillMaxWidth()
            .heightIn(min = TabTitleDefaults.TitleRowHeight)
            .padding(
                start = TabTitleDefaults.Keyline,
                end = TabTitleDefaults.TitleEndPadding,
                bottom = TabTitleDefaults.TitleBottomPadding,
            ),
        contentAlignment = Alignment.TopStart,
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
            val height = (constraints.maxHeight - TabTitleDefaults.TitleRowHeight.roundToPx())
                .coerceAtLeast(0)
            val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
            layout(placeable.width, height) { placeable.place(0, 0) }
        }

/**
 * The tab title's geometry, M3's large flexible top app bar's at rest (no subtitle): a 64dp row of
 * controls over a 56dp row for the open title, 120dp in all.
 */
object TabTitleDefaults {
    /** The bar's row under the status bar: M3's collapsed (small) bar height. */
    val BarRowHeight: Dp = 64.dp

    /** The title's row in the list: M3's open bar height (120dp) less its [BarRowHeight]. */
    val TitleRowHeight: Dp = 56.dp

    /** Where the title starts from the screen's edge. */
    val Keyline: Dp = 16.dp

    /** Where a long title ellipsizes from the screen's end, as M3's open title does. */
    val TitleEndPadding: Dp = 8.dp

    /** Under the title's 44sp line, the rest of its [TitleRowHeight]. */
    val TitleBottomPadding: Dp = 12.dp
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

private val ActionsEndPadding = 4.dp
