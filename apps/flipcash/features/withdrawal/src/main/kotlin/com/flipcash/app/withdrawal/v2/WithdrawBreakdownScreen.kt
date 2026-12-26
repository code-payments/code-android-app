package com.flipcash.app.withdrawal.v2

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.ui.DollarsIcon
import com.flipcash.app.core.ui.TokenIcon
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.features.withdrawal.R as WithdrawalR
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.utils.ConstraintMode
import com.getcode.ui.utils.constrain

/**
 * 3.7, "Withdrawal Amount": the total at the top, then what the withdrawal uses of each balance, Dollars
 * first and then from the smallest balance to the largest, fee included. Only the last row can be partial;
 * it shows "$1.10 of $4.50" small under its name and the amount used on the right. Stateless; every row is
 * in a lazy list so a long wallet scrolls to its last row.
 *
 * [totalMicros] is the figure the flow already holds for the withdrawal's amount, the one the Review shows;
 * the screen adds nothing up. The rows are plain: no card, no outline, no hairline between them.
 */
@Composable
internal fun WithdrawBreakdownContent(
    rows: List<BreakdownRow>,
    totalMicros: Long,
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
            contentPadding = PaddingValues(vertical = CodeTheme.dimens.grid.x2),
        ) {
            item(key = "total") {
                BreakdownTotal(WithdrawReviewCopy.money(totalMicros, currencyCode))
            }
            item(key = "lead") {
                Text(
                    modifier = Modifier
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .padding(top = CodeTheme.dimens.grid.x3, bottom = CodeTheme.dimens.grid.x5)
                        .testTag(BREAKDOWN_LEAD_TAG),
                    text = stringResource(WithdrawalR.string.withdrawV2_breakdown_lead),
                    style = CodeTheme.typography.textBody,
                    color = CodeTheme.colors.textSecondary,
                )
            }
            items(rows, key = { it.source }) { row ->
                BreakdownRowItem(row, currencyCode)
            }
            // C5: the scaffold passes the app bar's height down and nothing for the navigation bar, so
            // the last row stops under it. Padding by the insets, not by their size, skips what an
            // ancestor already consumed, so it is applied once.
            item(key = "bottom-inset") { Spacer(Modifier.windowInsetsPadding(bottomInsets)) }
        }
    }
}

/** One line at the display size, shrunk to half of it before a long amount would wrap (as the receipt's does). */
@Composable
private fun BreakdownTotal(text: String) {
    val style = CodeTheme.typography.displayExtraLarge
    var size by remember(text, style) { mutableStateOf(style.fontSize) }
    Text(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CodeTheme.dimens.inset)
            .testTag(BREAKDOWN_TOTAL_TAG)
            .constrain(
                mode = ConstraintMode.AutoSize(minimum = style.copy(fontSize = style.fontSize * 0.5f)),
                text = text,
                style = style,
            ) { size = it },
        text = text,
        maxLines = 1,
        softWrap = false,
        style = style.copy(fontSize = size),
        color = CodeTheme.colors.textMain,
    )
}

@Composable
private fun BreakdownRowItem(row: BreakdownRow, currencyCode: CurrencyCode) {
    Row(
        modifier = Modifier
            .testTag(BREAKDOWN_ROW_TAG)
            .semantics(mergeDescendants = true) {}
            .fillMaxWidth()
            .heightIn(min = BREAKDOWN_ROW_MIN_HEIGHT)
            .padding(horizontal = CodeTheme.dimens.inset, vertical = CodeTheme.dimens.grid.x1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Decorative: no description, so the row still reads as its name then its amount.
        val iconModifier = Modifier.testTag(BREAKDOWN_ICON_TAG).size(BREAKDOWN_ICON_SIZE)
        if (row.source == WithdrawalFunding.DOLLARS_ID) {
            DollarsIcon(image = row.image, modifier = iconModifier)
        } else {
            TokenIcon(image = row.image, modifier = iconModifier)
        }
        Spacer(Modifier.width(BREAKDOWN_ICON_GAP))
        Column(modifier = Modifier.weight(1f).padding(end = CodeTheme.dimens.grid.x2)) {
            Text(
                modifier = Modifier.testTag(BREAKDOWN_NAME_TAG),
                text = row.name,
                // A long name wraps to a second line and then gives way; the amount beside it never does.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = CodeTheme.typography.textMessage,
                color = CodeTheme.colors.textMain,
            )
            if (row.partial) {
                Text(
                    modifier = Modifier.testTag(BREAKDOWN_SUBLINE_TAG),
                    text = stringResource(
                        WithdrawalR.string.withdrawV2_breakdown_partial,
                        WithdrawReviewCopy.money(row.usedMicros, currencyCode),
                        WithdrawReviewCopy.money(row.balanceMicros, currencyCode),
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        }
        Text(
            modifier = Modifier.testTag(BREAKDOWN_AMOUNT_TAG),
            text = WithdrawReviewCopy.money(row.usedMicros, currencyCode),
            softWrap = false,
            style = CodeTheme.typography.textBody,
            color = CodeTheme.colors.textMain,
        )
    }
}

/** Every breakdown row carries it. */
internal const val BREAKDOWN_ROW_TAG = "withdraw-breakdown-row"

/** The round currency icon before each row's name (3.7). */
internal const val BREAKDOWN_ICON_TAG = "withdraw-breakdown-row-icon"
private val BREAKDOWN_ICON_SIZE = 30.dp
private val BREAKDOWN_ICON_GAP = 12.dp
private val BREAKDOWN_ROW_MIN_HEIGHT = 62.dp

internal const val BREAKDOWN_TOTAL_TAG = "withdraw-breakdown-total"
internal const val BREAKDOWN_LEAD_TAG = "withdraw-breakdown-lead"
internal const val BREAKDOWN_NAME_TAG = "withdraw-breakdown-name"
internal const val BREAKDOWN_AMOUNT_TAG = "withdraw-breakdown-amount"
internal const val BREAKDOWN_SUBLINE_TAG = "withdraw-breakdown-subline"
