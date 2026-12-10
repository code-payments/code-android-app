package com.flipcash.app.auth.internal.accounts

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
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
    @ApplicationContext context: Context,
    private val dispatchers: DispatcherProvider,
) : BlockStoreBytes {

    private val manager = AccountManager.get(context)
    private val accountType = context.getString(R.string.flipcash_account_type)

    override suspend fun read(): ByteArray? = call("read") {
        val account = account() ?: return@call ByteArray(0)
        manager.getUserData(account, KEY)
            ?.let { Base64.decode(it, Base64.NO_WRAP) }
            ?: ByteArray(0)
    }

    override suspend fun write(bytes: ByteArray): Boolean = call("write") {
        val account = account() ?: Account(ACCOUNT_NAME, accountType).also {
            check(manager.addAccountExplicitly(it, null, null)) { "addAccountExplicitly refused" }
        }
        manager.setUserData(account, KEY, Base64.encodeToString(bytes, Base64.NO_WRAP))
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
