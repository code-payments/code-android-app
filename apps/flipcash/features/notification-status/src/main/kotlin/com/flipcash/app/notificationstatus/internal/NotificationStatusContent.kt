package com.flipcash.app.notificationstatus.internal

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flipcash.app.auth.push.PushRegistrationOutcome
import com.flipcash.core.R
import com.flipcash.shared.notifications.R as NotificationsR
import com.flipcash.shared.common.ui.settings.ListSectionFooter
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.ListRow
import com.getcode.ui.components.ListRowDefaults
import com.getcode.ui.components.ListRowMetrics
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.text.SectionHeader
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

@Composable
internal fun NotificationStatusContent(
    state: NotificationStatusViewModel.State,
    topPadding: Dp,
    scrollState: ScrollState,
    hazeState: HazeState,
    onFix: (Fix) -> Unit,
    onToggleExpanded: () -> Unit,
    onManage: () -> Unit,
    onSendTest: () -> Unit,
    onShareReport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = state.status
    Column(
        modifier = modifier
            .fillMaxSize()
            .hazeSource(hazeState)
            .verticalScroll(scrollState)
            .navigationBarsPadding()
            .padding(bottom = CodeTheme.dimens.grid.x4),
    ) {
        // The card and the per-check groups sit inside the screen margins; the rows below draw their own.
        Column(modifier = Modifier.padding(horizontal = ListRowMetrics.margin)) {
            Spacer(Modifier.height(topPadding + SectionGap))
            // While the checks are folded, the card opens them; once a run passes it also counts them.
            SummaryCard(
                summary = state.summary,
                checked = state.checked,
                showCount = state.passedCount != null,
                checkCount = status.rows.size,
                foldable = state.foldable,
                expanded = state.checksVisible,
                onToggle = onToggleExpanded,
            )
            // Nothing below the card until the phone's settings are read. Then the checks and the
            // rows land at once in their final places, open or folded, with no motion under a finger:
            // each new key starts a fresh AnimatedVisibility at its target. Later changes animate.
            if (state.revealed) key(state.awaitingFirstResult) {
                AnimatedVisibility(
                    visible = state.checksVisible,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Column {
                        Group(
                            title = stringResource(R.string.header_notificationStatusPhone),
                            keys = PhoneRowKeys,
                            rows = status.phoneRows,
                            onFix = onFix,
                        )
                        if (!state.registrationBelowActions) RegistrationGroup(status, onFix)
                    }
                }
            }
        }
        if (state.revealed) {
            Spacer(Modifier.height(SectionGap))
            Actions(
                state = state,
                onManage = onManage,
                onSendTest = onSendTest,
                onShareReport = onShareReport,
            )
            // An expanded pending check already lives here. A failure stays visible even when
            // the phone checks are folded, without inserting or removing anything above Actions.
            if (state.registrationBelowActions && (state.checksVisible || status.flipcashRows.single().fix != null)) {
                Column(Modifier.padding(horizontal = ListRowMetrics.margin)) {
                    RegistrationGroup(status, onFix)
                }
            }
        }
    }
}

@Composable
private fun RegistrationGroup(status: NotificationStatus, onFix: (Fix) -> Unit) {
    Group(
        title = stringResource(R.string.header_notificationStatusFlipcash),
        keys = listOf(RegistrationKey),
        rows = status.flipcashRows,
        onFix = onFix,
    )
}

