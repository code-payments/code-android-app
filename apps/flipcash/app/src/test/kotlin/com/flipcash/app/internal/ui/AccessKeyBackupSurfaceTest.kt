package com.flipcash.app.internal.ui

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.extensions.returnToGroupsRoot
import com.flipcash.services.models.chat.ChatId
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccessKeyBackupSurfaceTest {

    private val chat = AppRoute.Messaging.Chat(
        identifier = ChatIdentifier.ByChatId(ChatId(ByteArray(32) { 1 })),
        jumpToMessageId = null,
    )

    private fun navigatorOn(vararg routes: NavKey) = CodeNavigator(
        backStack = NavBackStack(*routes),
        resultStore = EmptyCodeNavigator.resultStore,
        onRootReached = {},
    )

    @Test
    fun `an open chat is a route, not a presentation`() {
        val surface = accessKeyBackupSurface(listOf(AppRoute.Tabs.Chats, chat), isOverlayUp = false)

        assertFalse(surface.isGroupsRootIdle)
        // A foreground can present over it.
        assertFalse(surface.hasOpenPresentation)
    }

    @Test
    fun `the Groups root with nothing over it is idle`() {
        val surface = accessKeyBackupSurface(listOf(AppRoute.Tabs.Chats), isOverlayUp = false)

        assertTrue(surface.isGroupsRootIdle)
        assertFalse(surface.hasOpenPresentation)
    }

    @Test
    fun `a bill or a bar over the Groups root counts as a presentation`() {
        val surface = accessKeyBackupSurface(listOf(AppRoute.Tabs.Chats), isOverlayUp = true)

        assertTrue(surface.isGroupsRootIdle)
        assertTrue(surface.hasOpenPresentation)
    }

    @Test
    fun `a sheet counts as a presentation wherever it sits`() {
        val sheet = AppRoute.Main.Sheet(AppRoute.Tabs.Wallet)

        assertTrue(accessKeyBackupSurface(listOf(AppRoute.Tabs.Chats, sheet), false).hasOpenPresentation)
        assertTrue(accessKeyBackupSurface(listOf(AppRoute.Tabs.Chats, sheet, chat), false).hasOpenPresentation)
    }

    @Test
    fun `completing from an open chat pops back to the Groups root`() {
        val navigator = navigatorOn(AppRoute.Tabs.Chats, chat)

        navigator.returnToGroupsRoot()

        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats), navigator.backStack.toList())
    }

    @Test
    fun `completing from another tab lands on the Groups root`() {
        val navigator = navigatorOn(AppRoute.Tabs.Wallet)

        navigator.returnToGroupsRoot()

        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats), navigator.backStack.toList())
    }

    @Test
    fun `completing at the Groups root leaves the stack alone`() {
        val navigator = navigatorOn(AppRoute.Tabs.Chats)

        navigator.returnToGroupsRoot()

        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats), navigator.backStack.toList())
    }
}
