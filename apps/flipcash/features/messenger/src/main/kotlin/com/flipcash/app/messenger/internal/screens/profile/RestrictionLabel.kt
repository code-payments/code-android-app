package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.flipcash.app.messenger.internal.TimeLeft
import com.flipcash.app.messenger.internal.timeLeft
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.SilenceState
import kotlin.time.Instant

/**
 * "Restricted · 6h 12m left", or "Restricted" for a restriction with no end; null once it has
 * lapsed. The Members row and the member tray both say it this way.
 */
@Composable
internal fun restrictionLabel(silence: SilenceState?, now: Instant): String? = when (silence) {
    null -> null
    SilenceState.Forever -> stringResource(R.string.subtitle_restricted)
    is SilenceState.Until -> timeLeft(silence, now)?.let { left ->
        stringResource(R.string.subtitle_restrictedTimeLeft, timeLeftText(left))
    }
}

@Composable
private fun timeLeftText(left: TimeLeft): String = when (left) {
    is TimeLeft.Days -> if (left.hours > 0) {
        stringResource(R.string.duration_daysHours, left.days, left.hours)
    } else {
        stringResource(R.string.duration_days, left.days)
    }
    is TimeLeft.Hours -> if (left.minutes > 0) {
        stringResource(R.string.duration_hoursMinutes, left.hours, left.minutes)
    } else {
        stringResource(R.string.duration_hours, left.hours)
    }
    is TimeLeft.Minutes -> stringResource(R.string.duration_minutes, left.minutes)
}
