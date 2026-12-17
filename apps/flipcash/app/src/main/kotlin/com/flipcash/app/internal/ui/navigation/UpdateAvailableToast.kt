package com.flipcash.app.internal.ui.navigation

import androidx.compose.material.SnackbarDuration
import androidx.compose.material.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.navigation.NavBarButton
import com.flipcash.app.core.navigation.asNavBarTab
import com.flipcash.app.internal.ui.AppNavigationBarVisibility
import com.flipcash.app.updates.LocalAppUpdater
import com.flipcash.app.updates.showUpdateToast
import com.flipcash.core.R
import com.getcode.navigation.Sheet
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.utils.lifecycle.RepeatOnLifecycle
import com.getcode.ui.components.toast.FloatingToastHostState
import kotlinx.coroutines.flow.filter
import com.flipcash.app.updates.UpdateToastScene
import com.flipcash.app.updates.awaitOneTimeToast
import com.flipcash.app.updates.readyToastAllowed
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.launch

/** The tab homes the update toast may show on. Never the scanner, and not the You tab. */
private val updateToastTabs = setOf(NavBarButton.Chats, NavBarButton.Wallet)

/** A route pushed over a tab home: a chat, a wallet detail. Not a sheet, and not a tab home. */
private fun Any?.isPushedRoute(): Boolean =
    this is AppRoute && this !is Sheet && asNavBarTab() == null

/**
 * A route that shows the version card, with its own Update and Restart: Settings, and You, whether
 * pushed from the Money avatar or opened as the classic shell's You tab. No update toast shows over
 * one, and one already up goes away when it opens.
 */
internal fun Any?.carriesVersionCard(): Boolean =
    this is AppRoute.Menu.Settings || this is AppRoute.Menu.OwnProfile || this is AppRoute.Tabs.Menu

/** The top of the back stack, and the one before it, numbered so a repeat isn't a new arrival. */
private data class RouteChange(val previous: Any?, val current: Any?, val sequence: Int)

/**
 * The one-time "New version available" toast on the Chats and Wallet homes, and the "Update ready"
 * toast once Play has downloaded the update. Asks Play for an optional update on every resume.
 *
 * The toast shows 1s after the user comes back to one of those homes from a screen pushed over it,
 * or after 3s spent on one, and only while nothing covers the app. Closing a sheet is not coming
 * back. A chat shows the same toast on its own (MessengerScreen); whichever comes first marks the
 * version seen.
 */
@Composable
internal fun UpdateAvailableToast(
    navigator: CodeNavigator,
    barVisibility: AppNavigationBarVisibility,
    toasts: FloatingToastHostState,
) {
    val updater = LocalAppUpdater.current
    val message = stringResource(R.string.title_newVersionAvailable)
    val update = stringResource(R.string.action_update)
    val ready = stringResource(R.string.title_updateReady)
    val restart = stringResource(R.string.action_restart)

    RepeatOnLifecycle(targetState = Lifecycle.State.RESUMED) {
        updater.checkForOptionalUpdate()
    }

    RepeatOnLifecycle(targetState = Lifecycle.State.STARTED) {
        val routes = snapshotFlow { navigator.currentRouteKey }
            .runningFold(RouteChange(previous = null, current = null, sequence = -1)) { last, key ->
                RouteChange(previous = last.current, current = key, sequence = last.sequence + 1)
            }
        val onHome = snapshotFlow {
            barVisibility.selectedTab in updateToastTabs &&
                barVisibility.shown &&
                !barVisibility.coversToast
        }
        val onSettings = snapshotFlow { navigator.currentRouteKey.carriesVersionCard() }
        var handled = -1
        launch {
            combine(routes, combine(onHome, onSettings, ::UpdateToastScene), updater.updateToast) { route, scene, toast ->
                Triple(route, scene, toast)
            }.collectLatest { (route, scene, toast) ->
                val cameBack = route.sequence != handled && route.previous.isPushedRoute()
                handled = route.sequence
                awaitOneTimeToast(toast, scene, cameBack) { shownFor ->
                    // Outside collectLatest: marking the version seen re-emits, which would take the
                    // toast straight back down.
                    this@RepeatOnLifecycle.launch {
                        updater.showUpdateToast(toasts, shownFor, message = message, actionLabel = update)
                    }
                }
            }
        }

        // A toast already up when Settings opens goes away. Once shown it stays seen.
        launch {
            onSettings.filter { it }.collect { toasts.current?.dismiss() }
        }

        launch {
            // Settings carries its own pinned "Restart" card, so the toast would sit on top of it.
            readyToastAllowed(
                downloaded = updater.updateDownloaded,
                covered = snapshotFlow { barVisibility.coversToast },
                onSettings = onSettings,
            ).collectLatest { showReady ->
                if (!showReady) return@collectLatest
                val result = toasts.show(
                    message = ready,
                    actionLabel = restart,
                    duration = SnackbarDuration.Indefinite,
                )
                if (result == SnackbarResult.ActionPerformed) updater.completeUpdate()
            }
        }
    }
}
