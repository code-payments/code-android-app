package com.getcode.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.icons.CentralIcon
import org.jetbrains.compose.resources.painterResource

/**
 * Draws a Central [icon] in a [size] square, tinted [tint]. It is decorative unless given a
 * [contentDescription]; an icon-only control names itself, not its glyph.
 */
@Composable
fun FlipcashIcon(
    icon: CentralIcon,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    size: Dp = FlipcashIconDefaults.Size,
    tint: Color = LocalContentColor.current,
) {
    Image(
        painter = painterResource(icon.res),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        colorFilter = if (tint.isSpecified) ColorFilter.tint(tint) else null,
    )
}

/** The sizes Central icons are drawn at, from the shared tokens' `Image.iconSize` set. */
object FlipcashIconDefaults {
    /** The glyph's own size, and the default. */
    val Size: Dp = 24.dp

    /** Every size the tokens allow: 16, 18, 20, 22, 24 and 28. */
    val Sizes: List<Dp> = listOf(16.dp, 18.dp, 20.dp, 22.dp, 24.dp, 28.dp)
}

@Preview
@Composable
private fun FlipcashIconPreview() {
    DesignSystem {
        Row(
            modifier = Modifier
                .background(CodeTheme.colors.backgroundMain)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlipcashIconDefaults.Sizes.forEach { size ->
                FlipcashIcon(CentralIcon.shareOs, size = size)
            }
        }
    }
}
