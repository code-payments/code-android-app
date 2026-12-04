package com.flipcash.shared.chat.ui

import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_chatReceipt_yesterday
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.getcode.ui.core.drawnMarker
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.rowDivider
import com.getcode.util.formatLocalized
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The metrics every conversation row shares (iOS `RecipientRowMetrics` and the row chrome around
 * it), fixed dp so the chat list lines up with iOS on every window size. A row above the chats,
 * such as Archived, lines up with them through [avatarSize] and [avatarGap].
 */
object ChatListRowMetrics {
    /** The avatar's diameter. */
    val avatarSize = 52.dp
    /** The space between the avatar and the text. */
    val avatarGap = 12.dp
    /** Screen-edge inset on both sides. */
    val horizontalPadding = 20.dp
    /** Space above and below the row's content. */
    val verticalPadding = 14.dp
    /** Space between the title line and the subtitle. */
    val subtitleGap = 3.dp
    /** The least space between the title and the trailing time. */
    val trailingGap = 12.dp
    /** Space between the time and the unread dot. */
    val accessoryGap = 6.dp
    /** The unread dot's diameter. */
    val unreadDotSize = 9.dp
}

/**
 * A conversation row: [avatar], a title line ([title], which also carries the trailing time), a
 * [subtitle] of up to two lines under it, and an optional [endAction] centred at the trailing
 * edge. The hairline divider starts where the title does, past the avatar; [dividerIndent] moves it
 * further in while something (select mode's circle) pushes the content right, and is read in the
 * draw phase only.
 */
@Composable
fun ChatListRow(
    avatar: @Composable () -> Unit,
    title: @Composable RowScope.() -> Unit,
    subtitle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
    dividerIndent: () -> Dp = { 0.dp },
    endAction: @Composable () -> Unit = {},
    /** A long press, for the chat list's select mode. Null leaves the row a plain click target. */
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val dividerColor = CodeTheme.colors.rowSeparator
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(CodeTheme.colors.backgroundMain)
            .rowDivider(
                color = dividerColor,
                endInset = ChatListRowMetrics.horizontalPadding,
                show = showDivider,
            ) {
                ChatListRowMetrics.horizontalPadding +
                    ChatListRowMetrics.avatarSize +
                    ChatListRowMetrics.avatarGap +
                    dividerIndent()
            }
            .testTag("send_contact_row")
            .drawnMarker("chat_list_row")
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onLongClick = onLongClick, onClick = onClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            )
            .padding(
                horizontal = ChatListRowMetrics.horizontalPadding,
                vertical = ChatListRowMetrics.verticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatListRowMetrics.avatarGap),
    ) {
        avatar()

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(ChatListRowMetrics.subtitleGap),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ChatListRowMetrics.trailingGap),
            ) {
                title()
            }

            subtitle()
        }

        endAction()
    }
}

/** The unread marker beside a chat's time: a 9dp dot in the unread colour. */
@Composable
fun UnreadDot(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(ChatListRowMetrics.unreadDotSize)
            .background(color = CodeTheme.colors.unreadIndicator, shape = CircleShape),
    )
}

/** Which form a chat's last activity takes in the list, by how many days ago it was. */
internal enum class LastActivityForm { Time, Yesterday, Weekday, MonthDay }

/**
 * The time today, "Yesterday", a short weekday within the past week, and a short month and day
 * before that, never with a year (iOS `formattedChatListTime`). [daysAgo] counts calendar days.
 */
internal fun lastActivityForm(daysAgo: Long): LastActivityForm = when (daysAgo) {
    0L -> LastActivityForm.Time
    1L -> LastActivityForm.Yesterday
    in 2L..6L -> LastActivityForm.Weekday
    else -> LastActivityForm.MonthDay
}

/** A chat's last activity for the chat list, formatted per [lastActivityForm] in the device's zone. */
@Composable
fun formatLastActivity(instant: Instant): String {
    val is24Hour = is24HourClock()
    val tz = TimeZone.currentSystemDefault()
    val todayDate = Clock.System.now().toLocalDateTime(tz).date
    val messageDate = instant.toLocalDateTime(tz).date

    return when (lastActivityForm(todayDate.toEpochDays() - messageDate.toEpochDays())) {
        LastActivityForm.Time -> instant.formatLocalized(
            "h:mm a",
            is24Hour = is24Hour,
            if24Hour = "H:mm",
        )
        LastActivityForm.Yesterday -> stringResource(Res.string.label_chatReceipt_yesterday)
        LastActivityForm.Weekday -> instant.formatLocalized("EEE")
        LastActivityForm.MonthDay -> instant.formatLocalized("MMM d")
    }
}
