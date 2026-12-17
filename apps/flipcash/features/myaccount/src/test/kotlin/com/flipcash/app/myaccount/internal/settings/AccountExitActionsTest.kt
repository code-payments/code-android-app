package com.flipcash.app.myaccount.internal.settings

import com.flipcash.app.auth.AuthManager
import com.flipcash.core.R
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AccountExitActionsTest {

    private val authManager = mockk<AuthManager>(relaxed = true)
    private val resources = FakeResourceHelper()
    private var loggedOut = 0
    private var deleted = 0

    private fun TestScope.actions() = AccountExitActions(
        authManager = authManager,
        resources = resources,
        scope = this,
        onLoggedOut = { loggedOut++ },
        onAccountDeleted = { deleted++ },
    )

    @After
    fun tearDown() = BottomBarManager.clear()

    @Test
    fun `log out confirm shows the shipped title and body with one action`() = runTest {
        actions().confirmLogOut()
        val message = BottomBarManager.messages.value.last()
        assertEquals(resources.getString(R.string.prompt_title_logOutConfirm), message.title)
        assertEquals(resources.getString(R.string.prompt_description_logOutConfirm), message.subtitle)
        assertEquals(
            listOf(resources.getString(R.string.action_logout)),
            message.actions.map { it.text.text },
        )
        assertTrue(message.showCancel)
    }

    @Test
    fun `delete confirm shows the shipped title and body with one destructive button`() = runTest {
        actions().confirmDeleteAccount()
        val message = BottomBarManager.messages.value.last()
        assertEquals(resources.getString(R.string.prompt_title_deleteAccount), message.title)
        assertEquals(resources.getString(R.string.prompt_description_deleteAccount), message.subtitle)
        assertEquals(
            listOf(resources.getString(R.string.action_permanentlyDeleteAccount)),
            message.actions.map { it.text.text },
        )
        assertTrue(message.showCancel)
    }

    @Test
    fun `delete runs the shipped delete and leaves`() = runTest {
        coEvery { authManager.deleteAndLogout() } returns Result.success(Unit)
        actions().deleteAccount()
        advanceUntilIdle()
        coVerify(exactly = 1) { authManager.deleteAndLogout() }
        coVerify(exactly = 0) { authManager.logout() }
        assertEquals(1, deleted)
    }

    @Test
    fun `a second log out confirm while one runs logs out once`() = runTest {
        coEvery { authManager.logout() } returns Result.success(Unit)
        val actions = actions()
        actions.logOut()
        actions.logOut()
        advanceUntilIdle()
        coVerify(exactly = 1) { authManager.logout() }
        assertEquals(1, loggedOut)
    }

    @Test
    fun `a failed log out re-arms the confirm`() = runTest {
        coEvery { authManager.logout() } returnsMany listOf(
            Result.failure(IllegalStateException("offline")),
            Result.success(Unit),
        )
        val actions = actions()
        actions.logOut()
        advanceUntilIdle()
        assertEquals(0, loggedOut)

        actions.logOut()
        advanceUntilIdle()
        coVerify(exactly = 2) { authManager.logout() }
        assertEquals(1, loggedOut)
    }
}
