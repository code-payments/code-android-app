package com.flipcash.app.currency.internal.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.flipcash.app.currency.internal.RegionListItem
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.ListRow
import com.getcode.ui.components.ListRowMetrics
import com.getcode.ui.components.SwipeActionRow

/**
 * One region in the picker: its flag in a 28dp circle, its name, and a radio button showing whether
 * it is the current region. A recent region swipes to remove; a region with no rate can't be
 * picked and dims.
 */
@Composable
internal fun ListRowItem(
    item: RegionListItem.RegionCurrencyItem,
    isSelected: Boolean,
    showDivider: Boolean,
    modifier: Modifier = Modifier,
    onRemoved: () -> Unit,
    onClick: () -> Unit
) {
    val rowContent: @Composable (Modifier) -> Unit = { rowModifier ->
        ListRow(
            title = item.currency.name,
            modifier = rowModifier,
            enabled = item.currency.rate > 0,
            showDivider = showDivider,
            selected = isSelected,
            onClick = onClick,
            leading = item.currency.resId?.let { resId ->
                {
                    Image(
                        painter = painterResource(resId),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(ListRowMetrics.flagSize)
                            .clip(CircleShape)
                            .border(ListRowMetrics.flagRingWidth, CodeTheme.colors.rowSeparator, CircleShape),
                    )
                }
            },
        ) {
            // Display only: the row is the radio target, so a tap anywhere on it picks the region.
            RadioButton(
                selected = isSelected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = CodeTheme.colors.textMain,
                    unselectedColor = CodeTheme.colors.textSecondary,
                ),
            )
        }
    }

    if (item.isRecent) {
        SwipeActionRow(
            modifier = modifier,
            onDelete = onRemoved,
            stateKey = item.currency.code,
        ) {
            // Opaque, so the delete action stays hidden behind the row until it slides.
            rowContent(Modifier.background(CodeTheme.colors.backgroundMain))
        }
    } else {
        rowContent(modifier)
    }
}
