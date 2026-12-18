package com.flipcash.shared.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.FlipcashIcon
import com.getcode.util.resources.icons.CentralIcon
import kotlin.math.roundToInt

/** The composer's attachment and money menus open from opposite ends of the field. */
object ChatMenuDefaults {
    val Corner = 16.dp
    val Elevation = 3.dp

    // Keep the opacity transition even when the system animator duration scale is zero.
    object FadeDuration : MotionDurationScale {
        override val scaleFactor = 1f
    }

    fun constraints(availableWidth: Float, margin: Int, bottom: Float, top: Int) = Constraints(
        maxWidth = (availableWidth.roundToInt() - margin).coerceAtLeast(0),
        maxHeight = (bottom.roundToInt() - top).coerceAtLeast(0),
    )

    fun glyphAlpha(progress: Float) = (1f - progress / 0.5f).coerceIn(0f, 1f)

    fun rowsAlpha(progress: Float): Float {
        val fadeStart = 0.6f
        return ((progress - fadeStart) / (1f - fadeStart)).coerceIn(0f, 1f)
    }
}

/** Follow the moving clip at draw time, after the button glyph has faded out. */
@Composable
fun Modifier.chatMenuBorder(
    radius: Density.() -> Float = { ChatMenuDefaults.Corner.toPx() },
    alpha: () -> Float = { 1f },
): Modifier {
    if (!CodeTheme.colors.isDark) return this
    val color = CodeTheme.colors.rowSeparator
    val width = CodeTheme.dimens.border
    return drawBehind {
        val opacity = alpha()
        if (opacity <= 0f) return@drawBehind
        val stroke = width.toPx()
        inset(stroke / 2f) {
            drawRoundRect(
                color = color,
                cornerRadius = CornerRadius((radius() - stroke / 2f).coerceAtLeast(0f)),
                style = Stroke(stroke),
                alpha = opacity,
            )
        }
    }
}

@Composable
fun ChatMenuColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.width(240.dp)
            .verticalScroll(rememberScrollState())
            .padding(10.dp)
    ) { content() }
}

@Composable
fun ChatMenuRow(
    label: String,
    icon: CentralIcon,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = null,
                indication = ripple(),
                onClick = onClick,
            )
            .padding(start = 14.dp, end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).background(CodeTheme.colors.fillControl, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            FlipcashIcon(icon, size = 20.dp, tint = CodeTheme.colors.textMain)
        }
        Spacer(Modifier.width(14.dp))
        val style = CodeTheme.typography.textMenu
        BasicText(
            text = label,
            style = style.copy(color = CodeTheme.colors.textMain),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = style.fontSize * 0.8f, maxFontSize = style.fontSize),
        )
    }
}
