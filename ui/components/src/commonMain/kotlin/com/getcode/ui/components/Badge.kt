package com.getcode.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.getcode.theme.CodeTheme
import com.getcode.theme.onAccent


private fun Modifier.squareMinSize(): Modifier = layout { measurable, constraints ->
    val intrinsicHeight = measurable.minIntrinsicHeight(constraints.maxWidth)
    val squaredConstraints = constraints.copy(
        minWidth = maxOf(constraints.minWidth, intrinsicHeight).coerceAtMost(constraints.maxWidth)
    )
    val placeable = measurable.measure(squaredConstraints)
    layout(placeable.width, placeable.height) {
        placeable.placeRelative(0, 0)
    }
}

/** An unread count as a badge or divider shows it: past 99 it reads "99+". */
fun unreadCountLabel(count: Int): String = if (count > 99) "99+" else count.toString()

@Composable
fun Badge(
    count: Int,
    modifier: Modifier = Modifier,
    color: Color = CodeTheme.colors.unreadIndicator,
    contentColor: Color = CodeTheme.colors.onAccent,
    textStyle: TextStyle = CodeTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
    scale: Float = 1f,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = CodeTheme.dimens.grid.x1,
        vertical = 3.dp,
    ),
    height: Dp = Dp.Unspecified,
    enterTransition: EnterTransition = scaleIn(tween(durationMillis = 300)) + fadeIn(),
    exitTransition: ExitTransition = fadeOut() + scaleOut(tween(durationMillis = 300))
) {
    AnimatedVisibility(
        modifier = modifier,
        visible = count > 0,
        enter = enterTransition,
        exit = exitTransition
    ) {
        val text = if (count == 0) "" else unreadCountLabel(count)

        val scaledTextStyle = if (scale == 1f) textStyle else textStyle.copy(
            fontSize = textStyle.fontSize * scale
        )

        Box(
            modifier = Modifier
                .squareMinSize()
                .then(if (height.isSpecified) Modifier.height(height * scale) else Modifier)
                .clip(CircleShape)
                .background(color)
                .padding(contentPadding.scaled(scale)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = scaledTextStyle,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun PaddingValues.scaled(scale: Float): PaddingValues {
    if (scale == 1f) return this
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(direction) * scale,
        top = calculateTopPadding() * scale,
        end = calculateEndPadding(direction) * scale,
        bottom = calculateBottomPadding() * scale,
    )
}
