package com.flipcash.app.lab.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.SwipeControlFailure
import com.getcode.ui.components.SwipeRetry
import com.getcode.ui.components.tray.LocalTraySendInFlight
import com.getcode.ui.components.tray.Tray
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayIcon
import com.getcode.ui.components.tray.TrayMetrics
import com.getcode.ui.components.tray.TrayOptionRow
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.TrayStyle
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.util.resources.icons.CentralIcon
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug-only showcase trays listed in [com.flipcash.app.lab.DesignPlaygroundScreen]. Mirrors iOS's
 * `TrayKind` in `TraySandbox.swift`. Copy is placeholder English: debug only.
 */
internal enum class TrayShowcaseKind(
    val tag: String,
    val label: String,
    val isDismissable: Boolean = true,
) {
    TwoActions("two-actions", "Two actions"),
    Stacked("stacked", "Stacked actions"),
    Destructive("destructive", "Destructive"),
    Error("error", "Error"),
    Success("success", "Success", isDismissable = false),
    Mute("mute", "Options and a loading CTA"),
    MultiStep("multi-step", "Multi-step flow"),
    PaidInvite("paid-invite", "Swipe, fails once"),
    FreeInvite("free-invite", "Buttons, fails once"),
    InviteQueue("invite-queue", "Back-to-back trays"),
}

@Composable
internal fun TrayShowcaseHost(
    kind: TrayShowcaseKind,
    onDismiss: () -> Unit,
) {
    val state = rememberInWindowSheetState()
    val close: () -> Unit = { state.dismiss() }
    InWindowTraySheet(
        state = state,
        onDismissRequest = onDismiss,
        dismissOnScrimTap = kind.isDismissable,
        gesturesEnabled = kind.isDismissable,
    ) {
        when (kind) {
            TrayShowcaseKind.TwoActions -> Tray(
                title = "End-to-End Encrypted",
                message = "Messages in this chat are encrypted on your phone and can only be read by the people in it.",
                icon = TrayIcon.Central(CentralIcon.lock),
                onClose = close,
                actions = listOf(
                    TrayAction("Learn More", TrayAction.Role.Secondary, onClick = close),
                    TrayAction("OK", onClick = close),
                ),
            )

            TrayShowcaseKind.Stacked -> Tray(
                title = "A Long Action",
                message = "When a title won't fit whole in its half, the actions stack with the primary on top.",
                icon = TrayIcon.Central(CentralIcon.lock),
                onClose = close,
                actions = listOf(
                    TrayAction("Not Now", TrayAction.Role.Secondary, onClick = close),
                    TrayAction("Continue to Withdrawal Confirmation", onClick = close),
                ),
            )

            TrayShowcaseKind.Destructive -> Tray(
                title = "Leave Chat?",
                message = "You won't get new messages from this chat. You can rejoin with an invite.",
                icon = TrayIcon.Destructive,
                onClose = close,
                actions = listOf(
                    TrayAction("Cancel", TrayAction.Role.Secondary, onClick = close),
                    TrayAction("Leave", TrayAction.Role.Destructive, onClick = close),
                ),
            )

            TrayShowcaseKind.Error -> Tray(
                title = "Something Went Wrong",
                message = "Your cash wasn't sent. Please try again.",
                icon = TrayIcon.Destructive,
                style = TrayStyle.Error,
                onClose = close,
                actions = listOf(TrayAction("OK", onClick = close)),
            )

            TrayShowcaseKind.Success -> Tray(
                title = "Sent",
                message = "Your cash is on its way.",
                icon = TrayIcon.Success,
                style = TrayStyle.Success,
                onClose = null,
                actions = listOf(TrayAction("OK", onClick = close)),
            )

            TrayShowcaseKind.Mute -> MuteShowcaseTray(onClose = close)
            TrayShowcaseKind.MultiStep -> MultiStepShowcaseTray(onClose = close)
            TrayShowcaseKind.PaidInvite -> PaidInviteTray(onClose = close)
            TrayShowcaseKind.FreeInvite -> FreeInviteTray(onClose = close)
            TrayShowcaseKind.InviteQueue -> InviteQueueTray(onClose = close)
        }
    }
}

@Composable
private fun MuteShowcaseTray(onClose: () -> Unit) {
    val options = remember { listOf("1 Hour", "8 Hours", "1 Week", "Always") }
    var selected by remember { mutableStateOf(options.first()) }
    var muting by remember { mutableStateOf(false) }

    LaunchedEffect(muting) {
        if (muting) {
            delay(1_500)
            muting = false
            onClose()
        }
    }

    Tray(
        title = "Mute Notifications",
        icon = TrayIcon.Central(CentralIcon.bellOff),
        onClose = onClose,
        actions = listOf(TrayAction("Mute", isLoading = muting) { muting = true }),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TrayMetrics.RowGap)) {
            options.forEach { option ->
                TrayOptionRow(
                    title = option,
                    icon = CentralIcon.clock,
                    isSelected = option == selected,
                    onClick = { selected = option },
                )
            }
        }
    }
}

private enum class MultiStep { One, Two, Three }

