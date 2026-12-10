package com.flipcash.app.auth.internal.accounts

import android.accounts.AccountManager
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.shared.authentication.R
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SystemAccountBytesTest {

    private val context = RuntimeEnvironment.getApplication()
    private val manager = AccountManager.get(context)
    private val accountType = context.getString(R.string.flipcash_account_type)
    private val bytes = SystemAccountBytes(context, TestDispatcherProvider(UnconfinedTestDispatcher()))

    private fun accounts() = manager.getAccountsByType(accountType).toList()

    @Test
    fun `reads empty when there is no account`() = runTest {
        assertContentEquals(ByteArray(0), bytes.read())
    }

    @Test
    fun `the first write adds the account with the list on it`() = runTest {
        val list = byteArrayOf(1, 2, 3)

        assertTrue(bytes.write(list))

        assertEquals(1, accounts().size)
        assertContentEquals(list, bytes.read())
    }

    @Test
    fun `a later write replaces the list on the same account`() = runTest {
        bytes.write(byteArrayOf(1, 2, 3))

        assertTrue(bytes.write(byteArrayOf(4, 5)))

        assertEquals(1, accounts().size)
        assertContentEquals(byteArrayOf(4, 5), bytes.read())
    }

    @Test
    fun `data that cannot be decoded reads as empty and is replaced by the next write`() = runTest {
        bytes.write(byteArrayOf(1, 2, 3))
        manager.setUserData(accounts().single(), "com.flipcash.account.list", "%%% not base64 %%%")

        assertContentEquals(ByteArray(0), bytes.read())

        bytes.write(byteArrayOf(7))
        assertContentEquals(byteArrayOf(7), bytes.read())
    }

    @Test
    fun `delete removes the account`() = runTest {
        bytes.write(byteArrayOf(1, 2, 3))

        bytes.delete()

        assertTrue(accounts().isEmpty())
        assertContentEquals(ByteArray(0), bytes.read())
    }
}
