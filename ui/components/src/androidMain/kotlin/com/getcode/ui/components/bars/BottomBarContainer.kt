package com.getcode.ui.components.bars

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarAction.Companion.OK_DESCRIPTOR
import com.getcode.manager.BottomBarCheckbox
import com.getcode.manager.BottomBarManager
import com.getcode.manager.SelectedBottomBarAction
import com.getcode.navigation.scenes.InWindowSheetState
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayMetrics
import com.getcode.ui.components.tray.TrayOptionRow
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.util.resources.R
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/**
 * Draws [BottomBarManager]'s messages, one at a time, as trays on an in-window tray sheet: the
 * app hosts it once and screens call [BottomBarManager].
 *
 * A message leaves the manager as soon as its tray starts to close, so no other host shows it
 * again; its `onClose` (or `onTimeout`) runs once the tray is down, and the next message rises
 * after it. A message the manager drops by itself (`clear`, `clearByType`) goes down with no
 * callback. [onShown] hears each message once, when its tray first composes.
 */
@Composable
fun BottomBarContainer(
    barMessages: BarMessages,
    onShown: (BottomBarManager.BottomBarMessage) -> Unit = {},
) {
    val current by barMessages.bottomBar.collectAsStateWithLifecycle()
    var presented by remember { mutableStateOf<BottomBarManager.BottomBarMessage?>(null) }
    LaunchedEffect(current, presented) {
        if (presented == null && current != null) presented = current
    }
    val shown = presented ?: return
    key(shown.id) {
        BottomBarTraySheet(
            message = shown,
            isCurrent = current?.id == shown.id,
            onShown = onShown,
            onGone = { presented = null },
        )
    }
}

/** [message]'s tray on its sheet, from rising to gone; [onGone] once it is down. */
@Composable
private fun BottomBarTraySheet(
    message: BottomBarManager.BottomBarMessage,
    isCurrent: Boolean,
    onShown: (BottomBarManager.BottomBarMessage) -> Unit,
    onGone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val sheet = rememberInWindowSheetState(isLocked = { !message.isDismissible })
    // Plain state, read and written on the main thread only: the first close wins.
    var closed by remember { mutableStateOf(false) }
    val currentOnGone by rememberUpdatedState(onGone)

    val close: (SelectedBottomBarAction, Boolean) -> Unit = { selection, fromTimeout ->
        if (!closed) {
            closed = true
            // Out of the manager at once, so another screen's host doesn't show it again.
            BottomBarManager.setMessageShown(message.id)
            scope.launch {
                sheet.hideFully()
                if (fromTimeout) message.onTimeout() else message.onClose(selection)
                currentOnGone()
            }
        }
    }

    LaunchedEffect(message.id) { onShown(message) }

    // A timed tray waits as long as the user's accessibility timeout asks, as the toasts do.
    val accessibilityManager = LocalAccessibilityManager.current
    LaunchedEffect(message.id) {
        val timeout = message.timeoutSeconds ?: return@LaunchedEffect
        val millis = timeout.seconds.inWholeMilliseconds
        delay(
            accessibilityManager?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = millis,
                containsIcons = true,
                containsText = true,
                containsControls = true,
            ) ?: millis,
        )
        close(SelectedBottomBarAction(-1), true)
    }

    // Dropped by the manager rather than closed here: down without a callback.
    LaunchedEffect(isCurrent) {
        if (!isCurrent && !closed) {
            closed = true
            sheet.hideFully()
            currentOnGone()
        }
    }

    InWindowTraySheet(
        state = sheet,
        // A drag, a tap beside the card or back: the sheet is already down.
        onDismissRequest = {
            if (!closed) {
                closed = true
                BottomBarManager.setMessageShown(message.id)
                message.onClose(SelectedBottomBarAction(-1))
                currentOnGone()
            }
        },
        dismissOnScrimTap = message.isDismissible,
        // Closing: no drag may catch the sheet on its way down.
        gesturesEnabled = !closed,
        showScrim = message.showScrim,
    ) {
        BottomBarView(
            bottomBarMessage = message,
            onClose = { selection -> close(selection, false) },
        )
    }
}

/**
 * Slides the sheet down and returns once it is down. A touch that lands on the sheet as it starts
 * to move can catch it and cancel the slide; the tray is already out of the manager by then, so
 * slide again rather than leave it standing.
 */
