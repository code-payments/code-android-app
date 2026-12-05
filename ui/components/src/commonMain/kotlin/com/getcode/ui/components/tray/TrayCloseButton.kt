package com.getcode.ui.components.tray

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.getcode.theme.CodeTheme
import com.getcode.ui.core.expandedTouchTarget
import com.getcode.ui.core.pressable

/**
 * The tray's X: a [TrayMetrics.CloseSize] circle in a faint wash with a drawn cross, a bounded
 * ripple, and a [TrayMetrics.CloseHitSize] touch target around it. It lays out at the circle's size
 * so the circle sits on the card's padding; the target overhangs it.
 */
@Composable
fun TrayCloseButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = CodeTheme.colors.textMain
    Box(
        modifier = modifier
            .size(TrayMetrics.CloseSize)
            .expandedTouchTarget(PaddingValues((TrayMetrics.CloseHitSize - TrayMetrics.CloseSize) / 2), onClick)
            // iOS's 5% white wash: the row fill slot.
            .background(CodeTheme.colors.backgroundRow, CircleShape)
            .pressable(shape = CircleShape, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(TrayMetrics.CloseGlyphSize)) {
            val stroke = TrayMetrics.CloseStroke.toPx()
            drawLine(ink, Offset.Zero, Offset(size.width, size.height), stroke, StrokeCap.Round)
            drawLine(ink, Offset(size.width, 0f), Offset(0f, size.height), stroke, StrokeCap.Round)
        }
    }
}
