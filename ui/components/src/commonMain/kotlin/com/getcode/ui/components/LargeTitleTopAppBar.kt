package com.getcode.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFirst
import androidx.compose.ui.util.lerp
import com.getcode.theme.CodeTheme
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A tab home's title bar: one row, with [title] and [actions] centred on the same line. At
 * [collapsedFraction] 0 the title is large and reads from the 16dp keyline; as the fraction runs
 * to 1 it shrinks into a small title centred in the row. The row's height never changes, so the
 * content under it does not move as the title shrinks.
 *
 * Pass [rememberLargeTitleCollapse] for the list the bar sits over, so the title follows the
 * list's scroll position and is large whenever the list is at its top. The default leaves it large.
 *
 * The large title stops short of [actions] and the small one keeps clear of them on both sides, so
 * a long title ellipsizes rather than running under them. Sizes are M3's large flexible bar's (28sp
 * open, 22sp collapsed) in SemiBold, the family's heaviest weight, where iOS draws its tab titles
 * Bold. The bar is transparent, so a list passing under it shows through, and pads itself below
 * the status bar. [titleTestTag] tags the title text for UI tests.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LargeTitleTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    collapsedFraction: () -> Float = { 0f },
    titleTestTag: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val typography = MaterialTheme.typography
    val openStyle = typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold)
    val collapsedScale = typography.titleLarge.fontSize.value / openStyle.fontSize.value
    val fraction = { collapsedFraction().coerceIn(0f, 1f) }

    CompositionLocalProvider(LocalContentColor provides CodeTheme.colors.textMain) {
        Layout(
            modifier = modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars),
            content = {
                Text(
                    modifier = Modifier
                        .layoutId(TITLE_ID)
                        // Drawn at the open size and scaled down, so the shrink re-places and
                        // redraws the title without measuring it again on every scrolled frame.
                        .graphicsLayer {
                            val scale = lerp(1f, collapsedScale, fraction())
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .semantics { heading() }
                        .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier),
                    text = title,
                    style = openStyle,
                    color = CodeTheme.colors.textMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.layoutId(ACTIONS_ID),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            },
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val keyline = TitleKeyline.roundToPx()
            val actions = measurables.fastFirst { it.layoutId == ACTIONS_ID }
                .measure(constraints.copy(minWidth = 0, minHeight = 0))
            val actionsEnd = ActionsEndPadding.roundToPx()
            // What the actions take at the end, kept clear on both sides of the centred title.
            val endReserved = if (actions.width > 0) actions.width + actionsEnd else keyline
            val openRoom = width - keyline - endReserved
            val centredRoom = width - 2 * max(keyline, endReserved)
            // One measure at the open size that also fits the centred row once scaled down.
            val titleWidth = min(openRoom, (centredRoom / collapsedScale).toInt()).coerceAtLeast(0)
            val title = measurables.fastFirst { it.layoutId == TITLE_ID }
                .measure(Constraints(maxWidth = titleWidth))
            val height = maxOf(
                TopAppBarDefaults.LargeAppBarCollapsedHeight.roundToPx(),
                actions.height,
                title.height,
            )

            layout(width, height) {
                actions.placeRelative(width - actionsEnd - actions.width, (height - actions.height) / 2)
                // Read here and in the layer, so a scroll re-places and redraws the title only.
                val f = fraction()
                val scaledWidth = title.width * lerp(1f, collapsedScale, f)
                val x = lerp(keyline.toFloat(), (width - scaledWidth) / 2f, f)
                title.placeRelative(x.roundToInt(), (height - title.height) / 2)
            }
        }
    }
}

/**
 * How far [listState] has scrolled into a [LargeTitleTopAppBar]'s collapse: 0 while the list is at
 * its top, rising with the scroll position to 1 once it has scrolled [distance]. Pass it to the
 * bar as its `collapsedFraction`.
 *
 * It reads the list's own position rather than taking scroll deltas, so a drag that stops exactly
 * at the top, a fling, a programmatic scroll or select mode all leave the title large at the top.
 */
@Composable
fun rememberLargeTitleCollapse(
    listState: LazyListState,
    distance: Dp = LargeTitleCollapseDistance,
): () -> Float {
    val distancePx = with(LocalDensity.current) { distance.toPx() }
    return remember(listState, distancePx) {
        val depth = ScrollDepth(listState)
        val fraction: () -> Float = { (depth.upTo(distancePx) / distancePx).coerceIn(0f, 1f) }
        fraction
    }
}

/**
 * How far a list has scrolled past its top. A lazy list reports only its first visible item and
 * the offset into it, and it counts an empty leading row (the chat list's notice and archive slots)
 * as scrolled past as soon as the list moves, so the depth adds up the sizes of the rows above the
 * first visible one, as last seen on screen.
 */
private class ScrollDepth(private val list: LazyListState) {
    private val sizes = HashMap<Int, Int>()

    /** The depth in pixels, or anything at or past [limit] once it is that deep. */
    fun upTo(limit: Float): Float {
        if (!list.canScrollBackward) return 0f
        list.layoutInfo.visibleItemsInfo.forEach { sizes[it.index] = it.size }
        var depth = list.firstVisibleItemScrollOffset.toFloat()
        for (index in 0 until list.firstVisibleItemIndex) {
            if (depth >= limit) return depth
            // A row above that was never on screen: the list jumped there, so it is past the top.
            depth += sizes[index] ?: return limit
        }
        return depth
    }
}

/** How far a list scrolls while its title shrinks: the large flexible bar's collapse. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
val LargeTitleCollapseDistance: Dp =
    TopAppBarDefaults.LargeFlexibleAppBarWithoutSubtitleExpandedHeight -
        TopAppBarDefaults.LargeAppBarCollapsedHeight

private val TitleKeyline = 16.dp
private val ActionsEndPadding = 4.dp
private const val TITLE_ID = "title"
private const val ACTIONS_ID = "actions"
