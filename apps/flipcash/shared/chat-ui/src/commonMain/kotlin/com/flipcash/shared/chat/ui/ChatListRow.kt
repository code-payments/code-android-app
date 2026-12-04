package com.flipcash.shared.chat.ui

import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_chatReceipt_yesterday
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.getcode.ui.core.drawnMarker
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.Badge
import com.getcode.util.formatLocalized
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

@Composable
fun ChatListRow(
    avatar: @Composable () -> Unit,
    title: @Composable RowScope.() -> Unit,
    subtitle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
    endAction: @Composable () -> Unit = {},
    /** A long press, for the chat list's select mode. Null leaves the row a plain click target. */
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(CodeTheme.colors.backgroundMain)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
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
                    horizontal = CodeTheme.dimens.staticGrid.x4,
                    vertical = CodeTheme.dimens.staticGrid.x3,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x2),
        ) {
            avatar()

            // 2dp between title and subtitle, as iOS's RecipientRow stacks them.
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
                ) {
                    title()
                }

                subtitle()
            }

            endAction()
        }
        if (showDivider) {
            HorizontalDivider(
                color = CodeTheme.colors.rowSeparator,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .padding(
                        start = CodeTheme.dimens.staticGrid.x4 +
                            CodeTheme.dimens.staticGrid.x9 +
                            CodeTheme.dimens.staticGrid.x2,
                        end = CodeTheme.dimens.staticGrid.x4,
                    ),
            )
        }
    }
}

/**
 * The chat's unread count in a pill beside the timestamp (node 10329:8245): dark text on the
 * indicator colour, 18dp tall at the default font scale, a circle for one digit and widening for
 * more. A null [count] is unread by a number that can't be known, and draws a plain dot rather
 * than a guess.
 */
@Composable
fun UnreadBadge(count: Int?, modifier: Modifier = Modifier) {
    if (count == null) {
        Box(
            modifier = modifier
                .size(CodeTheme.dimens.grid.x2)
                .background(color = CodeTheme.colors.unreadIndicator, shape = CircleShape),
        )
        return
    }
    Badge(
        modifier = modifier,
        count = count,
        color = CodeTheme.colors.unreadIndicator,
        contentColor = CodeTheme.colors.backgroundMain,
        // Literal 4dp: `staticGrid.x1` is 5dp, and `grid.x1` scales with window width. Padded, not
        // fixed: a single line draws at the face's own height (~14dp for Roboto 12sp), and 2dp
        // above and below makes the design's 18. It grows with the font scale instead of clipping.
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        textStyle = CodeTheme.typography.textHeading.copy(letterSpacing = (-0.06).em),
    )
}

@Composable
fun formatLastActivity(instant: Instant): String {
    val is24Hour = is24HourClock()
    val tz = TimeZone.currentSystemDefault()
    val todayDate = Clock.System.now().toLocalDateTime(tz).date
    val messageDate = instant.toLocalDateTime(tz).date
    val dayDiff = todayDate.toEpochDays() - messageDate.toEpochDays()

    val time = instant.formatLocalized("h:mm a", is24Hour = is24Hour, if24Hour = "H:mm")

    return when {
        dayDiff == 0L -> time
        dayDiff == 1L -> stringResource(Res.string.label_chatReceipt_yesterday)
        dayDiff in 2L..6L -> instant.formatLocalized("EEEE")
        messageDate.year == todayDate.year -> instant.formatLocalized("MMM d")
        else -> instant.formatLocalized("MMM d, yyyy")
    }
}