package com.flipcash.app.messenger.internal.request

import com.flipcash.app.core.AppRoute
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.chat.RosterChange
import com.flipcash.services.models.chat.RosterPage
import com.flipcash.services.models.chat.RosterSummary
import com.flipcash.shared.chat.GroupRosters
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A pending DM proves itself with a common private group. The group's roster is judged when the
 * first message is sent, so a removal after the composer opened, whether or not the roster has been
 * read back yet, never starts the chat.
 */
class PendingDmRosterProofTest {

    private val viewer: ID = listOf(1)
    private val recipient: ID = listOf(2)
    private val group = ChatId(ByteArray(32) { 3 })
    private val summary = RosterSummary(memberCount = 2, version = 1)
    private val controller = mockk<ChatController>()
    private val rosters = GroupRosters(controller)

    private fun member(id: ID) = ChatMember(
        userId = id,
        userProfile = UserProfile(
            displayName = "user", socialAccounts = emptyList(), phoneNumber = null, email = null, userId = id,
        ),
        pointers = emptyList(),
        joinedAt = Instant.fromEpochSeconds(100L + id.single()),
        version = 100L + id.single(),
    )

    private fun roster(vararg ids: ID) {
        coEvery { controller.getRoster(group, any()) } returns
            Result.success(RosterPage(ids.map(::member), summary, null, hasMore = false))
    }

    private val dm = AppRoute.Messaging.PendingDm(
        recipient = recipient, recipientName = "Ted", rosterProof = group, draft = "Hey",
    )

    private class Starter : DmStarting {
        var calls = 0
        override suspend fun startDm(recipient: ID, rosterProof: ChatId, idempotencyKey: IdempotencyKey): Result<ChatId> {
            calls++
            return Result.success(ChatId(ByteArray(32) { 8 }))
        }
    }

    // -- the start --

    @Test
    fun `a refused proof starts nothing and reads as a failed start`() = runTest {
        val starter = Starter()
        val start = PendingDmStart(dm)

        assertNull(start.start(starter, proof = { _, _, _ -> false }, viewer = viewer))

        assertEquals(0, starter.calls)
        assertEquals(PendingDmStart.State.Failed, start.state.value)
    }

    @Test
    fun `a held proof starts the chat`() = runTest {
        val starter = Starter()
        val start = PendingDmStart(dm)

        assertNotNull(start.start(starter, proof = { _, _, _ -> true }, viewer = viewer))

        assertEquals(1, starter.calls)
        assertEquals(PendingDmStart.State.Started, start.state.value)
    }

    @Test
    fun `a proof with no signed-in viewer starts nothing`() = runTest {
        val starter = Starter()
        assertNull(PendingDmStart(dm).start(starter, proof = { _, _, _ -> true }, viewer = null))
        assertEquals(0, starter.calls)
    }

    @Test
    fun `a refused start can be retried once the roster holds again`() = runTest {
        val starter = Starter()
        var holds = false
        val start = PendingDmStart(dm)

        assertNull(start.start(starter, proof = { _, _, _ -> holds }, viewer = viewer))
        holds = true
        assertNotNull(start.start(starter, proof = { _, _, _ -> holds }, viewer = viewer))
        assertEquals(1, starter.calls)
    }

    // -- the proof read from the rosters --

    private fun proof(signedIn: ID? = viewer) = ConfirmedRosterProof(rosters) { signedIn }

    @Test
    fun `a roster that lists both people holds`() = runTest {
        roster(viewer, recipient)
        assertTrue(proof().holds(group, viewer, recipient))
    }

    @Test
    fun `a roster missing either person does not hold`() = runTest {
        roster(viewer)
        assertFalse(proof().holds(group, viewer, recipient))
        roster(recipient)
        rosters.load(group)
        assertFalse(proof().holds(group, viewer, recipient))
    }

    @Test
    fun `a different signed-in viewer does not hold`() = runTest {
        roster(viewer, recipient)
        assertFalse(proof(signedIn = listOf(9)).holds(group, viewer, recipient))
        assertFalse(proof(signedIn = null).holds(group, viewer, recipient))
    }

    @Test
    fun `a removal that has not been read back is read before it can authorize a start`() = runTest {
        roster(viewer, recipient)
        rosters.load(group).getOrThrow()
        // The recipient is removed: the stayers hear a count-only change, and the reread fails.
        coEvery { controller.getRoster(group, any()) } returns Result.failure(IllegalStateException("offline"))
        rosters.apply(group, listOf(RosterChange.MembershipChanged(RosterSummary(memberCount = 1, version = 2))))

        // The held list still shows the recipient, but it is no longer proof.
        assertTrue(rosters.state.value[group].orEmpty().any { it.userId == recipient })
        assertNull(rosters.confirmedRoster(group))
        assertFalse(proof().holds(group, viewer, recipient))

        // The server answers again, without the recipient.
        roster(viewer)
        assertFalse(proof().holds(group, viewer, recipient))
    }

    @Test
    fun `a roster that cannot be read does not hold`() = runTest {
        coEvery { controller.getRoster(group, any()) } returns Result.failure(IllegalStateException("offline"))
        assertFalse(proof().holds(group, viewer, recipient))
        coVerify { controller.getRoster(group, any()) }
    }

    @Test
    fun `a confirmed roster is used without another read`() = runTest {
        roster(viewer, recipient)
        rosters.load(group).getOrThrow()
        assertTrue(proof().holds(group, viewer, recipient))
        coVerify(exactly = 1) { controller.getRoster(group, any()) }
    }
}