/** Manage, Send Test and Share Report as list rows, with the footer under Share Report. */
@Composable
private fun Actions(
    state: NotificationStatusViewModel.State,
    onManage: () -> Unit,
    onSendTest: () -> Unit,
    onShareReport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = state.status
    Column(modifier = modifier.fillMaxWidth()) {
        ListRow(
            title = stringResource(R.string.action_manageInSystemSettings),
            onClick = onManage,
            trailing = { ListRowDefaults.Chevron() },
        )
        ListRow(
            title = stringResource(
                if (state.testSent) R.string.action_sendTestNotificationAgain else R.string.action_sendTestNotification,
            ),
            onClick = onSendTest,
            enabled = state.sendTestEnabled,
            trailing = if (state.sendingTest) {
                {
                    CircularProgressIndicator(
                        modifier = Modifier.size(ListRowMetrics.iconSize),
                        color = CodeTheme.colors.textSecondary,
                        strokeWidth = 2.dp,
                    )
                }
            } else {
                null
            },
        )
        ListRow(
            title = stringResource(R.string.action_shareReport),
            onClick = onShareReport,
            showDivider = false,
        )
        ListSectionFooter(
            text = when (status.testBlocked) {
                null -> stringResource(R.string.description_notificationTestFooter)
                TestBlocked.NotificationsOff -> stringResource(R.string.description_notificationStatusTestDisabled)
                TestBlocked.ChannelOff -> stringResource(
                    R.string.description_notificationStatusTestDisabledChannelOff,
                    // The name system settings shows for TestPushChannel, channel_test_push ("Test Notifications").
                    stringResource(NotificationsR.string.notification_channel_test_push),
                )
            },
        )
    }
}

@Composable
private fun SummaryCard(
    summary: Summary,
    checked: Boolean,
    showCount: Boolean,
    checkCount: Int,
    // The checks are folded under the card, so it opens and closes them.
    foldable: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val title = when (summary) {
        Summary.Working -> stringResource(R.string.title_notificationStatusWorking)
        Summary.Checking -> stringResource(R.string.title_notificationStatusChecking)
        Summary.NotificationsOff -> stringResource(R.string.title_notificationStatusOff)
        is Summary.ThingsToFix ->
            pluralStringResource(R.plurals.title_notificationStatusThingsToFix, summary.count, summary.count)
        is Summary.ThingsToCheck ->
            pluralStringResource(R.plurals.title_notificationStatusThingsToCheck, summary.count, summary.count)
    }
    val mark = when (summary) {
        Summary.Working -> CheckStatus.Pass
        Summary.Checking -> CheckStatus.Checking
        is Summary.ThingsToCheck -> CheckStatus.Warning
        Summary.NotificationsOff, is Summary.ThingsToFix -> CheckStatus.Fail
    }
    val detailStyle = CodeTheme.typography.textSmall.copy(fontSize = 13.sp, fontWeight = FontWeight.Normal)
    val checkedText = stringResource(R.string.subtitle_notificationStatusCheckedJustNow)
    val countText = pluralStringResource(R.plurals.title_notificationStatusChecksPassed, checkCount, checkCount)
    val withCount = "$checkedText · $countText"
    val detail = when {
        !checked -> ""
        showCount -> withCount
        else -> checkedText
    }
    val titles = listOf(
        stringResource(R.string.title_notificationStatusWorking),
        stringResource(R.string.title_notificationStatusChecking),
        pluralStringResource(R.plurals.title_notificationStatusThingsToCheck, 1, 1),
        pluralStringResource(R.plurals.title_notificationStatusThingsToFix, 1, 1),
        pluralStringResource(R.plurals.title_notificationStatusThingsToCheck, 2, 2),
        pluralStringResource(R.plurals.title_notificationStatusThingsToFix, 2, 2),
    )

    Card(
        modifier = if (foldable) {
            Modifier
                .clickable(onClick = onToggle)
                // TalkBack's own expand and collapse actions, and the state they announce.
                .semantics {
                    if (expanded) {
                        collapse { onToggle(); true }
                    } else {
                        expand { onToggle(); true }
                    }
                }
        } else {
            Modifier
        },
    ) {
        Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = CardPaddingH, vertical = CardPaddingV),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Crossfade(targetState = mark, label = "summary mark") { StatusDot(it) }
            Spacer(Modifier.width(ListRowMetrics.gap))
            Column(modifier = Modifier.weight(1f)) {
                Crossfade(
                    targetState = title,
                    modifier = reserveTextHeight(ListRowDefaults.titleStyle, titles),
                    label = "summary title",
                ) {
                    Text(it, style = ListRowDefaults.titleStyle, color = CodeTheme.colors.textMain)
                }
                Crossfade(
                    targetState = detail,
                    modifier = Modifier.padding(top = ListRowMetrics.subtitleGap).then(
                        reserveTextHeight(detailStyle, listOf(if (foldable) withCount else checkedText)),
                    ),
                    label = "summary detail",
                ) {
                    Text(
                        it,
                        style = detailStyle,
                        color = CodeTheme.colors.textSecondary,
                    )
                }
            }
            if (foldable) {
                // Points down while the checks are folded and up once they show, as on iOS.
                val rotation by animateFloatAsState(if (expanded) -90f else 90f, label = "summary chevron")
                Spacer(Modifier.width(ListRowMetrics.gap))
                ListRowDefaults.Chevron(Modifier.graphicsLayer { rotationZ = rotation })
            }
        }
    }
}

