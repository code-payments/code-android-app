package com.flipcash.app.messenger.internal.screens.profile

import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.extensions.navigateAll
import com.flipcash.app.core.extensions.returnToGroupsRoot
import com.getcode.navigation.core.CodeNavigator

/**
 * Where leaving a private group from its Group Info ends: the chat list, whatever was under the
 * page. A page inside a sheet asks the navigator that owns the sheet, so the sheet goes too;
 * otherwise the root's stack is taken back to Groups.
 */
internal fun landAfterPrivateLeave(navigator: CodeNavigator, sheetNavigator: CodeNavigator?) {
    if (sheetNavigator != null) {
        sheetNavigator.navigateAll(listOf(AppRoute.Tabs.Chats))
    } else {
        navigator.rootNavigator.returnToGroupsRoot()
    }
}
