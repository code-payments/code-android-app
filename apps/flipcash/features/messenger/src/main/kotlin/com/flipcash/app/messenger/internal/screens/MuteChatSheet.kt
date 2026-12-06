package com.flipcash.app.messenger.internal.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import com.flipcash.app.messenger.internal.MuteOption
import com.flipcash.app.messenger.internal.SilenceOption
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.features.messenger.R
import com.getcode.ui.components.tray.Tray
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayIcon
import com.getcode.ui.components.tray.TrayMetrics
import com.getcode.ui.components.tray.TrayOptionRow
import com.getcode.util.resources.icons.CentralIcon

/** What the mute tray applies: a duration, or lifting the mute. */
internal sealed interface MuteChoice {
    /** Mutes for [option]. */
    data class Mute(val option: MuteOption) : MuteChoice

    /** Lifts the mute: the "Never" row. */
    data object Unmute : MuteChoice
}

/**
 * How long to mute this conversation for, as a tray: pick a row, then confirm with the CTA, which
 * reads Unmute when "Never" is the pick and loads while [isWorking].
 *
 * One row per [MuteOption], and "Never" first while the chat is muted: the contract admits exactly
 * two mute shapes, a deadline or forever, so "Never" is the unmute, its own request rather than a
 * mute of zero length. It reads as a duration only because every label names the state it
 * produces.
 *
 * The deadline is minted on the confirm rather than when the tray opens, so a tray left sitting
 * still means what it says when it is finally used.
 *
 * @param isMuted whether the chat is muted *right now*, which is what decides the "Never" row. Read
 * live by the caller, so a mute that lapses under an open tray drops the row with it.
 */
@Composable
internal fun MuteChatSheet(
    isMuted: Boolean,
    isWorking: Boolean,
    onApply: (MuteChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    // Pinned on the confirm, because the store converges before the tray has finished animating
    // away: read live, the list would gain or lose its first row while the user is still watching
    // it. Null until then, so a lapsing mute still drops the row.
    var pinnedOffersUnmute: Boolean? by remember { mutableStateOf(null) }
    val offersUnmute = pinnedOffersUnmute ?: isMuted
    var picked: MuteChoice? by remember { mutableStateOf(null) }
    // A "Never" pick goes with its row when a lapsing mute drops it.
    val selection = picked.takeUnless { it == MuteChoice.Unmute && !offersUnmute }

    Tray(
        title = stringResource(R.string.title_muteChat),
        // Worth saying because muting here does less than the word usually promises: the push still
        // arrives and the message still lands in the thread, and only the notification is held back.
        message = stringResource(R.string.subtitle_muteChat),
        icon = TrayIcon.Central(CentralIcon.bell2Off),
        onClose = onDismiss,
        actions = listOf(
            TrayAction(
                title = stringResource(
                    if (selection == MuteChoice.Unmute) R.string.action_unmute else R.string.action_mute
                ),
                enabled = selection != null,
                isLoading = isWorking,
                testTag = "mute_chat_apply",
            ) {
                val choice = selection ?: return@TrayAction
                pinnedOffersUnmute = offersUnmute
                onApply(choice)
            },
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TrayMetrics.RowGap)) {
            // Unmuting first: it is the one row that undoes what the others did, and it is only
            // here at all while there is something to undo.
            if (offersUnmute) {
                TrayOptionRow(
                    title = stringResource(R.string.action_muteFor_never),
                    onClick = { picked = MuteChoice.Unmute },
                    modifier = Modifier.testTag("mute_chat_never"),
                    icon = CentralIcon.bell2,
                    isSelected = selection == MuteChoice.Unmute,
                    enabled = !isWorking,
                )
            }
            for (option in MuteOption.entries) {
                val choice = MuteChoice.Mute(option)
                TrayOptionRow(
                    title = stringResource(option.labelRes),
                    onClick = { picked = choice },
                    modifier = Modifier.testTag("mute_chat_${option.name}"),
                    // A clock for the rows that name a length, and the bell-slash for the one that
                    // doesn't: what the timed rows have in common is that they end.
                    icon = if (option.duration != null) CentralIcon.clock else CentralIcon.bell2Off,
                    isSelected = selection == choice,
                    enabled = !isWorking,
                )
            }
        }
    }
}

/**
 * How long to restrict [firstName] in a group, as a tray: pick a [SilenceOption], then confirm
 * with the CTA, which loads while [isWorking]. There is no unsilence row here: lifting a silence
 * lives on the Silenced list.
 */
@Composable
internal fun SilenceUserSheet(
    firstName: String,
    isWorking: Boolean,
    onSilence: (SilenceOption) -> Unit,
    onDismiss: () -> Unit,
) {
    var selection: SilenceOption? by remember { mutableStateOf(null) }

    Tray(
        title = stringResource(R.string.title_silenceUser, firstName),
        message = stringResource(R.string.subtitle_silenceUser, firstName),
        // The Forever row's glyph, as the mute tray wears its own Forever row's.
        icon = TrayIcon.Central(CentralIcon.circleBanSign),
        onClose = onDismiss,
        actions = listOf(
            TrayAction(
                title = stringResource(R.string.action_silenceMemberShort),
                enabled = selection != null,
                isLoading = isWorking,
                testTag = "silence_user_apply",
            ) {
                selection?.let(onSilence)
            },
        ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TrayMetrics.RowGap)) {
            for (option in SilenceOption.entries) {
                TrayOptionRow(
                    title = stringResource(option.labelRes),
                    onClick = { selection = option },
                    modifier = Modifier.testTag("silence_user_${option.name}"),
                    icon = if (option.duration != null) CentralIcon.clock else CentralIcon.circleBanSign,
                    isSelected = selection == option,
                    enabled = !isWorking,
                )
            }
        }
    }
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_MuteChatSheet() {
    MuteChatSheet(isMuted = true, isWorking = false, onApply = {}, onDismiss = {})
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_SilenceUserSheet() {
    SilenceUserSheet(firstName = "Ada", isWorking = false, onSilence = {}, onDismiss = {})
}