// Measure with the actual text width (after the dot and chevron) and font scale. A fixed
// line count would either waste space or move the actions when a result wraps.
@Composable
private fun reserveTextHeight(style: TextStyle, variants: List<String>): Modifier {
    val measurer = rememberTextMeasurer()
    return Modifier.layout { measurable, constraints ->
        val content = measurable.measure(constraints)
        val height = variants.maxOf { measurer.measure(it, style, constraints = constraints).size.height }
        layout(content.width, maxOf(content.height, height)) { content.placeRelative(0, 0) }
    }
}

/** The card's 10dp status dot; a spinner of the same size while the checks run. */
@Composable
private fun StatusDot(status: CheckStatus) {
    if (status == CheckStatus.Checking) {
        CircularProgressIndicator(
            modifier = Modifier.size(StatusDotSize),
            color = CodeTheme.colors.textSecondary,
            strokeWidth = 1.5.dp,
        )
        return
    }
    val fill = when (status) {
        CheckStatus.Pass -> CodeTheme.colors.textSuccess
        CheckStatus.Warning -> CodeTheme.colors.textWarning
        CheckStatus.Fail -> CodeTheme.colors.error
        CheckStatus.Checking -> CodeTheme.colors.textSecondary
    }
    Box(Modifier.size(StatusDotSize).background(fill, CircleShape))
}

/** Holds the last row shown for a key, so a row leaving the list can animate out. */
private class LastRow(var row: CheckRow? = null)

@Composable
private fun Group(
    title: String,
    keys: List<String>,
    rows: List<CheckRow>,
    onFix: (Fix) -> Unit,
) {
    SectionHeader(title = title)
    Spacer(Modifier.height(CodeTheme.dimens.grid.x1))
    Card {
        Column(modifier = Modifier.padding(vertical = CodeTheme.dimens.grid.x2)) {
            val byKey = rows.associateBy { it.key }
            // Every possible row in a fixed order: one that comes or goes animates in place, and the
            // others never move.
            keys.forEach { key ->
                val current = byKey[key]
                val last = remember(key) { LastRow() }
                if (current != null) last.row = current
                AnimatedVisibility(
                    visible = current != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    last.row?.let { CheckRowItem(it, onFix) }
                }
            }
        }
    }
}

@Composable
private fun CheckRowItem(row: CheckRow, onFix: (Fix) -> Unit) {
    val text = row.text()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(horizontal = CodeTheme.dimens.grid.x4, vertical = CodeTheme.dimens.grid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Crossfade(targetState = row.status, label = "row mark") { StatusMark(it) }
        Spacer(Modifier.width(CodeTheme.dimens.grid.x3))
        Crossfade(targetState = text, modifier = Modifier.weight(1f), label = "row text") { (title, detail) ->
            Column {
                Text(title, style = CodeTheme.typography.textMedium, color = CodeTheme.colors.textMain)
                // At large text sizes the previous detail can wrap beyond two lines.
                // Keep its height while Check Again temporarily replaces it with Checking.
                val reserve = if (row is CheckRow.Rechecking) {
                    reserveTextHeight(CodeTheme.typography.textSmall, listOf(row.previous.text().second))
                } else {
                    Modifier
                }
                Text(
                    detail,
                    modifier = reserve,
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                    minLines = 2,
                )
            }
        }
        AnimatedContent(
            targetState = row.fix,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "row fix",
        ) { fix ->
            // A row checking again keeps its fix in place, disabled until the result is in.
            if (fix != null) FixButton(fix, enabled = row.status != CheckStatus.Checking, onFix)
        }
    }
}

