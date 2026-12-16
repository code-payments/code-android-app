package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.flipcash.app.core.AppRoute
import com.flipcash.app.messenger.internal.PrivateLeave
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import com.flipcash.app.core.extensions.navigateAll
import com.flipcash.app.core.extensions.returnToGroupsRoot
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.scenes.LocalSheetNavigator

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

/**
 * Lands a confirmed private leave. Composed by the chat flow rather than by Group Info, so the
 * answer is acted on whichever step is on top when it arrives.
 */
@Composable
internal fun PrivateLeaveLandingEffect(privateLeave: Flow<PrivateLeave?>) {
    val navigator = LocalCodeNavigator.current
    val sheetNavigator = LocalSheetNavigator.current
    LaunchedEffect(privateLeave) {
        privateLeave.first { it == PrivateLeave.Succeeded }
        landAfterPrivateLeave(navigator, sheetNavigator)
    }
}
