package com.getcode.ui.core

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Indication
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.getcode.theme.CodeTheme

inline fun Modifier.addIf(
    predicate: Boolean,
    crossinline whenTrue: @Composable () -> Modifier,
): Modifier = composed {
    if (predicate) {
        this.then(whenTrue())
    } else {
        this
    }
}

/**
 * A click with no indication at all.
 *
 * [role] defaults to null to leave every existing caller's semantics as they were; pass
 * [Role.Button] when the target is one, so dropping the ripple does not also drop what a screen
 * reader announces.
 */
fun Modifier.noRippleClickable(
    enabled: Boolean = true,
    role: Role? = null,
    onClick: () -> Unit,
) = this.clickable(
    enabled = enabled,
    role = role,
    indication = null,
    interactionSource = null,
    onClick = onClick
)

fun Modifier.unboundedClickable(
    enabled: Boolean = true,
    role: Role = Role.Button,
    interactionSource: MutableInteractionSource? = null,
    rippleRadius: Dp = 24.dp,
    onClick: () -> Unit,
) = this.composed {
    val interaction = interactionSource ?: remember { MutableInteractionSource() }

    val ripple = if (LocalInspectionMode.current) {
        null
    } else {
        ripple(bounded = false, radius = rippleRadius)
    }
    clickable(
        onClick = onClick,
        enabled = enabled,
        role = role,
        interactionSource = interaction,
        indication = ripple,
    )
}

/**
 * A tap target that is not a `FlipcashButton`: the theme's bounded ripple inside [shape], the
 * [role] for screen readers, and a dim to half opacity while disabled. Press feedback is the ripple
 * only; there is no scale.
 */
fun Modifier.pressable(
    enabled: Boolean = true,
    shape: Shape = RectangleShape,
    role: Role = Role.Button,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier = this
    .graphicsLayer { alpha = if (enabled) 1f else PRESSABLE_DISABLED_ALPHA }
    .clip(shape)
    .clickable(
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = onClick,
    )

/** The opacity a disabled [pressable] dims to, as iOS's `.pressable` draws it. */
private const val PRESSABLE_DISABLED_ALPHA = 0.5f


fun Modifier.debugBounds(color: Color = Color.Magenta, shape: Shape = RectangleShape) = // colour-literal: debug tool
    this.border(1.dp, color, shape)

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.longClickable(
    enabled: Boolean = true,
    onLongClickLabel: String? = null,
    indication: Indication? = null,
    role: Role? = null,
    onLongClick: () -> Unit
) = this.combinedClickable(
    interactionSource = null,
    indication = indication,
    enabled = enabled,
    onLongClickLabel = onLongClickLabel,
    onLongClick = onLongClick,
    role = role,
    onClick = {}
)

fun Modifier.measured(block: (DpSize) -> Unit): Modifier = composed {
    val density = LocalDensity.current
    onPlaced { block(it.size.toDp(density)) }
}

fun Modifier.measuredIntSize(block: (IntSize) -> Unit): Modifier = onPlaced { block(it.size) }

/**
 * Draws circle with a solid [color] behind the content.
 *
 * @param color The color of the circle.
 * @param padding The padding to be applied externally to the circular shape. It determines the spacing between
 * the edge of the circle and the content inside.
 *
 * @return Combined [Modifier] that first draws the background circle and then centers the layout.
 */
fun Modifier.circleBackground(color: Color, padding: Dp): Modifier {
    val backgroundModifier = drawBehind {
        drawCircle(color, size.width / 2f, center = Offset(size.width / 2f, size.height / 2f))
    }

    val layoutModifier = layout { measurable, constraints ->
        // Adjust the constraints by the padding amount
        val adjustedConstraints = constraints.offset(-padding.roundToPx())

        // Measure the composable with the adjusted constraints
        val placeable = measurable.measure(adjustedConstraints)

        // Get the current max dimension to assign width=height
        val currentHeight = placeable.height
        val currentWidth = placeable.width
        val newDiameter = maxOf(currentHeight, currentWidth) + padding.roundToPx() * 2

        // Assign the dimension and the center position
        layout(newDiameter, newDiameter) {
            // Place the composable at the calculated position
            placeable.placeRelative(
                (newDiameter - currentWidth) / 2,
                (newDiameter - currentHeight) / 2
            )
        }
    }

    return this then backgroundModifier then layoutModifier
}

fun Modifier.punchRectangle(brush: Brush, blendMode: BlendMode = BlendMode.Src) =
    this.drawWithContent {
        drawRect(
            brush,
            blendMode = blendMode
        )

        drawContent()
    }

fun Modifier.punchCircle(brush: Brush, blendMode: BlendMode = BlendMode.Src) = drawWithContent {
    drawCircle(brush = brush, blendMode = blendMode)
    drawContent()
}

@Composable
fun Modifier.withTopBorder(color: Color = CodeTheme.colors.brandLight) = drawBehind {
    val strokeWidth = Dp.Hairline.toPx()
    drawLine(
        color = color,
        Offset(0f, 0f),
        Offset(size.width, 0f),
        strokeWidth
    )
}

// The height fed to [startY]/[endY] is the live draw size rather than a placement-captured one:
// a stale height and a live `size` disagree by a frame while the content is resizing (a sheet being
// dragged between detents), which lands the gradient short of the real edge.
fun Modifier.drawWithGradient(
    color: Color,
    startY: ContentDrawScope.(Float) -> Float,
    endY: ContentDrawScope.(Float) -> Float = { Float.POSITIVE_INFINITY },
    blendMode: BlendMode = BlendMode.SrcOver
) = this
    .graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
    }
    .drawWithContent {
        val colors = listOf(Color.Transparent, color)
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                startY = startY(size.height),
                endY = endY(size.height).takeIf { it != Float.POSITIVE_INFINITY } ?: size.height,
                colors = colors,
            ),
            blendMode = blendMode
        )
    }

