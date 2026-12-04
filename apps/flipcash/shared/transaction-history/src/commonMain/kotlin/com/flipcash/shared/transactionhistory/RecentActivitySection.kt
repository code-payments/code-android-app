package com.flipcash.shared.transactionhistory

import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.painterResource
import com.flipcash.core.resources.Res
import com.getcode.util.resources.ic_chevron_right
import com.getcode.util.resources.Res as UiRes
import com.flipcash.core.resources.title_recentActivity
import org.jetbrains.compose.resources.StringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.getcode.theme.CodeTheme

/**
 * The "Recent" activity section — a tappable header (label + trailing chevron) followed by the list of
 * [ActivityFeedRow]s — shared by the wallet screen and the token-info screen so both stay consistent
 * (chevron sits right after the label, same row spacing and item rendering).
 *
 * It's a [LazyListScope] extension so callers drop it straight into their own `LazyColumn`. Screen-specific
 * chrome (title text/style, click target, and horizontal insets) is supplied by the caller; the internal
 * layout of the header and rows is owned here.
 *
 * @param modifier caller-owned modifier for the header row (padding + `clickable`); full-width is applied
 *   internally.
 * @param itemPadding padding applied to each activity row (e.g. the screen's horizontal inset).
 * @param onItemClick opens one entry's details; null leaves the rows inert.
 */
fun LazyListScope.recentActivitySection(
    transactions: List<TransactionListItem>,
    modifier: Modifier = Modifier,
    itemPadding: PaddingValues = PaddingValues(),
    onItemClick: ((TransactionListItem) -> Unit)? = null,
) {
    item(key = "recent_activity_header", contentType = "recent_activity_header") {
        RecentActivityHeader(title = Res.string.title_recentActivity, modifier = modifier)
    }
    items(transactions, key = { it.id }, contentType = { "recent_activity_row" }) { item ->
        ActivityFeedRow(
            item = item,
            modifier = Modifier
                .fillMaxWidth()
                .padding(itemPadding),
            onClick = onItemClick?.let { click -> { click(item) } },
        )
    }
}

@Composable
internal fun RecentActivityHeader(
    title: StringResource,
    modifier: Modifier,
    showChevron: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(modifier),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            // Without the chevron the header is a plain label, not a control: a heading to a screen reader.
            modifier = if (showChevron) Modifier else Modifier.semantics { heading() },
            text = stringResource(title),
            style = CodeTheme.typography.screenTitle,
            color = CodeTheme.colors.textMain,
        )
        if (showChevron) {
            Icon(
                modifier = Modifier.size(CodeTheme.dimens.staticGrid.x3),
                painter = painterResource(UiRes.drawable.ic_chevron_right),
                contentDescription = null,
                tint = CodeTheme.colors.textSecondary,
            )
        }
    }
}
