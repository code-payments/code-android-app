package com.flipcash.app.myaccount.internal.settings

import com.flipcash.app.auth.AuthManager
import com.flipcash.core.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The Log Out and Delete Account confirmations and what their confirm buttons do. A confirm that
 * arrives while one is running is dropped, so a double tap logs out once; a failure re-arms it.
 */
internal class AccountExitActions(
    private val authManager: AuthManager,
    private val resources: ResourceHelper,
    private val scope: CoroutineScope,
    private val onLoggedOut: () -> Unit,
    private val onAccountDeleted: () -> Unit,
    private val dismissDelay: Duration = 150.milliseconds,
) {
    private val inFlight = AtomicBoolean(false)

    fun confirmLogOut() {
        BottomBarManager.showAlert(
            title = resources.getString(R.string.prompt_title_logOutConfirm),
            message = resources.getString(R.string.prompt_description_logOutConfirm),
            actions = listOf(BottomBarAction(resources.getString(R.string.action_logout)) { logOut() }),
            showCancel = true,
        )
    }

    /** The shipped title and body; only the button reads Permanently Delete Account (D32). */
    fun confirmDeleteAccount() {
        BottomBarManager.showAlert(
            title = resources.getString(R.string.prompt_title_deleteAccount),
            message = resources.getString(R.string.prompt_description_deleteAccount),
            actions = listOf(
                BottomBarAction(resources.getString(R.string.action_permanentlyDeleteAccount)) { deleteAccount() },
            ),
            showCancel = true,
        )
    }

    /** What the Log Out confirm button runs. */
    fun logOut() = runOnce(
        action = { authManager.logout() },
        onSuccess = onLoggedOut,
        errorTitle = R.string.error_title_failedToLogOut,
        errorMessage = R.string.error_description_failedToLogOut,
    )

    /** What the Delete Account confirm button runs: the shipped [AuthManager.deleteAndLogout]. */
    fun deleteAccount() = runOnce(
        action = { authManager.deleteAndLogout() },
        onSuccess = onAccountDeleted,
        errorTitle = R.string.error_title_failedToDeleteAccount,
        errorMessage = R.string.error_description_failedToDeleteAccount,
    )

    private fun runOnce(
        action: suspend () -> Result<Unit>,
        onSuccess: () -> Unit,
        errorTitle: Int,
        errorMessage: Int,
    ) {
        if (!inFlight.compareAndSet(false, true)) return
        scope.launch {
            delay(dismissDelay) // let the tray finish dismissing
            action()
                .onSuccess { onSuccess() }
                .onFailure {
                    inFlight.set(false)
                    BottomBarManager.showError(
                        title = resources.getString(errorTitle),
                        message = resources.getString(errorMessage),
                    )
                }
        }
    }
}