@Composable
private fun MultiStepShowcaseTray(onClose: () -> Unit) {
    val flow = rememberTrayFlow(MultiStep.One)
    TrayStack(
        flow = flow,
        onClose = onClose,
        icon = { step ->
            when (step) {
                MultiStep.One, MultiStep.Two -> TrayIcon.Central(CentralIcon.circleInfo)
                MultiStep.Three -> null
            }
        },
        headerTitle = { step ->
            if (step == MultiStep.Three) "Step Three" else null
        },
        actions = { step ->
            when (step) {
                MultiStep.One -> listOf(TrayAction("Next") { flow.push(MultiStep.Two) })
                MultiStep.Two -> listOf(
                    TrayAction("Back", TrayAction.Role.Secondary) { flow.back() },
                    TrayAction("Next") { flow.push(MultiStep.Three) },
                )
                MultiStep.Three -> listOf(TrayAction("Done", onClick = onClose))
            }
        },
    ) { step ->
        when (step) {
            MultiStep.One -> TrayPage(title = "Step One", message = "A short step.")
            MultiStep.Two -> TrayPage(
                title = "Step Two",
                message = "A taller step. The card grows on one spring, its top edge moving while the actions " +
                    "stay put, and the sheet under it jumps up at once instead of following frame by frame. " +
                    "Back, the X or the system back gesture returns to step one, where the card shrinks and " +
                    "the sheet drops only once it has settled.",
            )
            MultiStep.Three -> TrayPage(
                title = null,
                message = "A step with no icon and its title in the header.",
            )
        }
    }
}

/**
 * A swipe in the bar under a fee line: the first swipe fails and offers Try Again, the second
 * holds its check for a second and then closes the tray.
 */
@Composable
private fun PaidInviteTray(onClose: () -> Unit) {
    var attempts by remember { mutableIntStateOf(0) }
    Tray(
        title = "Send Invite to @carol?",
        message = "They aren\u2019t in this group yet",
        onClose = onClose,
        actions = listOf(
            TrayAction.swipe(
                title = "Swipe to Invite",
                retry = SandboxInvite.retry,
                action = {
                    attempts += 1
                    delay(1_000)
                    if (attempts == 1) throw SwipeControlFailure()
                },
                completion = { onClose() },
            ),
        ),
    ) {
        SandboxFeeLine()
    }
}

/**
 * Not Now and Send Invite: the first send fails, shakes and reads Try Again; the second shows the
 * check for 500 ms and closes the tray.
 */
@Composable
private fun FreeInviteTray(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var isLoading by remember { mutableStateOf(false) }
    var isSuccess by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<TrayAction.Failure?>(null) }
    var attempts by remember { mutableIntStateOf(0) }

    val isIdle = !isLoading && !isSuccess
    Tray(
        title = "Send Invite to @dave?",
        message = "They aren\u2019t in this group yet",
        onClose = onClose,
        actions = listOf(
            TrayAction("Not Now", role = TrayAction.Role.Secondary, enabled = isIdle, onClick = onClose),
            TrayAction(
                title = "Send Invite",
                isLoading = isLoading,
                isSuccess = isSuccess,
                failure = failure,
                onClick = {
                    scope.launch {
                        failure = null
                        attempts += 1
                        isLoading = true
                        delay(1_000)
                        if (attempts == 1) {
                            isLoading = false
                            failure = SandboxInvite.failure()
                            return@launch
                        }
                        isLoading = false
                        isSuccess = true
                        delay(500)
                        onClose()
                    }
                },
            ),
        ),
    )
}

/**
 * Three people's trays queued: a send's check or the X dismisses one person's tray and presents the
 * next person's, and the last one dismisses the sheet. Carol's first send fails, so her tray stays
 * up until a retry succeeds or her X moves on to Dave's.
 */
@Composable
private fun InviteQueueTray(onClose: () -> Unit) {
    val flow = rememberTrayFlow(root = "bob", upcoming = listOf("carol", "dave"))
    var carolAttempts by remember { mutableIntStateOf(0) }
    TrayStack(
        flow = flow,
        onClose = onClose,
        actions = { name ->
            listOf(
                TrayAction.swipe(
                    title = "Swipe to Invite",
                    retry = SandboxInvite.retry,
                    action = {
                        delay(1_000)
                        if (name == "carol") {
                            carolAttempts += 1
                            if (carolAttempts == 1) throw SwipeControlFailure()
                        }
                    },
                    completion = { flow.finish(onClose) },
                ),
            )
        },
    ) { name ->
        TrayPage(
            title = "Send Invite to @$name?",
            message = "They aren\u2019t in this group yet",
        ) {
            SandboxFeeLine()
        }
    }
}

private object SandboxInvite {
    val retry = SwipeRetry(
        title = "Try Again",
        announcement = "Couldn\u2019t send invite. Try again.",
    )

    fun failure() = TrayAction.Failure(
        title = "Try Again",
        announcement = "Couldn\u2019t send invite. Try again.",
    )
}

/** The fee and a stand-in for the token selector on one line, held at 20% while a send is out. */
@Composable
private fun SandboxFeeLine() {
    val isSending = LocalTraySendInFlight.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$0.25 to start a chat",
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .graphicsLayer { alpha = if (isSending) TrayMetrics.CloseSendingAlpha else 1f }
                .heightIn(min = 44.dp)
                .background(CodeTheme.colors.actionSecondary, CircleShape)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Cash",
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
        }
    }
}
