package com.flipcash.app.messenger.internal.screens.components

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.features.messenger.R
import com.flipcash.shared.chat.ui.ChatStyle
import com.getcode.theme.CodeTheme
import com.getcode.util.formatLocalized
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * The day and time that open a stretch of the transcript, centred in the quiet text colour: the day
 * ("Today", "Nov 14") in Medium and the time in Regular, so the two read apart (iOS chat v2).
 */
@Composable
internal fun DateSeparatorRow(
    timestamp: Instant,
    modifier: Modifier = Modifier,
) {
    val (day, time) = formatDateSeparator(timestamp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = ChatStyle.momentGap),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = dateSeparatorText(day, time),
            style = CodeTheme.typography.caption.copy(fontWeight = FontWeight.Normal),
            color = CodeTheme.colors.chat.quiet,
        )
    }
}

/**
 * [day] in Medium, a space, then [time] in the style's own weight. The space stays with the day so
 * a screen reader says "Nov 14 5:13 PM", not "Nov 145:13 PM".
 */
internal fun dateSeparatorText(day: String, time: String): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append("$day ") }
    append(time)
}

/** The separator's day and time, apart. */
@Composable
private fun formatDateSeparator(instant: Instant): Pair<String, String> {
    val context = LocalContext.current
    val is24Hour = DateFormat.is24HourFormat(context)
    val tz = TimeZone.currentSystemDefault()
    val todayDate = Clock.System.now().toLocalDateTime(tz).date
    val messageDate = instant.toLocalDateTime(tz).date
    val dayDiff = todayDate.toEpochDays() - messageDate.toEpochDays()

    val time = instant.formatLocalized("h:mm a", is24Hour = is24Hour, if24Hour = "H:mm")

    val day = when {
        dayDiff == 0L -> stringResource(R.string.label_chatSeparator_today)
        dayDiff == 1L -> stringResource(R.string.label_chatReceipt_yesterday)
        dayDiff in 2L..6L -> instant.formatLocalized("EEEE")
        messageDate.year == todayDate.year -> instant.formatLocalized("MMM d")
        else -> instant.formatLocalized("MMM d, yyyy")
    }
    return day to time
}

// region Previews

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_AllRanges() {
    val now = Clock.System.now()
    Column {
        DateSeparatorRow(timestamp = now.minus(2.hours))
        DateSeparatorRow(timestamp = now.minus(1.days))
        DateSeparatorRow(timestamp = now.minus(3.days))
        DateSeparatorRow(timestamp = now.minus(30.days))
        DateSeparatorRow(timestamp = now.minus(400.days))
    }
}

// endregion