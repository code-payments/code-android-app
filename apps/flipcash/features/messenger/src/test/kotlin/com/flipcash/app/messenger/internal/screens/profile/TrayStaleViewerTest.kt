package com.flipcash.app.messenger.internal.screens.profile

import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals

/**
 * The tray's follow-up after an account change. The screen resolves the capsule from the viewer it
 * captured in composition and the lookup it last collected, and the sheet scene runs the follow-up
 * from a `finally`, so it still runs when a logout replaces the stack under the tray. Each test wires
 * the pieces the way the screen does and moves only the account. Each failed before the viewer was
 * read live and the lookup was tagged with its account: every one pushed a Chat for the old viewer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrayStaleViewerTest {
    private val viewerA: ID = listOf(10)
    private val viewerB: ID = listOf(11)
    private val member: ID = listOf(3)
    private val groupChat = ChatId(ByteArray(32) { 5 })
    private val dmWithA = ChatId(ByteArray(32) { 6 })
    private val dmWithB = ChatId(ByteArray(32) { 7 })
    private val sam = ChatParticipant.TipUser(member, UserProfile.Empty.copy(displayName = "Sam", userId = member))
    private val roster = listOf(viewerA, member).map { ChatMember(it, UserProfile.Empty.copy(userId = it), emptyList()) }

    /** The screen's lookup: a holder fed by the account-keyed lookup, each account with its own DM. */
    private inner class Lookup(scope: TestScope) {
        val accounts = MutableStateFlow<ID?>(viewerA)
        val holder = MutableStateFlow(TrayMemberLookup.unknown(member))
        val collector: Job = scope.backgroundScope.launch(StandardTestDispatcher(scope.testScheduler)) {
            trayMemberLookupForAccount(
                accountId = accounts,
                currentAccount = { accounts.value },
                memberId = member,
                isBlockedLocally = { flowOf(false) },
                readBlocked = { Result.success(false) },
                generateChatId = { if (accounts.value == viewerB) dmWithB else dmWithA },
                dmExists = { flowOf(true) },
            ).collect { holder.value = it }
        }
    }

    /** The screen's tap as account A, the follow-up held. The viewer is read from the account now. */
    private fun tapAsA(lookup: Lookup, pushed: MutableList<NavKey>): () -> Unit {
        fun ctaNow() = resolveTrayCta(
            TrayCtaInputs(
                viewerId = lookup.accounts.value,
                memberId = member,
                lookup = lookup.holder.value,
                groupChatId = groupChat,
                isPrivate = true,
                viewerIsMember = true,
                roster = roster,
                rosterFailed = false,
            ),
        )
        assertEquals(TrayCta.OpenDm(dmWithA), ctaNow())
        var followUp: (() -> Unit)? = null
        runTrayCta(
            held = false,
            tapped = ctaNow(),
            live = ::ctaNow,
            presentedTo = viewerA,
            viewer = { lookup.accounts.value },
            route = { trayCtaRoute(it, sam, ProfileOrigin.Chat, "Sam") },
            afterDismiss = { followUp = it },
            push = { pushed += it },
        )
        return followUp!!
    }

    @Test
    fun `a logout between the tap and the push opens nothing, though the tray stopped collecting`() = runTest {
        val lookup = Lookup(this)
        runCurrent()
        val pushed = mutableListOf<NavKey>()
        val followUp = tapAsA(lookup, pushed)

        // The logout clears the account and replaces the stack, which ends the tray's composition
        // and with it the collector. The sheet scene's `finally` still runs the follow-up.
        lookup.accounts.value = null
        lookup.collector.cancel()
        followUp()

        assertEquals(emptyList<NavKey>(), pushed)
    }

    @Test
    fun `an account change before the lookup restarts opens nothing for the old viewer`() = runTest {
        val lookup = Lookup(this)
        runCurrent()
        val pushed = mutableListOf<NavKey>()
        val followUp = tapAsA(lookup, pushed)

        // The dismissal ends before the collector has run again.
        lookup.accounts.value = null
        followUp()

        assertEquals(emptyList<NavKey>(), pushed)
    }

    @Test
    fun `an answer read for the new account is not the old viewer's Message`() = runTest {
        val lookup = Lookup(this)
        runCurrent()
        val pushed = mutableListOf<NavKey>()
        val followUp = tapAsA(lookup, pushed)

        // B signs in; the lookup restarts and answers for B while the screen still holds A.
        lookup.accounts.value = viewerB
        runCurrent()
        followUp()

        assertEquals(emptyList<NavKey>(), pushed)
    }

    @Test
    fun `a tap after the account changed does not use the old account's answer`() = runTest {
        val lookup = Lookup(this)
        runCurrent()
        val answeredForA = lookup.holder.value
        assertEquals(viewerA, answeredForA.viewerId)

        // B is signed in, the lookup has not restarted yet, and the holder still has A's answer.
        lookup.accounts.value = viewerB
        val capsule = resolveTrayCta(
            TrayCtaInputs(viewerB, member, answeredForA, groupChat, true, true, roster, false),
        )

        assertEquals(TrayCta.ViewProfile, capsule)
    }

    @Test
    fun `the follow-up runs for the account that tapped`() = runTest {
        val lookup = Lookup(this)
        runCurrent()
        val pushed = mutableListOf<NavKey>()
        val followUp = tapAsA(lookup, pushed)

        followUp()

        assertEquals(listOf<NavKey>(trayCtaRoute(TrayCta.OpenDm(dmWithA), sam, ProfileOrigin.Chat, "Sam")), pushed)
    }

    @Test
    fun `a signed-out tap holds nothing`() {
        var scheduled = false
        val held = runTrayCta(
            held = false,
            tapped = TrayCta.ViewProfile,
            live = { TrayCta.ViewProfile },
            presentedTo = viewerA,
            viewer = { null },
            route = { trayCtaRoute(it, sam, ProfileOrigin.Chat, "Sam") },
            afterDismiss = { scheduled = true },
            push = {},
        )

        assertEquals(false, held)
        assertEquals(false, scheduled)
    }
}
