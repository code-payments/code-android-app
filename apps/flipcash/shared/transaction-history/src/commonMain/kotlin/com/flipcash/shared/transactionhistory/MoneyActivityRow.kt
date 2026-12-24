package com.flipcash.shared.transactionhistory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.flipcash.core.resources.Res as CoreRes
import com.flipcash.core.resources.label_chatReceipt_yesterday
import com.flipcash.core.resources.label_chatSeparator_today
import com.flipcash.core.resources.title_moneyNoActivity
import com.flipcash.core.resources.title_moneyRecentActivity
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.transactionhistory.generated.resources.Res as TxRes
import com.flipcash.shared.transactionhistory.generated.resources.label_activity_justNow
import com.flipcash.shared.transactionhistory.generated.resources.label_activity_processing
import com.flipcash.shared.transactionhistory.generated.resources.label_activity_withdrawalDestination
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_withdrawal
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_withdrawalFailed
import com.getcode.theme.CodeTheme
import com.getcode.ui.core.addIf
import com.getcode.util.formatLocalized
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The Money tab's Recent Activity (node 13729:744): a plain-text header under the Money title,
 * then a [MoneyActivityRow] per entry, then [seeMore] under the last row.
 *
 * One block rather than a list item per row, so the tab can stretch it over the height left under
 * its buttons: given a minimum height it fills it, and with more rows than that it grows past it.
 * The preview is bounded upstream, so the rows are never many.
 *
 * @param showEmpty Whether no rows means no activity. False while the feed is still a cache that
 *   has not heard from the server, so an established account is not told it has none.
 * @param seeMore The button under the last row that opens the full history. Drawn only once there
 *   are rows: the empty state has nothing to see more of. A slot because the button is Android-only.
 * @param onItemClick Opens one entry's details; null leaves the rows inert.
 * @param processing A withdrawal in flight, drawn above the entries.
 */
@Composable
fun MoneyActivitySection(
    transactions: List<TransactionListItem>,
    showEmpty: Boolean,
    modifier: Modifier = Modifier,
    onItemClick: ((TransactionListItem) -> Unit)? = null,
    seeMore: (@Composable () -> Unit)? = null,
    processing: ProcessingWithdrawal? = null,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        RecentActivityHeader(
            title = CoreRes.string.title_moneyRecentActivity,
            modifier = Modifier.padding(top = CodeTheme.dimens.grid.x4, bottom = CodeTheme.dimens.grid.x1),
            showChevron = false,
        )
        processing?.let { ProcessingWithdrawalRow(it) }
        if (transactions.isEmpty()) {
            if (showEmpty && processing == null) {
                // Centred in whatever height the section was given below its header; at its own
                // height when there is none to spare.
                Spacer(Modifier.weight(1f))
                MoneyActivityEmpty()
                Spacer(Modifier.weight(1f))
            }
        } else {
            transactions.forEach { item ->
                key(item.id) {
                    MoneyActivityRow(
                        item = item,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onItemClick?.let { click -> { click(item) } },
                    )
                }
            }
            seeMore?.invoke()
        }
    }
}

/**
 * No activity yet, in one line as on iOS. The full history keeps its own two lines ("No Activity"
 * and what will appear there), in the same type as this.
 */
@Composable
private fun MoneyActivityEmpty() {
    Text(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = CodeTheme.dimens.grid.x4),
        text = stringResource(CoreRes.string.title_moneyNoActivity),
        style = CodeTheme.typography.textLarge,
        color = CodeTheme.colors.textMain,
        textAlign = TextAlign.Center,
    )
}

/** Which day an activity entry happened on, relative to the viewer's today. */
sealed interface ActivityDay {
    data object Today : ActivityDay
    data object Yesterday : ActivityDay
    data class OnDate(val date: LocalDate) : ActivityDay
}

/**
 * The day [timestamp] fell on as seen in [timeZone], relative to [now]. A timestamp ahead of [now]
 * (a server clock running fast) still reads as today.
 */
fun activityDay(timestamp: Instant, now: Instant, timeZone: TimeZone): ActivityDay {
    val today = now.toLocalDateTime(timeZone).date
    val day = timestamp.toLocalDateTime(timeZone).date
    return when (today.toEpochDays() - day.toEpochDays()) {
        in Long.MIN_VALUE..0L -> ActivityDay.Today
        1L -> ActivityDay.Yesterday
        else -> ActivityDay.OnDate(day)
    }
}

/**
 * The line under a Money activity row's title: who and when, "Ella · Today" (node 13729:744). With
 * no name it is the day alone, never a dangling separator.
 */
fun moneyActivitySubtitle(counterpartyName: String?, day: String): String =
    counterpartyName?.takeIf { it.isNotBlank() }?.let { "$it · $day" } ?: day

/**
 * One row of the Money tab's Recent Activity (node 13729:744): the group's name when the entry
 * happened in a group the app can name, who and when underneath, and the signed amount.
 *
 * An entry without a group name keeps today's title and avatar, and its line underneath is the day
 * alone, since that title already names the counterparty.
 *
 * @param now The moment "Today" is measured from. A parameter so previews and tests can fix it.
 * @param onClick Opens the entry's details. Null leaves the row inert.
 */
