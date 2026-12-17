package com.flipcash.app.messenger.internal.invites

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.chat.ChatStep
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Manage Invites leaving the chat flow's stack once the viewer has lost `can_invite`. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ManageInvitesExitTest {

    private var rootReached = 0

    private fun navigator(vararg entries: NavKey): CodeNavigator {
        val backStack = NavBackStack<NavKey>(entries.first())
        entries.drop(1).forEach { backStack.add(it) }
        return CodeNavigator(
            backStack = backStack,
            resultStore = EmptyCodeNavigator.resultStore,
            onRootReached = { rootReached++ },
        )
    }

    private val beneath = listOf<NavKey>(ChatStep.Conversation, ChatStep.GroupProfile)

    /** What the sheet scene does once its sheet has animated out: pop the entry, then run what was left for it. */
    private fun CodeNavigator.settleSheet(pop: Int = 1) {
        val after = assertNotNull(pendingSheetDismiss, "the sheet is animated out, not pulled")
        repeat(pop) { backStack.removeAt(backStack.lastIndex) }
        pendingSheetDismiss = null
        after()
    }

    @Test
    fun `a sheet opened from the list goes first and takes the list with it`() {
        val sheets = listOf<NavKey>(
            ChatStep.InviteLinkActions("0a"),
            ChatStep.ShareInviteLink("0a"),
            ChatStep.NewInviteLink,
        )
        for (sheet in sheets) {
            val nav = navigator(ChatStep.Conversation, ChatStep.GroupProfile, ChatStep.ManageInvites, sheet)

            nav.leaveManageInvites()
            // Nothing is pulled from under a sheet still on screen.
            assertEquals(beneath + ChatStep.ManageInvites + sheet, nav.backStack.toList())

            nav.settleSheet()
            assertEquals(beneath, nav.backStack.toList(), "after $sheet")
            assertNull(nav.pendingSheetDismiss)
        }
        assertEquals(0, rootReached)
    }

    @Test
    fun `with nothing above it only the list goes, and no later sheet is touched`() {
        val nav = navigator(ChatStep.Conversation, ChatStep.GroupProfile, ChatStep.ManageInvites)

        nav.leaveManageInvites()

        assertEquals(beneath, nav.backStack.toList())
        assertNull(nav.pendingSheetDismiss)
    }

    @Test
    fun `a stack that does not hold the list is left alone`() {
        val stack = beneath + ChatStep.InviteHost
        val nav = navigator(*stack.toTypedArray())

        nav.leaveManageInvites()

        assertEquals(stack, nav.backStack.toList())
        assertNull(nav.pendingSheetDismiss)
    }

    @Test
    fun `a list the user already left takes nothing else with it`() {
        val nav = navigator(ChatStep.Conversation, ChatStep.GroupProfile, ChatStep.ManageInvites, ChatStep.NewInviteLink)
        nav.leaveManageInvites()

        // The user closed the sheet and went back from the list while it was animating out.
        nav.settleSheet(pop = 2)

        assertEquals(beneath, nav.backStack.toList())
        assertEquals(0, rootReached)
    }
}
