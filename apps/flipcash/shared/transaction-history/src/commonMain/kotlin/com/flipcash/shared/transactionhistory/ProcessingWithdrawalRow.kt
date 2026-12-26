package com.flipcash.shared.transactionhistory

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.flipcash.app.core.ui.DollarsIcon
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.shared.transactionhistory.generated.resources.Res as TxRes
import com.flipcash.shared.transactionhistory.generated.resources.label_activity_processing
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_withdrawal
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.CodeTheme
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A withdrawal this device sent whose end isn't known yet. [amount] is null when it can't be read,
 * and [startedAt] is null when the record carries no readable time: the row then says "Processing"
 * alone, never a date it made up.
 */
data class ProcessingWithdrawal(val amount: Fiat?, val startedAt: Instant?, val dollarsImage: String? = null)

/**
 * How far before a local withdrawal's start a pending feed entry may be stamped and still be that
 * withdrawal. The server stamps the entry with its own clock, so a device running fast can start
 * a withdrawal after the time the server gives it. Matches the iOS `MoneyActivityRowContent.isListed`.
 */
internal val ClockSlack = 5.minutes

/**
 * Whether the feed in [transactions] already lists this withdrawal, so the Money tab can leave its
 * placeholder out rather than draw it twice.
 *
 * The local record and the feed entry share no identifier, so this never matches on amount: an
 * unrelated withdrawal of the same amount must not hide the placeholder. A feed row counts only
 * when it is a withdrawal that leaves as USDC and is stamped at or after the start (a pending one
 * gets [ClockSlack] of leeway). The row's own [TransactionListItem.settlement] decides "pending",
 * not the outer entry's state, which reads completed while the swap is still in flight. With no
 * readable start, only a pending withdrawal can be this one, since a settled one may be any older
 * withdrawal. Nothing is ever removed from [transactions]; the caller only drops the placeholder.
 */
internal fun ProcessingWithdrawal.isListedIn(transactions: List<TransactionListItem>): Boolean =
    transactions.any { item ->
        val settlement = item.settlement
        if (settlement == null || !item.leavesAsUsdc) return@any false
        val pending = settlement == WithdrawalSettlement.Pending
        val started = startedAt ?: return@any pending
        val earliest = if (pending) started - ClockSlack else started
        item.timestamp >= earliest
    }

/**
 * What the Money tab draws from the preview [transactions] under a cap of [limit] rows: the
 * local [processing] placeholder, if the feed doesn't list it yet, then [rows] and whether history
 * lies [hasMore] past them.
 *
 * The placeholder takes one of the [limit] slots, as on iOS, so the list never runs past its cap.
 * Whether the feed lists it is read from the rows that would show without it. Feed rows are only
 * ever cut from the end, never merged or dropped.
 */
data class MoneyActivityWindow(
    val processing: ProcessingWithdrawal?,
    val rows: List<TransactionListItem>,
    val hasMore: Boolean,
)

fun moneyActivityWindow(
    transactions: List<TransactionListItem>,
    processing: ProcessingWithdrawal?,
    limit: Int,
): MoneyActivityWindow {
    val shown = processing?.takeUnless { it.isListedIn(transactions.take(limit)) }
    val room = if (shown == null) limit else (limit - 1).coerceAtLeast(0)
    return MoneyActivityWindow(
        processing = shown,
        rows = transactions.take(room),
        hasMore = transactions.size > room,
    )
}

/**
 * The Money tab's row for a withdrawal in flight (4.5): "Withdrawal" / "Processing · Today". Drawn from
 * this device's own record, so it shows before the feed lists anything. Inert, since there is no feed
 * entry to open.
 */
@Composable
internal fun ProcessingWithdrawalRow(
    withdrawal: ProcessingWithdrawal,
    modifier: Modifier = Modifier,
    now: Instant = Clock.System.now(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
) {
    val processing = stringResource(TxRes.string.label_activity_processing)
    val subtitle = withdrawal.startedAt
        ?.let { startedAt -> moneyActivitySubtitle(processing, activityDay(startedAt, now, timeZone).label(startedAt, now, timeZone)) }
        ?: processing

    MoneyActivityRowLayout(
        title = stringResource(TxRes.string.title_activity_withdrawal),
        subtitle = subtitle,
        modifier = modifier.fillMaxWidth().testTag("money_processing_withdrawal"),
        // The cache's Dollars image, else the bundled coin: Token.usdf is a constant with no image, so it can't be the source.
        avatar = {
            Box(Modifier.requiredSize(CodeTheme.dimens.staticGrid.x10), contentAlignment = Alignment.Center) {
                DollarsIcon(image = withdrawal.dollarsImage, modifier = Modifier.requiredSize(CodeTheme.dimens.staticGrid.x8))
            }
        },
        amount = {
            withdrawal.amount?.let {
                Text(
                    text = it.inDisplayCurrency().formatted(extraPrefix = "-"),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                    maxLines = 1,
                )
            }
        },
    )
}