private suspend fun InWindowSheetState.hideFully() {
    while (true) {
        try {
            hide()
            return
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }
}

/**
 * [bottomBarMessage] as a one-step tray card: its title, subtitle and checkbox, its custom-body
 * actions as option rows, and its titled actions and Cancel in the action bar (see [trayButtons]).
 * The X shows only on a dismissible message with `showClose`. Each tap runs the action's `onClick` once and then
 * [onClose] with its selection: the action's index for a user action, `-1` for Cancel, the X and
 * the localized OK. Draw it in a tray sheet; it is the card alone.
 */
@Composable
fun BottomBarView(
    bottomBarMessage: BottomBarManager.BottomBarMessage,
    onClose: (selection: SelectedBottomBarAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val message = bottomBarMessage
    // One tap per tray: a second tap while it closes must not run an action twice.
    var acted by remember(message.id) { mutableStateOf(false) }
    val act: (BottomBarAction?, Int) -> Unit = { action, index ->
        if (!acted) {
            acted = true
            action?.onClick?.invoke()
            onClose(SelectedBottomBarAction(index))
        }
    }
    val selection = { index: Int, action: BottomBarAction -> index.takeIf { action.isUser } ?: -1 }

    LaunchedEffect(message.id) {
        val dropped = message.droppedButtons()
        if (dropped.isNotEmpty()) {
            trace(
                message = "Bottom bar message has more buttons than its tray shows",
                tag = "BottomBarView",
                type = TraceType.Error,
                metadata = {
                    "title" to message.title
                    "callSite" to message.callSite
                    "dropped" to dropped.map { source ->
                        when (source) {
                            BottomBarButtonSource.Cancel -> "Cancel"
                            is BottomBarButtonSource.Action -> source.action.text.text
                        }
                    }
                },
            )
        }
    }

    val okText = stringResource(R.string.action_ok)
    val cancelText = stringResource(R.string.action_cancel)
    val trayActions = message.trayButtons().map { button ->
        when (val source = button.source) {
            BottomBarButtonSource.Cancel -> TrayAction(cancelText, button.role) { act(null, -1) }
            is BottomBarButtonSource.Action -> {
                val action = source.action
                val title = if (action.text.text == OK_DESCRIPTOR && !action.isUser) okText else action.text.text
                TrayAction(
                    title = title,
                    role = button.role,
                    enabled = action.enabled,
                    testTag = action.testTag,
                    onDark = action.onDark,
                ) { act(action, selection(source.index, action)) }
            }
        }
    }
    val rows = message.optionRows
    val checkbox = message.checkbox

    TrayStack(
        flow = rememberTrayFlow(Unit),
        onClose = if (message.isDismissible && message.showClose) ({ act(null, -1) }) else null,
        actions = { trayActions },
        modifier = modifier,
        icon = { message.type.trayIcon },
        style = message.type.trayStyle,
    ) {
        TrayPage(
            title = message.title.ifEmpty { null },
            message = message.subtitle.ifEmpty { null },
            content = if (rows.isEmpty() && checkbox == null) null else {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(TrayMetrics.RowGap)) {
                        checkbox?.let { BottomBarCheckboxRow(it, message.id) }
                        rows.forEach { (index, action) ->
                            val content = action.content ?: return@forEach
                            TrayOptionRow(
                                onClick = { act(action, selection(index, action)) },
                                enabled = action.enabled,
                                modifier = action.testTag?.let { Modifier.testTag(it) } ?: Modifier,
                                content = content,
                            )
                        }
                    }
                }
            },
        )
    }
}

/**
 * The message's tick box, an M3 [Checkbox], and its label, the whole row toggling it on M3's
 * minimum target. Keyed on [messageId] so each message starts unchecked.
 */
@Composable
private fun BottomBarCheckboxRow(checkbox: BottomBarCheckbox, messageId: Long) {
    var checked by remember(messageId) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LocalMinimumInteractiveComponentSize.current)
            .testTag(BottomBarCheckboxTestTag)
            .toggleable(value = checked, role = Role.Checkbox) { value ->
                checked = value
                checkbox.onCheckedChange(value)
            },
        horizontalArrangement = Arrangement.spacedBy(CheckboxGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row is the target, so the box takes no click of its own.
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = CodeTheme.colors.textMain,
                uncheckedColor = CodeTheme.colors.textSecondary,
                checkmarkColor = CodeTheme.colors.backgroundSecondary,
            ),
        )
        Text(
            text = checkbox.label,
            style = MaterialTheme.typography.bodyMedium,
            color = CodeTheme.colors.textMain,
        )
    }
}

/** The tray checkbox row's test tag. */
const val BottomBarCheckboxTestTag = "bottom_bar_checkbox"

private val CheckboxGap = 12.dp
