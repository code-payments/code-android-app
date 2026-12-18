package com.flipcash.app.messenger.internal.invites

import com.flipcash.app.core.chat.ChatStep
import com.getcode.navigation.Sheet
import com.getcode.navigation.core.CodeNavigator

/**
 * Takes Manage Invites off the stack once the viewer has lost `can_invite`, with whatever it
 * opened above it: a row's actions, the new link settings, a link being shared.
 *
 * A sheet on top is animated out by its scene first, which pops it; the list follows from there.
 * Nothing below the list is touched, and a stack that no longer holds it is left alone.
 */
internal fun CodeNavigator.leaveManageInvites() {
    val list = backStack.indexOfLast { it == ChatStep.ManageInvites }
    if (list < 0) return
    if (list < backStack.lastIndex && backStack.last() is Sheet) {
        pendingSheetDismiss = { popThroughManageInvites() }
    } else {
        popThroughManageInvites()
    }
}

private fun CodeNavigator.popThroughManageInvites() {
    // Looked up again: the user may have gone back from the list while the sheet was closing.
    val list = backStack.indexOfLast { it == ChatStep.ManageInvites }
    if (list < 0) return
    while (backStack.lastIndex > list) backStack.removeAt(backStack.lastIndex)
    navigateBack()
}
