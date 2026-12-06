package com.flipcash.app.auth.internal.credentials

import com.flipcash.app.auth.internal.accounts.BlockStoreAccountStore
import com.flipcash.app.auth.internal.accounts.BlockStoreBytes
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import com.getcode.utils.base58
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Spec A1: where the Access Key backup record is written, and that a backup is never undone. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PassphraseCredentialManagerAccessKeyBackupTest {

    private class FakeBlockStoreBytes : BlockStoreBytes {
        private var stored: ByteArray = ByteArray(0)
        override suspend fun read(): ByteArray = stored
        override suspend fun write(bytes: ByteArray): Boolean {
            stored = bytes
            return true
        }

        override suspend fun delete() {
            stored = ByteArray(0)
        }
    }

    private val userId: ID = List(32) { (it + 1).toByte() }
    private val owner = userId.base58

    private val accountController: AccountController = mockk(relaxed = true)
    private val userManager: UserManager = mockk(relaxed = true)

    private fun manager() = PassphraseCredentialManager(
        context = RuntimeEnvironment.getApplication(),
        accountController = accountController,
        userManager = userManager,
        accountStore = BlockStoreAccountStore(FakeBlockStoreBytes()),
        dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher()),
    )

    @Test
    fun `A1 - a Group Money account is created owing a backup`() = runTest {
        coEvery { accountController.createAccount() } returns Result.success(userId)
        val manager = manager()

        manager.createAccount(groupMoney = true)

        assertEquals(AccessKeyBackupRecord.Required, manager.readAccessKeyBackup(owner))
    }

    @Test
    fun `A1 - an account created outside Group Money stores nothing and reads as backed up`() = runTest {
        coEvery { accountController.createAccount() } returns Result.success(userId)
        val manager = manager()

        manager.createAccount(groupMoney = false)

        assertNull(manager.readAccessKeyBackup(owner))
    }

    @Test
    fun `A1 - a stored backup is never replaced by a requirement`() = runTest {
        coEvery { accountController.createAccount() } returns Result.success(userId)
        val manager = manager()
        manager.createAccount(groupMoney = true)

        manager.writeAccessKeyBackup(owner, AccessKeyBackupRecord.BackedUp)
        manager.writeAccessKeyBackup(owner, AccessKeyBackupRecord.RequiredFunded)

        assertEquals(AccessKeyBackupRecord.BackedUp, manager.readAccessKeyBackup(owner))
    }

    @Test
    fun `A1 - the debug overwrite puts a backed-up account back to owing`() = runTest {
        coEvery { accountController.createAccount() } returns Result.success(userId)
        val manager = manager()
        manager.createAccount(groupMoney = true)
        manager.writeAccessKeyBackup(owner, AccessKeyBackupRecord.BackedUp)

        manager.writeAccessKeyBackup(owner, AccessKeyBackupRecord.RequiredFunded, force = true)

        assertEquals(AccessKeyBackupRecord.RequiredFunded, manager.readAccessKeyBackup(owner))
    }
}