@Composable
fun MoneyActivityRow(
    item: TransactionListItem,
    modifier: Modifier = Modifier,
    now: Instant = Clock.System.now(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
    onClick: (() -> Unit)? = null,
) {
    val groupName = item.chatName
    val day = activityDay(item.timestamp, now, timeZone).label(item.timestamp, now, timeZone)

    // A withdrawal's own settlement speaks for the row: the server's text for it was written when
    // the debit landed, before the swap behind it had settled or failed.
    // The server's own text ("Withdrew") names the debit, not the withdrawal: the row reads
    // "Withdrawal" over where it went, or "Processing" while it is on its way.
    val title = withdrawalTitle(item) ?: groupName ?: item.title
    val namesDestination = item.namesWithdrawalDestination
    // "Just now" for the first minute after it was sent, then once, when that minute ends, the day.
    val justNowEnd = item.timestamp + JustNowDuration
    var justNowOver by remember(justNowEnd) { mutableStateOf(false) }
    val justNow = namesDestination && !justNowOver && now < justNowEnd
    if (justNow) {
        LaunchedEffect(justNowEnd) {
            delay(justNowEnd - now)
            justNowOver = true
        }
    }
    val withdrawalLead = withdrawalSubtitleLead(item)
    val subtitle = when {
        withdrawalLead != null ->
            moneyActivitySubtitle(
                withdrawalLead,
                if (justNow) stringResource(TxRes.string.label_activity_justNow) else day,
            )
        else -> moneyActivitySubtitle(
            counterpartyName = item.counterpartyName.takeIf { groupName != null },
            day = day,
        )
    }

    MoneyActivityRowLayout(
        title = title,
        subtitle = subtitle,
        modifier = modifier
            .fillMaxWidth()
            .addIf(onClick != null) { Modifier.clickable(onClick = onClick!!) },
        avatar = { MoneyActivityAvatar(item = item, groupName = groupName) },
        amount = { ActivityRowAmount(item) },
    )
}

/**
 * Whether a withdrawal's row names where the money went: only a settled-or-unreadable entry that
 * leaves as USDC does. A failed one, a pending one, or one that left as another currency does not.
 */
internal val TransactionListItem.namesWithdrawalDestination: Boolean
    get() = leavesAsUsdc &&
        (settlement == WithdrawalSettlement.Completed || settlement == WithdrawalSettlement.Unknown)

/**
 * A withdrawal's title, read from its swap's end; null for any other entry, which keeps its own.
 * The server's text ("Withdrew") names the debit, written before the swap had settled or failed,
 * so every surface that lists a withdrawal uses this rather than [TransactionListItem.title].
 */
@Composable
internal fun withdrawalTitle(item: TransactionListItem): String? = when (item.settlement) {
    null -> null
    WithdrawalSettlement.Failed -> stringResource(TxRes.string.title_activity_withdrawalFailed)
    else -> stringResource(TxRes.string.title_activity_withdrawal)
}

/**
 * What a withdrawal's subtitle leads with, before the day: "Processing" while it is on its way,
 * "USDC on Solana" once it landed; null for any other entry and for a failed one, which show the
 * day alone.
 */
@Composable
internal fun withdrawalSubtitleLead(item: TransactionListItem): String? = when {
    item.settlement == WithdrawalSettlement.Pending -> stringResource(TxRes.string.label_activity_processing)
    item.namesWithdrawalDestination -> stringResource(TxRes.string.label_activity_withdrawalDestination)
    else -> null
}

/** How long after it was sent a withdrawal's row reads "Just now". */
private val JustNowDuration = 60.seconds

/** The slots every Money activity row lays out alike. */
@Composable
internal fun MoneyActivityRowLayout(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    avatar: @Composable () -> Unit,
    amount: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.padding(vertical = CodeTheme.dimens.grid.x2),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        avatar()

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
        ) {
            Text(
                text = title,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        amount()
    }
}

/**
 * The day as a row reads it: "Today", "Yesterday", then the weekday for the rest of the week and
 * the date after that, the same ladder [formatActivityTimestamp] uses past today.
 */
@Composable
internal fun ActivityDay.label(timestamp: Instant, now: Instant, timeZone: TimeZone): String = when (this) {
    ActivityDay.Today -> stringResource(CoreRes.string.label_chatSeparator_today)
    ActivityDay.Yesterday -> stringResource(CoreRes.string.label_chatReceipt_yesterday)
    is ActivityDay.OnDate -> {
        val today = now.toLocalDateTime(timeZone).date
        when {
            today.toEpochDays() - date.toEpochDays() in 2L..6L -> timestamp.formatLocalized("EEEE")
            date.year == today.year -> timestamp.formatLocalized("MMM d")
            else -> timestamp.formatLocalized("MMM d, yyyy")
        }
    }
}

/**
 * The row's avatar: the group's picture (its initials without one) on a row titled by the group,
 * in the same slot [TransactionAvatarImage] fills; today's avatar on every other row.
 */
@Composable
private fun MoneyActivityAvatar(item: TransactionListItem, groupName: String?) {
    val chatId = item.chatId
    if (groupName == null || chatId == null) {
        TransactionAvatarImage(item.avatar)
        return
    }
    Box(
        modifier = Modifier.requiredSize(CodeTheme.dimens.staticGrid.x10),
        contentAlignment = Alignment.Center,
    ) {
        ContactAvatar(
            image = item.chatPicture,
            displayName = groupName,
            // A group's picture hangs off the chat's profile, not a member's.
            access = BlobAccessContext.ChatProfile(chatId),
            modifier = Modifier
                .requiredSize(CodeTheme.dimens.staticGrid.x8)
                .clip(CircleShape),
        )
    }
}
