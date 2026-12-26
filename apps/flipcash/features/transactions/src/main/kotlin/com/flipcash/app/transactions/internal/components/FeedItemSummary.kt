package com.flipcash.app.transactions.internal.components

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.ui.ActivityAmount
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.flipcash.shared.transactionhistory.moneyActivitySubtitle
import com.flipcash.shared.transactionhistory.withdrawalSubtitleLead
import com.flipcash.shared.transactionhistory.withdrawalTitle
import com.getcode.theme.CodeTheme
import com.getcode.ui.core.addIf
import com.getcode.ui.core.noRippleClickable
import com.getcode.util.format
import com.getcode.util.formatLocalized
import kotlin.time.Instant


@Composable
internal fun FeedItemSummary(
    message: ActivityFeedMessage,
    canViewDetails: Boolean,
    modifier: Modifier = Modifier,
    onViewDetails: () -> Unit,
    onCancel: () -> Unit,
    /** The withdrawal this entry is, read as Money reads it; null for every other entry. */
    withdrawal: TransactionListItem? = null,
    onOpenWithdrawal: () -> Unit = {},
) {
    // A withdrawal opens its Details whether or not the details flag is on; everything else keeps
    // the flag-gated expansion, or the cancel prompt without it.
    val isWithdrawal = withdrawal != null
    val time = message.timestamp.formatRelativeToToday()
    // The server's "Withdrew" names the debit, written before the swap settled or failed.
    val title = withdrawal?.let { withdrawalTitle(it) } ?: message.text
    val subtitle = withdrawal?.let { moneyActivitySubtitle(withdrawalSubtitleLead(it), time) } ?: time
    Row(
        modifier = modifier
            .addIf(isWithdrawal) {
                Modifier.noRippleClickable(onClick = onOpenWithdrawal)
            }
            .addIf(!isWithdrawal && canViewDetails) {
                Modifier.noRippleClickable(
                    enabled = message.isTransaction,
                    onClick = onViewDetails
                )
            }
            .addIf(!isWithdrawal && !canViewDetails) {
                Modifier.clickable(
                    enabled = message.canCancel,
                    onClick = onCancel
                )
            }
            .padding(
                horizontal = CodeTheme.dimens.inset,
                vertical = CodeTheme.dimens.inset,
            ),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = title,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain
            )
            Text(
                text = subtitle,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary
            )
        }

        message.amount?.let { amount ->
            ActivityAmount(amount = amount)
        }
    }
}

@Composable
private fun Instant.formatRelativeToToday(): String {
    val context = LocalContext.current
    val is24Hour = DateFormat.is24HourFormat(context)
    if (DateUtils.isToday(toEpochMilliseconds())) {
        return formatLocalized("hh:mm a", is24Hour = is24Hour, if24Hour = "hh:mm")
    }
    return format("MMMM dd, yyyy")
}