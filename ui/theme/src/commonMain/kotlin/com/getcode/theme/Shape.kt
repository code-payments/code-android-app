package com.getcode.theme

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import com.getcode.view.shapes.TriangleCutShape

internal val shapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(15.dp)
)

/**
 * The M3 shape scale the M3 Expressive bridge provides. Every slot is M3's default (4, 8, 12, 16
 * and 28dp, as `Shapes()` gives); none is taken from this theme's tokens. Some radii coincide:
 * small and medium equal this theme's M2 small and medium, extra-small equals [tiny], and
 * extra-large equals the tray card's 28dp corner (`TrayMetrics.CornerRadius`). Large does not: M3's
 * is 16dp, the M2 large 15dp. The expressive slots (`largeIncreased`, `extraLargeIncreased`,
 * `extraExtraLarge`) are left unset, so they are M3's defaults too.
 */
internal val material3Shapes = androidx.compose.material3.Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

val Shapes.tiny: CornerBasedShape
    @Composable get() = RoundedCornerShape(4.dp)
val Shapes.extraSmall: CornerBasedShape
    @Composable get() = RoundedCornerShape(6.dp)

val Shapes.extraLarge: CornerBasedShape
    @Composable get() = RoundedCornerShape(20.dp)

val Shapes.xxl: CornerBasedShape
    @Composable get() = RoundedCornerShape(30.dp)

@Composable
fun Shapes.receipt(step: Dp = CodeTheme.dimens.grid.x2) = TriangleCutShape(step)

/**
 * This shape's corner radius as a [Dp], for a caller that has to recombine or animate the corners
 * itself rather than hand the shape straight to a modifier.
 *
 * Reads [topStart]: a shape whose corners differ has no single radius to report, so this is for the
 * uniform tokens in [shapes] and the extensions beside them.
 */
@Composable
fun CornerBasedShape.cornerRadius(): Dp {
    val density = LocalDensity.current
    val ref = Size(10_000f, 10_000f)
    return with(density) { topStart.toPx(ref, this).toDp() }
}

/**
 * Returns a new [RoundedCornerShape] whose corners are concentric with this shape,
 * inset by [inset]. Useful for nested rounded rectangles (e.g. a thumb inside a track)
 * where the inner corners should run parallel to the outer ones.
 */
@Composable
fun CornerBasedShape.inset(inset: Dp): RoundedCornerShape {
    val density = LocalDensity.current
    // Use a large reference size so percentage-based CornerSizes resolve to absolute values.
    val ref = Size(10_000f, 10_000f)
    fun CornerSize.shrink(): Dp = max(0.dp, with(density) { toPx(ref, this).toDp() } - inset)
    return RoundedCornerShape(
        topStart = topStart.shrink(),
        topEnd = topEnd.shrink(),
        bottomEnd = bottomEnd.shrink(),
        bottomStart = bottomStart.shrink(),
    )
}

