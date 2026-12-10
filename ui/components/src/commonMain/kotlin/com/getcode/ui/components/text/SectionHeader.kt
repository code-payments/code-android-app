package com.getcode.ui.components.text

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.getcode.theme.CodeTheme

/**
 * A small secondary title over a list the caller pads itself. A group of `ListRow`s takes
 * `ListSectionTitle` instead, which carries the rows' margin and spacing.
 */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = CodeTheme.typography.textSmall,
        color = CodeTheme.colors.textSecondary,
        modifier = modifier
            .fillMaxWidth()
            // A heading, so a screen reader can jump between sections.
            .semantics { heading() }
            .padding(
                top = CodeTheme.dimens.grid.x4,
                bottom = CodeTheme.dimens.grid.x1,
            )
    )
}