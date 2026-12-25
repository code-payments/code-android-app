package com.flipcash.app.withdrawal.v2

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import com.flipcash.app.core.ui.TokenIcon
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
 *
 * The rows read as one card, filled and outlined like the Review's, with a hairline between rows. Each row
 * is still its own lazy item and draws its slice of that card, so 55 rows cost what the rows on screen cost.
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
            contentPadding = PaddingValues(
                horizontal = CodeTheme.dimens.inset,
                vertical = CodeTheme.dimens.grid.x2,
            ),
        ) {
            item(key = "lead") {
                Text(
                    // No spacing between items: a gap would cut the card between its rows.
                    modifier = Modifier.padding(bottom = CodeTheme.dimens.grid.x3),
                    text = stringResource(WithdrawalR.string.withdrawV2_breakdown_lead),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textSecondary,
                )
            }
            itemsIndexed(rows, key = { _, row -> row.source }) { index, row ->
                BreakdownRowItem(row, currencyCode, first = index == 0, last = index == rows.lastIndex)
            }
            // C5: the scaffold passes the app bar's height down and nothing for the navigation bar, so
            // the last row, and the card's closing edge with it, stops under it. Padding by the insets,
            // not by their size, skips what an ancestor already consumed, so it is applied once.
            item(key = "bottom-inset") { Spacer(Modifier.windowInsetsPadding(bottomInsets)) }
        }
    }
}

@Composable
private fun BreakdownRowItem(row: BreakdownRow, currencyCode: CurrencyCode, first: Boolean, last: Boolean) {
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
            .testTag(BREAKDOWN_ROW_TAG)
            .semantics(mergeDescendants = true) {}
            .fillMaxWidth()
            .cardSlice(
                first = first,
                last = last,
                fill = CodeTheme.colors.backgroundRow,
                outline = CodeTheme.colors.border,
                separator = CodeTheme.colors.rowSeparator,
                shape = CodeTheme.shapes.medium,
                stroke = CodeTheme.dimens.border,
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = CodeTheme.dimens.inset, vertical = CodeTheme.dimens.grid.x1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Decorative: no description, so the row still reads as its name then its amount.
        TokenIcon(
            image = row.image,
            modifier = Modifier.testTag(BREAKDOWN_ICON_TAG).size(BREAKDOWN_ICON_SIZE),
        )
        Spacer(Modifier.width(BREAKDOWN_ICON_GAP))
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

/** Every breakdown row carries it: the first is the card's top edge and the last its bottom edge. */
internal const val BREAKDOWN_ROW_TAG = "withdraw-breakdown-row"

/** The round currency icon before each row's name (3.7). */
internal const val BREAKDOWN_ICON_TAG = "withdraw-breakdown-row-icon"
private val BREAKDOWN_ICON_SIZE = 30.dp
private val BREAKDOWN_ICON_GAP = 12.dp

/**
 * Draws this row's part of one rounded, outlined card. The card is drawn as a whole rounded rectangle that
 * runs past the row on each side where another row follows, and is clipped to the row: the [first] row keeps
 * the top corners, the [last] the bottom ones, and a row between them only the two sides. A row that is not
 * the last closes with a [separator] hairline, drawn once so two translucent lines never stack at a seam.
 */
private fun Modifier.cardSlice(
    first: Boolean,
    last: Boolean,
    fill: Color,
    outline: Color,
    separator: Color,
    shape: CornerBasedShape,
    stroke: Dp,
): Modifier = drawBehind {
    val line = stroke.toPx()
    val radius = shape.topStart.toPx(size, this)
    // Far enough past the clip that the corners and the edge beyond them stay out of the row.
    val overrun = radius + line
    val top = if (first) 0f else -overrun
    val bottom = size.height + if (last) 0f else overrun
    clipRect {
        drawRoundRect(
            color = fill,
            topLeft = Offset(0f, top),
            size = Size(size.width, bottom - top),
            cornerRadius = CornerRadius(radius),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(line / 2, top + line / 2),
            size = Size(size.width - line, bottom - top - line),
            cornerRadius = CornerRadius((radius - line / 2).coerceAtLeast(0f)),
            style = Stroke(width = line),
        )
        if (!last) {
            drawLine(
                color = separator,
                start = Offset(line, size.height - line / 2),
                end = Offset(size.width - line, size.height - line / 2),
                strokeWidth = line,
            )
        }
    }
}