fun Modifier.drawWithGradient(
    brush: (Float, Float) -> Brush,
    startY: ContentDrawScope.(Float) -> Float,
    endY: ContentDrawScope.(Float) -> Float = { Float.POSITIVE_INFINITY },
    blendMode: BlendMode = BlendMode.SrcOver
) = this
    .graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
    }
    .drawWithContent {
        drawContent()
        drawRect(
            brush = brush(
                startY(size.height),
                endY(size.height).takeIf { it != Float.POSITIVE_INFINITY } ?: size.height
            ),
            blendMode = blendMode
        )
    }

private val gradientSize
    @Composable get() = CodeTheme.dimens.staticGrid.x12

/**
 * Fades the list against [color] at whichever edge can still be scrolled toward.
 *
 * Pass [showAtStartAlways]/[showAtEndAlways] for content whose height changes underneath the list
 * — a fade that's added and removed by scroll position blinks out whenever the viewport resizes.
 * [fadeSize] overrides the default fade depth.
 */
fun Modifier.verticalScrollStateGradient(
    scrollState: LazyListState,
    color: Color = Color.Unspecified,
    showAtStart: Boolean = true,
    showAtStartAlways: Boolean = false,
    showAtEnd: Boolean = true,
    showAtEndAlways: Boolean = false,
    isLongGradient: Boolean = false,
    fadeSize: Dp? = null,
): Modifier = composed {
    val backgroundColor = color.takeOrElse { CodeTheme.colors.backgroundMain }
    val gradientSizePx = with(LocalDensity.current) { (fadeSize ?: gradientSize).toPx() } *
            if (fadeSize == null && isLongGradient) 1.5f else 1f
    this
        .addIf((showAtStart && !scrollState.isScrolledToStart()) || showAtStartAlways) {
            Modifier.drawWithGradient(
                color = backgroundColor,
                startY = { gradientSizePx },
                endY = { 0f },
            )
        }
        .addIf((showAtEnd && !scrollState.isScrolledToEnd()) || showAtEndAlways) {
            Modifier.drawWithGradient(
                color = backgroundColor,
                startY = { size.height - gradientSizePx },
            )
        }
}

fun Modifier.horizontalScrollStateGradient(
    scrollState: LazyListState,
    color: Color,
    showAtStart: Boolean = true,
    showAtEnd: Boolean = true,
): Modifier = composed {
    val gradientSizePx =
        with(LocalDensity.current) { gradientSize.toPx() }
    this
        .addIf(showAtStart && !scrollState.isScrolledToStart()) {
            Modifier.drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            color,
                            Color.Transparent,
                        ),
                        startX = 0f,
                        endX = gradientSizePx,
                    ),
                )
            }
        }
        .addIf(showAtEnd && !scrollState.isScrolledToEnd()) {
            Modifier.drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            color,
                        ),
                        startX = size.width - gradientSizePx,
                        endX = size.width,
                    ),
                )
            }
        }
}

fun Modifier.verticalScrollStateGradient(
    scrollState: LazyGridState,
    color: Color,
    showAtStart: Boolean = true,
    showAtEnd: Boolean = true,
): Modifier = composed {
    val gradientSizePx =
        with(LocalDensity.current) { gradientSize.toPx() }
    this
        .addIf(showAtStart && !scrollState.isVerticallyScrolledToStart()) {
            Modifier.drawWithGradient(
                color = color,
                startY = { gradientSizePx },
                endY = { 0f },
            )
        }
        .addIf(showAtEnd && !scrollState.isVerticallyScrolledToEnd()) {
            Modifier.drawWithGradient(
                color = color,
                startY = { size.height - gradientSizePx },
            )
        }
}

/**
 * [startInset] and [endInset] move the fades in from the edges, for content that runs on under
 * the status bar or an opaque pinned bar: the inset stays solid and the fade finishes where it starts.
 */
