package com.flipcash.app.withdrawal.v2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flipcash.features.withdrawal.R as WithdrawalR
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.ui.theme.CodeScaffold

/**
 * 3.7, "Withdrawal Amount": what the withdrawal uses of each balance, Dollars first and then from the
 * smallest balance to the largest, fee included. Only the last row can be partial and it reads "$1.10 of
 * $4.50". Stateless; every row is in a lazy list so a long wallet scrolls to its last row.
 */
@Composable
internal fun WithdrawBreakdownContent(
    rows: List<BreakdownRow>,
    currencyCode: CurrencyCode,
    onBack: () -> Unit,
    // The system bars the list must clear at its end. A parameter so a host can stand in gesture- and
    // 3-button-sized bars; the app takes the real navigation bar.
    bottomInsets: WindowInsets = WindowInsets.navigationBars,
) {
    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(WithdrawalR.string.withdrawV2_breakdown_title),
                titleAlignment = Alignment.CenterHorizontally,
                onBackIconClicked = onBack,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = CodeTheme.dimens.inset,
                vertical = CodeTheme.dimens.grid.x2,
            ),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
        ) {
            item(key = "lead") {
                Text(
                    modifier = Modifier.padding(bottom = CodeTheme.dimens.grid.x2),
                    text = stringResource(WithdrawalR.string.withdrawV2_breakdown_lead),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textSecondary,
                )
            }
            items(rows, key = { it.source }) { row -> BreakdownRowItem(row, currencyCode) }
            // C5: the scaffold passes the app bar's height down and nothing for the navigation bar, so
            // the last row stops under it. Padding by the insets, not by their size, skips what an
            // ancestor already consumed, so it is applied once.
            item(key = "bottom-inset") { Spacer(Modifier.windowInsetsPadding(bottomInsets)) }
        }
    }
}

@Composable
private fun BreakdownRowItem(row: BreakdownRow, currencyCode: CurrencyCode) {
    val used = WithdrawReviewCopy.money(row.usedMicros, currencyCode)
    val value = if (row.partial) {
        stringResource(
            WithdrawalR.string.withdrawV2_breakdown_partial,
            used,
            WithdrawReviewCopy.money(row.balanceMicros, currencyCode),
        )
    } else {
        used
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.weight(1f).padding(end = CodeTheme.dimens.grid.x2),
            text = row.name,
            // A long name wraps to a second line and then gives way; the amount beside it never does.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textMain,
        )
        Text(
            text = value,
            softWrap = false,
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textMain,
        )
    }
}
