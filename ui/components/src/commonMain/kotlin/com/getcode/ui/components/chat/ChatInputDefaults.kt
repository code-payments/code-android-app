package com.getcode.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.materials.HazeMaterials
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.remember
import com.getcode.theme.composerRimBottom
import com.getcode.theme.composerRimTop
import com.getcode.theme.composerTint

object ChatInputDefaults {
    /**
     * The field's own fill: a faint lift over glass, white 3% in dark and black 3% in light. A caller
     * drawing its own glass passes transparent.
     */
    val ContainerColor: Color
        @Composable get() = CodeTheme.colors.composerTint

    /**
     * The composer's solid surface, chat v2's replacement for glass: the field, the circle beside it,
     * the reply strip and the jump-to-bottom button. Opaque, so it needs no blur behind it.
     */
    val TonalContainer: Color
        @Composable get() = CodeTheme.colors.surfaceContainerHigh

    /** The draft's type when the caller sets none: 16sp Medium. */
    val DraftStyle: TextStyle
        @Composable get() = CodeTheme.typography.textMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium)

    /** The field's padding around its controls; the attach menu's leading edge sits this far out from "+"'s. */
    val FieldPadding: Dp
        @Composable get() = 8.dp

    /** The leading and send controls' diameter, and the text row's minimum height. */
    val AccessorySize: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x6

    /**
     * The `$` / cancel slot's diameter, and the height of the one-line field beside it: the
     * accessory plus the padding above and below it. The reply strip, the cancel button and the
     * attach menu's anchor all read this one value.
     */
    val OutsideSize: Dp
        @Composable get() = oneLineFieldHeight(FieldPadding, AccessorySize)

    /**
     * The gap between the `$` / cancel slot and the field. The jump-to-bottom button rides twice this
     * above the `$` button, so it is named here rather than repeated.
     */
    val OutsideSpacing: Dp
        @Composable get() = 12.dp

    /**
     * The corner of the thumbnails the composer's header holds. The field's own corner is this plus
     * the header inset, and the photo chips draw with it, so the two curves share a centre.
     */
    val HeaderChipCorner: Dp
        @Composable get() = CodeTheme.dimens.staticGrid.x2

    /**
     * The 1dp rim on a glass surface: strongest at the top edge, nearly gone at the bottom; white in
     * dark, black in light.
     */
    val RimBrush: Brush
        @Composable get() {
            val top = CodeTheme.colors.composerRimTop
            val bottom = CodeTheme.colors.composerRimBottom
            return remember(top, bottom) { Brush.verticalGradient(listOf(top, bottom)) }
        }

    /**
     * The glass behind the floating surfaces that sit over the transcript. Layer [ContainerColor] and
     * [RimBrush] over it.
     */
    @Composable
    fun glassMaterial(): HazeBlurStyle = HazeMaterials.ultraThin(containerColor = CodeTheme.colors.backgroundMain)
}

internal fun oneLineFieldHeight(fieldPad: Dp, accessorySize: Dp): Dp = fieldPad * 2 + accessorySize