@Composable
private fun FixButton(fix: Fix, enabled: Boolean, onFix: (Fix) -> Unit) {
    FlipcashButton(
        modifier = Modifier.padding(start = CodeTheme.dimens.grid.x2),
        text = stringResource(
            when (fix) {
                Fix.TurnOn -> R.string.action_turnOn
                Fix.TryAgain -> R.string.action_tryAgain
                else -> R.string.action_fix
            },
        ),
        size = FlipcashButtonSize.Pill,
        enabled = enabled,
        onClick = { onFix(fix) },
    )
}

// The title is the check name in every state. The detail leads with the problem, if there is one,
// and puts the explanation on the second line: the two lines the row reserves.
@Composable
private fun CheckRow.text(): Pair<String, String> {
    val title = stringResource(checkTitle(key))
    if (this is CheckRow.Pending || this is CheckRow.Rechecking) {
        return title to stringResource(R.string.title_notificationStatusChecking)
    }
    val problem = problemLine(this)?.let { stringResource(it) }
    val detail = listOfNotNull(problem, explanation()?.takeIf { it.isNotEmpty() }).joinToString("\n")
    return title to detail
}

// The detail's line below the problem, or a passing row's only line. Null when there is none.
@Composable
private fun CheckRow.explanation(): String? = when (this) {
    is CheckRow.Pending, is CheckRow.Rechecking -> null

    is CheckRow.Permission -> stringResource(
        if (allowed) R.string.subtitle_notificationCheckAllowed else R.string.subtitle_notificationCheckNotAllowed,
    )

    is CheckRow.BlockedChannel -> when (channel) {
        StatusChannel.Chat -> R.string.subtitle_notificationCheckChatOff
        StatusChannel.DepositWithdrawal -> R.string.subtitle_notificationCheckDepositsOff
        StatusChannel.BuySell -> R.string.subtitle_notificationCheckBuySellOff
        StatusChannel.Gain -> R.string.subtitle_notificationCheckGainOff
        StatusChannel.ContactJoin -> R.string.subtitle_notificationCheckContactsOff
        StatusChannel.General -> R.string.subtitle_notificationCheckGeneralOff
        // evaluateNotificationStatus gives it no row: it only gates the test button.
        StatusChannel.TestPush -> error("${channel.id} has no row")
    }.let { stringResource(it) }

    is CheckRow.OtherChannels ->
        stringResource(R.string.subtitle_notificationCheckOtherCategories, categoryList(covered))

    is CheckRow.Battery -> stringResource(
        if (optimized) R.string.subtitle_notificationCheckBatteryOn else R.string.subtitle_notificationCheckBattery,
    )

    is CheckRow.Background -> when (status) {
        CheckStatus.Fail -> stringResource(R.string.subtitle_notificationCheckBackgroundRestricted)
        // The problem line says it all.
        CheckStatus.Warning -> null
        else -> stringResource(R.string.subtitle_notificationCheckBackground, bucketName(bucket))
    }

    is CheckRow.GooglePlay -> when (status) {
        CheckStatus.Fail -> stringResource(R.string.subtitle_notificationCheckPlayServicesMissing)
        CheckStatus.Warning -> null
        else -> stringResource(R.string.subtitle_notificationCheckPlayServices)
    }

    is CheckRow.Registration -> when (val registration = this.state) {
        RegistrationState.Checking -> stringResource(R.string.subtitle_notificationCheckRegistering)
        is RegistrationState.Finished -> when (registration.outcome) {
            PushRegistrationOutcome.Ok -> stringResource(R.string.subtitle_notificationCheckRegistered)
            // The problem line says what went wrong; these have nothing more to explain.
            PushRegistrationOutcome.NoToken,
            PushRegistrationOutcome.InvalidPushToken,
            PushRegistrationOutcome.Failed -> null
            PushRegistrationOutcome.Transport -> registration.lastConfirmedAt?.let {
                val confirmedAt = it.toEpochMilliseconds()
                // DateUtils says "0 minutes ago" under a minute.
                if (System.currentTimeMillis() - confirmedAt < DateUtils.MINUTE_IN_MILLIS) {
                    stringResource(R.string.subtitle_notificationCheckLastConfirmedJustNow)
                } else {
                    stringResource(
                        R.string.subtitle_notificationCheckLastConfirmed,
                        DateUtils.getRelativeTimeSpanString(confirmedAt).toString(),
                    )
                }
            } ?: stringResource(R.string.subtitle_notificationCheckUnreachable)
        }
    }
}

