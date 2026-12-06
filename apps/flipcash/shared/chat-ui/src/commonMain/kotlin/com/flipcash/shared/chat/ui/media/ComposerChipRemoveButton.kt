package com.flipcash.shared.chat.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.FlipcashIcon
import com.getcode.util.resources.icons.CentralIcon

/**
 * The remove button on a staged composer chip's top-end corner: a Central ✕ disc in the main text colour, named
 * [label], which calls [onClick].
 */
@Composable
fun ComposerChipRemoveButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(GlyphSize + Inset * 2)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        // The glyph's ✕ is a hole in its disc, which vanishes over a light photo. A disc of the
        // chat's ground under the glyph's middle half draws the ✕ instead.
        Box(
            Modifier
                .size(GlyphSize / 2)
                .background(CodeTheme.colors.backgroundMain, CircleShape),
        )
        // The main text colour, as on iOS: white in dark, black in light, where the link card is pale.
        FlipcashIcon(
            icon = CentralIcon.circleXFilled,
            contentDescription = label,
            size = GlyphSize,
            tint = CodeTheme.colors.textMain,
        )
    }
}

private val GlyphSize = 22.dp
private val Inset = 3.dp

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_ComposerChipRemoveButton() {
    // Photo stand-ins: the backing disc keeps the ✕ readable over a light one.
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(16.dp)) {
        listOf(Color.LightGray, Color.DarkGray).forEach { photo ->
            Box(Modifier.size(64.dp).background(photo), contentAlignment = Alignment.TopEnd) {
                ComposerChipRemoveButton(label = "Remove", onClick = {})
            }
        }
    }
}