fun Modifier.verticalScrollStateGradient(
    scrollState: ScrollState,
    color: Color = Color.Unspecified,
    showAtStart: Boolean = true,
    showAtStartAlways: Boolean = false,
    showAtEnd: Boolean = true,
    showAtEndAlways: Boolean = false,
    isLongGradient: Boolean = false,
    startInset: Dp = 0.dp,
    endInset: Dp = 0.dp,
): Modifier = composed {
    val backgroundColor = color.takeOrElse { CodeTheme.colors.backgroundMain }
    val gradientSizePx =
        with(LocalDensity.current) { gradientSize.toPx() } * if (isLongGradient) 1.5f else 1f
    val startInsetPx = with(LocalDensity.current) { startInset.toPx() }
    val endInsetPx = with(LocalDensity.current) { endInset.toPx() }
    this
        .addIf((showAtStart && scrollState.value > 0) || showAtStartAlways) {
            Modifier.drawWithGradient(
                color = backgroundColor,
                startY = { startInsetPx + gradientSizePx },
                endY = { startInsetPx },
            )
        }
        .addIf((showAtEnd && scrollState.value < scrollState.maxValue) || showAtEndAlways) {
            Modifier.drawWithGradient(
                color = backgroundColor,
                startY = { size.height - endInsetPx - gradientSizePx },
                endY = { size.height - endInsetPx },
            )
        }
}

fun LazyListState.isScrolledToEnd(): Boolean {
    val lastItem = layoutInfo.visibleItemsInfo.lastOrNull()
    return lastItem == null ||
            (lastItem.index == layoutInfo.totalItemsCount - 1 && lastItem.size + lastItem.offset <= layoutInfo.viewportEndOffset)
}

fun LazyListState.isScrolledToStart(): Boolean {
    val firstItem = layoutInfo.visibleItemsInfo.firstOrNull()
    return firstItem == null || firstItem.offset == 0
}

fun LazyGridState.isVerticallyScrolledToEnd(): Boolean {
    val lastItem = layoutInfo.visibleItemsInfo.lastOrNull()
    return lastItem == null ||
            (lastItem.index == layoutInfo.totalItemsCount - 1 && lastItem.size.height + lastItem.offset.y <= layoutInfo.viewportEndOffset)
}

fun LazyGridState.isVerticallyScrolledToStart(): Boolean {
    val firstItem = layoutInfo.visibleItemsInfo.firstOrNull()
    return firstItem == null || firstItem.offset.y == 0
}

@Composable
fun Modifier.fadingEdge(
    brush: Brush = remember {
        Brush.verticalGradient(
            0f to Color.Transparent,
            0.5f to Color.Black, // colour-literal: a DstIn mask; only its alpha counts
            1f to Color.Transparent
        )
    }
) = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        drawRect(brush = brush, blendMode = BlendMode.DstIn)
    }

fun Modifier.dashedBorder(
    strokeWidth: Dp,
    dashWidth: Dp = strokeWidth,
    gapWidth: Dp = dashWidth,
    dashColor: Color,
    shape: Shape
) = this.drawBehind {
    val outline = shape.createOutline(size, layoutDirection, this)
    val pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashWidth.toPx(), gapWidth.toPx()), 0f)
    drawOutline(
        outline = outline,
        color = dashColor,
        style = Stroke(width = strokeWidth.toPx(), pathEffect = pathEffect)
    )
}

/**
 * Applies a blend mode with a percentage (strength) on top of the content.
 *
 * @param blendMode     The Porter-Duff or extended blend mode to use
 * @param strength      0f = no effect, 1f = full blend mode (0%–100%)
 * @param blendColor    Color that will be blended with the content.
 *                      Common choices:
 *                        • Color.Black → Multiply, Overlay, Burn, etc.
 *                        • Color.White → Screen, Dodge, SoftLight, etc.
 */
fun Modifier.blendMode(
    blendMode: BlendMode?,
    strength: Float = 1f,
    blendColor: Color = Color.White, // colour-literal: a blend operand, not a colour drawn as such
) = this
    .graphicsLayer {
        // Required for custom BlendMode + alpha to work correctly
        compositingStrategy = CompositingStrategy.Offscreen
    }
    .drawWithContent {
        // 1. Draw the original content (image, children, etc.)
        drawContent()

        if (blendMode != null) {
            // 2. Draw the blend overlay with controlled alpha & blend mode
            drawRect(
                color = blendColor,
                alpha = strength.coerceIn(0f, 1f),
                blendMode = blendMode
            )
        }
    }

/**
 * Applies a repeating pattern with blend mode + strength
 */
fun Modifier.patternBlend(
    pattern: ImageBitmap,
    blendMode: BlendMode?,
    strength: Float = 0.5f
) = this
    .drawWithContent {
        drawContent()

        val shaderBrush = ShaderBrush(
            ImageShader(
                image = pattern,
                tileModeX = TileMode.Repeated,
                tileModeY = TileMode.Repeated,
            )
        )

        drawRect(
            brush = shaderBrush,
            alpha = strength.coerceIn(0f, 1f),
            blendMode = blendMode ?: BlendMode.SrcOver
        )
    }

fun Modifier.textFieldTestTag(tag: String): Modifier =
    this
        .testTag(tag)
        .semantics { contentDescription = tag }