// "Payments, gains and contacts". The general channel is the fallback, so it's named only when
// nothing else is on.
@Composable
private fun categoryList(covered: List<StatusChannel>): String {
    val labels = covered
        .filter { it != StatusChannel.General || covered.size == 1 }
        .mapNotNull {
            when (it) {
                StatusChannel.Chat -> R.string.label_notificationCategoryChat
                StatusChannel.DepositWithdrawal, StatusChannel.BuySell -> R.string.label_notificationCategoryPayments
                StatusChannel.Gain -> R.string.label_notificationCategoryGains
                StatusChannel.ContactJoin -> R.string.label_notificationCategoryContacts
                StatusChannel.General -> R.string.label_notificationCategoryGeneral
                StatusChannel.TestPush -> null
            }
        }
        .distinct()
        .map { stringResource(it) }
    val joined = if (labels.size < 2) {
        labels.joinToString()
    } else {
        stringResource(R.string.label_listAnd, labels.dropLast(1).joinToString(), labels.last())
    }
    return joined.replaceFirstChar { it.uppercase() }
}

// "working_set" -> "Working set"
private fun bucketName(bucket: String): String =
    bucket.replace('_', ' ').replaceFirstChar { it.uppercase() }

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // Clip before any clickable in [modifier] or inside, so ripples stay in the rounded corners.
            .clip(CardShape)
            .background(CodeTheme.colors.backgroundRow)
            .then(modifier),
    ) { content() }
}

@Composable
private fun StatusMark(status: CheckStatus, width: Dp = 16.dp, height: Dp = 24.dp) {
    if (status == CheckStatus.Checking) {
        Box(Modifier.size(width = width, height = height), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(width),
                color = CodeTheme.colors.textSecondary,
                strokeWidth = 2.dp,
            )
        }
        return
    }
    val (fill: Color, icon) = when (status) {
        CheckStatus.Pass -> CodeTheme.colors.textSuccess to Icons.Rounded.Check
        CheckStatus.Warning -> CodeTheme.colors.textWarning to Icons.Rounded.PriorityHigh
        CheckStatus.Fail -> CodeTheme.colors.error to Icons.Rounded.Close
        CheckStatus.Checking -> CodeTheme.colors.textSecondary to Icons.Rounded.Remove
    }
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .background(fill, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(width * 0.75f),
            tint = CodeTheme.colors.backgroundMain,
        )
    }
}

/** The frame's gap below the bar and between the card and the rows. */
private val SectionGap = 12.dp

// Frame 2.3's status card: radius 16, padding 16 by 14, a 10dp dot.
private val CardShape = RoundedCornerShape(16.dp)
private val CardPaddingH = 16.dp
private val CardPaddingV = 14.dp
private val StatusDotSize = 10.dp
