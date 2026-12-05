package com.flipcash.app.lab.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayFlow
import com.getcode.ui.components.tray.TrayIcon
import com.getcode.ui.components.tray.TrayMetrics
import com.getcode.ui.components.tray.TrayOptionRow
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.TrayStyle
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.util.resources.icons.CentralIcon
import kotlinx.coroutines.delay

/**
 * A debug-only tray showcase over the Labs screen: one stepped tray whose root lists every kind,
 * to feel on a device that the card grows and shrinks on one spring with no detent jitter, that
 * steps cross-fade, and that back on a step goes back. Copy is placeholder English: debug only.
 */
@Composable
internal fun TrayShowcase(onDismiss: () -> Unit) {
    val state = rememberInWindowSheetState()
    val flow = rememberTrayFlow<Demo>(Demo.Menu)
    val mute = remember { MuteState() }
    LaunchedEffect(mute.muting) {
        if (mute.muting) {
            delay(1_500)
            mute.muting = false
            flow.back()
        }
    }

    InWindowTraySheet(state = state, onDismissRequest = onDismiss) {
        TrayStack(
            flow = flow,
            onClose = { state.dismiss() },
            style = flow.current.style,
            icon = { it.icon },
            headerTitle = { step ->
                when (step) {
                    Demo.Menu -> "Trays"
                    Demo.StepThree -> "Step Three"
                    else -> null
                }
            },
            actions = { actions(it, flow, mute) },
        ) { step -> Page(step, flow, mute) }
    }
}

private enum class Demo(val label: String) {
    Menu("Trays"),
    TwoActions("Two actions"),
    Stacked("Stacked actions"),
    Destructive("Destructive"),
    Error("Error"),
    Success("Success"),
    Mute("Options and a loading CTA"),
    StepOne("Three steps"),
    StepTwo("Step two"),
    StepThree("Step three"),
}

private val Demo.style: TrayStyle
    get() = when (this) {
        Demo.Error -> TrayStyle.Error
        Demo.Success -> TrayStyle.Success
        else -> TrayStyle.Standard
    }

private val Demo.icon: TrayIcon?
    get() = when (this) {
        Demo.Menu, Demo.StepThree -> null
        Demo.TwoActions, Demo.Stacked -> TrayIcon.Central(CentralIcon.lock)
        Demo.Destructive, Demo.Error -> TrayIcon.Destructive
        Demo.Success -> TrayIcon.Success
        Demo.Mute -> TrayIcon.Central(CentralIcon.bellOff)
        Demo.StepOne, Demo.StepTwo -> TrayIcon.Central(CentralIcon.circleInfo)
    }

/** The Mute demo's choice and its CTA's progress. */
private class MuteState {
    val options = listOf("1 Hour", "8 Hours", "1 Week", "Always")
    var selected by mutableStateOf(options.first())
    var muting by mutableStateOf(false)
}

private fun actions(step: Demo, flow: TrayFlow<Demo>, mute: MuteState): List<TrayAction> = when (step) {
    Demo.Menu -> emptyList()
    Demo.Mute -> listOf(TrayAction("Mute", isLoading = mute.muting) { mute.muting = true })
    Demo.TwoActions -> listOf(
        TrayAction("Learn More", TrayAction.Role.Secondary) { flow.back() },
        TrayAction("OK") { flow.back() },
    )
    Demo.Stacked -> listOf(
        TrayAction("Not Now", TrayAction.Role.Secondary) { flow.back() },
        TrayAction("Continue to Withdrawal Confirmation") { flow.back() },
    )
    Demo.Destructive -> listOf(
        TrayAction("Cancel", TrayAction.Role.Secondary) { flow.back() },
        TrayAction("Leave", TrayAction.Role.Destructive) { flow.back() },
    )
    Demo.Error, Demo.Success -> listOf(TrayAction("OK") { flow.back() })
    Demo.StepOne -> listOf(TrayAction("Next") { flow.push(Demo.StepTwo) })
    Demo.StepTwo -> listOf(
        TrayAction("Back", TrayAction.Role.Secondary) { flow.back() },
        TrayAction("Next") { flow.push(Demo.StepThree) },
    )
    Demo.StepThree -> listOf(TrayAction("Done") { flow.back(); flow.back() })
}

@Composable
private fun Page(step: Demo, flow: TrayFlow<Demo>, mute: MuteState) {
    when (step) {
        Demo.Menu -> TrayPage(title = null) {
            Column(verticalArrangement = Arrangement.spacedBy(TrayMetrics.RowGap)) {
                Demo.entries
                    .filter { it != Demo.Menu && it != Demo.StepTwo && it != Demo.StepThree }
                    .forEach { demo -> TrayOptionRow(demo.label, onClick = { flow.push(demo) }) }
            }
        }
        Demo.TwoActions -> TrayPage(
            title = "End-to-End Encrypted",
            message = "Messages in this chat are encrypted on your phone and can only be read by the people in it.",
        )
        Demo.Stacked -> TrayPage(
            title = "A Long Action",
            message = "When a title won't fit whole in its half, the actions stack with the primary on top.",
        )
        Demo.Destructive -> TrayPage(
            title = "Leave Chat?",
            message = "You won't get new messages from this chat. You can rejoin with an invite.",
        )
        Demo.Error -> TrayPage(
            title = "Something Went Wrong",
            message = "Your cash wasn't sent. Please try again.",
        )
        Demo.Success -> TrayPage(title = "Sent", message = "Your cash is on its way.")
        Demo.Mute -> TrayPage(title = "Mute Notifications") {
            Column(verticalArrangement = Arrangement.spacedBy(TrayMetrics.RowGap)) {
                mute.options.forEach { option ->
                    TrayOptionRow(
                        title = option,
                        icon = CentralIcon.clock,
                        isSelected = option == mute.selected,
                        onClick = { mute.selected = option },
                    )
                }
            }
        }
        Demo.StepOne -> TrayPage(title = "Step One", message = "A short step.")
        Demo.StepTwo -> TrayPage(
            title = "Step Two",
            message = "A taller step. The card grows on one spring, its top edge moving while the actions " +
                "stay put, and the sheet under it jumps up at once instead of following frame by frame. " +
                "Back, the X or the system back gesture returns to step one, where the card shrinks and " +
                "the sheet drops only once it has settled.",
        )
        Demo.StepThree -> TrayPage(message = "A step with no icon and its title in the header.", title = null)
    }
}
