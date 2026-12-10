package com.getcode.ui.components.bars

import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager.BottomBarButtonStyle
import com.getcode.manager.BottomBarManager.BottomBarMessage
import com.getcode.manager.BottomBarManager.BottomBarMessageType
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayIcon
import com.getcode.ui.components.tray.TrayStyle

/** What one of a message's tray buttons stands for: one of its actions, or its Cancel. */
internal sealed interface BottomBarButtonSource {
    /** The message's action at [index] in its `actions`. */
    data class Action(val index: Int, val action: BottomBarAction) : BottomBarButtonSource

    /** The Cancel that `showCancel` adds. */
    data object Cancel : BottomBarButtonSource
}

/** One of a message's tray buttons: its [role] in the tray's action bar and what it stands for. */
internal data class BottomBarTrayButton(val role: TrayAction.Role, val source: BottomBarButtonSource)

/** The tray tone a message draws in: errors and destructive alerts red, success, else standard. */
internal val BottomBarMessageType.trayStyle: TrayStyle
    get() = when (this) {
        BottomBarMessageType.ERROR,
        BottomBarMessageType.DESTRUCTIVE -> TrayStyle.Error
        BottomBarMessageType.SUCCESS -> TrayStyle.Success
        BottomBarMessageType.INFO,
        BottomBarMessageType.DEFAULT,
        BottomBarMessageType.WARNING -> TrayStyle.Standard
    }

/** The mark a message's tray shows: iOS's dialog tray has one for errors and successes only. */
internal val BottomBarMessageType.trayIcon: TrayIcon?
    get() = when (trayStyle) {
        TrayStyle.Error -> TrayIcon.Destructive
        TrayStyle.Success -> TrayIcon.Success
        TrayStyle.Standard -> null
    }

/** The message's actions with a custom body (`BottomBarAction.content`): drawn as option rows. */
internal val BottomBarMessage.optionRows: List<IndexedValue<BottomBarAction>>
    get() = actions.withIndex().filter { it.value.content != null }

/**
 * The message's titled actions, then its Cancel, as at most two tray buttons, left to right.
 *
 * - A `Filled` action is the primary; in a destructive message it is the destructive capsule,
 *   unless it is the tray's only button (the red dialog's OK, not a warning). An error's action is
 *   a way out of the failure, so it stays the primary, as iOS's standard action does.
 * - Every other style, and Cancel, is the secondary.
 * - A tray's only button is the primary, unless option rows carry the tray's choices.
 * - Two buttons never share a place: two secondaries make the first listed the primary, and two
 *   primaries make the second the secondary, as the old stack listed the leading action first.
 * - Past two, see [buttonSources]; [droppedButtons] names what is left out.
 */
internal fun BottomBarMessage.trayButtons(): List<BottomBarTrayButton> {
    val sources = buttonSources()
    val warns = type == BottomBarMessageType.DESTRUCTIVE
    val buttons = sources.map { source ->
        val role = when (source) {
            BottomBarButtonSource.Cancel -> TrayAction.Role.Secondary
            is BottomBarButtonSource.Action -> when (source.action.style) {
                BottomBarButtonStyle.Filled ->
                    if (warns && sources.size > 1) TrayAction.Role.Destructive else TrayAction.Role.Primary
                BottomBarButtonStyle.Filled50,
                BottomBarButtonStyle.Outlined,
                BottomBarButtonStyle.Text -> TrayAction.Role.Secondary
            }
        }
        BottomBarTrayButton(role, source)
    }
    return when (buttons.size) {
        1 -> if (optionRows.isEmpty()) listOf(buttons[0].copy(role = TrayAction.Role.Primary)) else buttons
        2 -> {
            val (first, second) = buttons
            when {
                first.role.leads != second.role.leads -> buttons
                first.role == TrayAction.Role.Secondary -> listOf(first.copy(role = TrayAction.Role.Primary), second)
                else -> listOf(first, second.copy(role = TrayAction.Role.Secondary))
            }
        }
        else -> buttons
    }
}

/**
 * The titled actions and Cancel the tray shows, at most two, in the message's order.
 *
 * Past two, a dismissible tray drops its Cancel first, as its X closes it too, then any action after
 * the second. An undismissable tray has no X, so it keeps its Cancel as the way out and drops the
 * actions after the first.
 */
internal fun BottomBarMessage.buttonSources(): List<BottomBarButtonSource> {
    val all = buttonCandidates()
    if (all.size <= MAX_BUTTONS) return all
    val cancel = all.lastOrNull() as? BottomBarButtonSource.Cancel
    return when {
        cancel == null || isDismissible -> (all - BottomBarButtonSource.Cancel).take(MAX_BUTTONS)
        else -> all.take(MAX_BUTTONS - 1) + cancel
    }
}

/** The titled actions and Cancel the tray leaves out because it shows at most two buttons. */
internal fun BottomBarMessage.droppedButtons(): List<BottomBarButtonSource> {
    val kept = buttonSources().toSet()
    return buttonCandidates().filterNot { it in kept }
}

private fun BottomBarMessage.buttonCandidates(): List<BottomBarButtonSource> {
    val titled = actions.withIndex()
        .filter { it.value.content == null }
        .map { BottomBarButtonSource.Action(it.index, it.value) }
    return titled + listOfNotNull(BottomBarButtonSource.Cancel.takeIf { showCancel })
}

/** Whether the role takes the tray's leading (right-hand) place. */
private val TrayAction.Role.leads: Boolean
    get() = when (this) {
        TrayAction.Role.Primary, TrayAction.Role.Destructive, TrayAction.Role.Swipe -> true
        TrayAction.Role.Secondary -> false
    }

private const val MAX_BUTTONS = 2
