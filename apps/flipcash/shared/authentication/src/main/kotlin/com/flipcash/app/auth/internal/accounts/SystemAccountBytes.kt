package com.flipcash.app.auth.internal.accounts

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.os.Bundle
import android.util.Base64
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.shared.authentication.R
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the blob as user data on one system account the app authenticates for.
 *
 * The system keeps accounts in its own database, so they survive Settings' Clear storage, which
 * deletes Block Store's entry. They do not survive uninstall and are never backed up; Block Store
 * covers that case. The app's authenticator service (declared in the app module) is what lets
 * this app own the account type.
 *
 * The account shows in Settings › Accounts. Removing it there costs only this copy of the list.
 */
@Singleton
internal class SystemAccountBytes @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) : BlockStoreBytes {

    private val manager = AccountManager.get(context)

    // Read on first use, not at injection: a Robolectric graph without the app's resources
    // (AndroidWiringTest) constructs this class but never calls it.
    private val accountType by lazy { context.getString(R.string.flipcash_account_type) }

    override suspend fun read(): ByteArray? = call("read") {
        val account = account() ?: return@call ByteArray(0)
        val stored = manager.getUserData(account, KEY) ?: return@call ByteArray(0)
        // Unreadable data reads as empty so the next write replaces it. Reading it as a failure
        // would keep the store from ever being written again.
        runCatching { Base64.decode(stored, Base64.NO_WRAP) }.getOrElse { ByteArray(0) }
    }

    override suspend fun write(bytes: ByteArray): Boolean = call("write") {
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val account = account()
        if (account == null) {
            // The list goes in with the account, so a new account never exists without it.
            val userData = Bundle().apply { putString(KEY, encoded) }
            check(manager.addAccountExplicitly(Account(ACCOUNT_NAME, accountType), null, userData)) {
                "addAccountExplicitly refused"
            }
        } else {
            manager.setUserData(account, KEY, encoded)
        }
        true
    } ?: false

    override suspend fun delete() {
        call("delete") { account()?.let(manager::removeAccountExplicitly) ?: false }
    }

    private fun account(): Account? = manager.getAccountsByType(accountType).firstOrNull()

    /** AccountManager calls are blocking binder calls into the system's account database. */
    private suspend fun <T : Any> call(operation: String, block: () -> T): T? =
        withContext(dispatchers.IO) {
            runCatching(block).getOrElse { error ->
                currentCoroutineContext().ensureActive()
                if (error is SecurityException) {
                    // The system won't take this copy right now: its authenticator registry can
                    // lack our type early in a cold start, or an OEM can restrict accounts. Block
                    // Store still holds the list, so this is not an error worth reporting; the
                    // cause stays out of `trace` because any `error` it gets goes to Bugsnag.
                    trace(
                        tag = TAG,
                        message = "System account $operation refused: ${error.message}",
                        type = TraceType.Process,
                    )
                    return@getOrElse null
                }
                trace(
                    tag = TAG,
                    message = "System account $operation failed",
                    error = error,
                    type = TraceType.Error,
                )
                null
            }
        }

    private companion object {
        const val TAG = "SystemAccount"
        const val ACCOUNT_NAME = "Flipcash"
        const val KEY = "com.flipcash.account.list"
    }
}
