package com.flipcash.app.core.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.ic_checked
import com.flipcash.core.resources.ic_checked_light
import com.flipcash.core.resources.ic_unchecked
import com.getcode.theme.CodeTheme
import org.jetbrains.compose.resources.painterResource

/**
 * The round mark beside a pickable row: a disc with a check when [selected], an empty ring
 * otherwise, in the main text colour (a white disc in dark, a black one in light, as iOS's
 * `RadioButton` draws it).
 *
 * The mark is a picture only: the row it sits in owns the selection semantics (`selectable` with
 * `Role.RadioButton`), so [contentDescription] stays null unless the mark stands alone.
 */
@Composable
fun SelectionMark(
    selected: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    if (selected) {
        Image(
            painter = painterResource(if (CodeTheme.colors.isDark) Res.drawable.ic_checked else Res.drawable.ic_checked_light),
            contentDescription = contentDescription,
            modifier = modifier,
        )
    } else {
        Image(
            painter = painterResource(Res.drawable.ic_unchecked),
            contentDescription = contentDescription,
            modifier = modifier,
            colorFilter = ColorFilter.tint(CodeTheme.colors.textMain),
        )
    }
}
