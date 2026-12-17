package com.flipcash.app.messenger.internal.invites

import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.ViewerSlice
import com.flipcash.services.chat.ChatKeySource
import com.flipcash.services.chat.GroupKeySource
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteAccess
import com.getcode.chatcipher.InviteCipher
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import kotlin.time.Instant

/**
 * `can_invite` across viewer state versions: the chat's state as its screens hold it, over the
 * real [HostInvites] and a scripted `GetChat`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InviteRevisionTest {

    private val chatId = ChatId(ByteArray(32) { 5 })
    private val chatController = mockk<ChatController>()
    private val hostInvites =
        HostInvites(chatController, mockk<GroupKeySource>(), mockk<ChatKeySource>(), mockk<InviteCipher>())
    private val subject by lazy { InviteHostViewModel(hostInvites, mockk(relaxed = true)) }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewer(version: Long, canInvite: Boolean) =
        ViewerState(version = version, permissions = ViewerState.Permissions(canInvite = canInvite))

    /** The chat as its screens hold it: by default a private group the viewer has joined. */
    private fun chatState(
        version: Long,
        canInvite: Boolean,
        isPrivate: Boolean = true,
        isMember: Boolean? = true,
    ) = ChatViewModel.State(
        chatId = chatId,
        subject = ChatSubject.Group(
            chatId = chatId,
            groupTitle = "Group",
            picture = null,
            memberCount = 3,
            rules = null,
            isMember = isMember,
            isPrivate = isPrivate,
        ),
        viewer = ViewerSlice(viewerState = viewer(version, canInvite)),
    )

    private fun chat(version: Long, canInvite: Boolean) = ChatMetadata(
        chatId = chatId,
        type = ChatType.GROUP,
        members = emptyList(),
        lastMessage = null,
        lastActivity = Instant.fromEpochSeconds(1_800_000_000),
        viewerState = viewer(version, canInvite),
    )

    private fun serverSays(version: Long, canInvite: Boolean) {
        coEvery { chatController.getChat(chatId, any()) } returns Result.success(chat(version, canInvite))
    }

    /** GetChat calls that answer only when the test says, in the order they were made. */
    private fun heldGetChats(): ArrayDeque<CompletableDeferred<Result<ChatMetadata>>> {
        val calls = ArrayDeque<CompletableDeferred<Result<ChatMetadata>>>()
        coEvery { chatController.getChat(chatId, any()) } coAnswers {
            CompletableDeferred<Result<ChatMetadata>>().also { calls += it }.await()
        }
        return calls
    }

    @Test
    fun `a grant read over a cached no ends at the next state that says no`() {
        // The stored row is behind: no at version 3, while the server already grants at 5.
        val before = chatState(version = 3, canInvite = false)
        serverSays(version = 5, canInvite = true)
        subject.resolveAccess(before.inviteAccessKey())
        assertTrue(subject.isAuthorized(before.inviteAccessKey()))
        assertTrue(subject.grantsNow(before))

        // The grant is taken away. The row moves to version 6 and says no, as it did at 3.
        val after = chatState(version = 6, canInvite = false)

        assertFalse(subject.isAuthorized(after.inviteAccessKey()))
        assertFalse(inviteAuthorized(after.inviteAccessKey(), subject.answeredFor.value, subject.access.value))
        assertFalse(subject.grantsNow(after))
        // Nothing new was asked: the state alone ended it.
        coVerify(exactly = 1) { chatController.getChat(chatId, any()) }
    }

    @Test
    fun `a yes read before the state it was asked for does not grant`() {
        val state = chatState(version = 6, canInvite = false)
        serverSays(version = 5, canInvite = true)

        subject.resolveAccess(state.inviteAccessKey())

        assertFalse(subject.isAuthorized(state.inviteAccessKey()))
        assertNull(subject.answeredFor.value)
        assertFalse(subject.grantsNow(state))
    }

    @Test
    fun `an older yes that lands after the revoke does not bring the invite links back`() {
        val calls = heldGetChats()
        subject.refresh(chatId)
        subject.refresh(chatId)

        calls[1].complete(Result.success(chat(version = 6, canInvite = false)))
        calls[0].complete(Result.success(chat(version = 5, canInvite = true)))

        assertEquals(InviteAccess(allowed = false, version = 6), subject.access.value[chatId])
        assertFalse(subject.grantsNow(chatState(version = 6, canInvite = false)))
        // The stored row can still be at the grant: the answer is newer, and it says no.
        assertFalse(subject.grantsNow(chatState(version = 5, canInvite = true)))
        assertFalse(subject.mayShareInviteLink(chatId, viewer(version = 5, canInvite = true)))
    }

    @Test
    fun `a manager keeps the invite links as their state moves on`() {
        val state = chatState(version = 5, canInvite = true)
        serverSays(version = 5, canInvite = true)
        subject.resolveAccess(state.inviteAccessKey())
        assertTrue(subject.isAuthorized(state.inviteAccessKey()))

        // A mute changes the version and nothing about inviting. The re-check has not answered.
        val muted = chatState(version = 7, canInvite = true)
        coEvery { chatController.getChat(chatId, any()) } coAnswers { awaitCancellation() }
        assertTrue(subject.isAuthorized(muted.inviteAccessKey()))
        subject.resolveAccess(muted.inviteAccessKey())

        assertTrue(subject.isAuthorized(muted.inviteAccessKey()))
        assertTrue(subject.grantsNow(muted))
        assertTrue(subject.mayShareInviteLink(chatId, muted.viewerState))
    }

    @Test
    fun `the chat's own Invite People drops the invite link only on a known no`() {
        val manager = viewer(version = 5, canInvite = true)
        assertTrue("nothing asked yet", subject.mayShareInviteLink(chatId, manager))

        serverSays(version = 5, canInvite = true)
        subject.refresh(chatId)
        assertTrue(subject.mayShareInviteLink(chatId, manager))

        // A call was refused at this state.
        hostInvites.revokeAccess(chatId, viewerVersion = 5)
        assertFalse(subject.mayShareInviteLink(chatId, manager))
        // A newer state that grants is tried again; the server still has the last word.
        assertTrue(subject.mayShareInviteLink(chatId, viewer(version = 7, canInvite = true)))

        assertFalse(subject.mayShareInviteLink(chatId, viewer(version = 7, canInvite = false)))
        assertFalse(subject.mayShareInviteLink(chatId, null))
        assertFalse(subject.mayShareInviteLink(null, manager))
    }

    @Test
    fun `invite links stay out of public groups, pending members and groups not joined`() {
        serverSays(version = 5, canInvite = true)
        subject.refresh(chatId)

        assertNull(chatState(version = 5, canInvite = true, isPrivate = false).inviteAccessKey())
        assertNull(chatState(version = 5, canInvite = true, isMember = false).inviteAccessKey())
        assertNull(chatState(version = 5, canInvite = true, isMember = null).inviteAccessKey())
        assertFalse(subject.isAuthorized(null))
    }

    @Test
    fun `an open screen hears of the revoke from the state alone`() = runTest(UnconfinedTestDispatcher()) {
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }

        // Cached no at 3, nothing asked yet: the watch asks, and the server grants at 5.
        serverSays(version = 5, canInvite = true)
        watch.bind(chatState(version = 3, canInvite = false).inviteAccessKey())
        assertFalse(watch.denied)
        // The row catches up, then the grant is taken away at 6.
        watch.bind(chatState(version = 5, canInvite = true).inviteAccessKey())
        assertEquals(0, lost)

        watch.bind(chatState(version = 6, canInvite = false).inviteAccessKey())

        assertTrue(watch.denied)
        assertEquals(1, lost)
        coVerify(exactly = 1) { chatController.getChat(chatId, any()) }
    }

    @Test
    fun `an open screen hears of a refusal made anywhere`() = runTest(UnconfinedTestDispatcher()) {
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }
        serverSays(version = 5, canInvite = true)
        watch.bind(chatState(version = 5, canInvite = true).inviteAccessKey())
        assertEquals(0, lost)

        // Another screen's call came back `DENIED`.
        hostInvites.revokeAccess(chatId, viewerVersion = 5)

        assertTrue(watch.denied)
        assertEquals(1, lost)
    }

    @Test
    fun `a refused call with nothing asked yet ends the invite link at the stored grant`() {
        val manager = viewer(version = 5, canInvite = true)
        assertTrue("nothing asked yet", subject.mayShareInviteLink(chatId, manager))

        // The list came back `DENIED` under a screen holding this state.
        hostInvites.revokeAccess(chatId, viewerVersion = 5)

        assertFalse(subject.mayShareInviteLink(chatId, manager))
        assertFalse(subject.grantsNow(chatState(version = 5, canInvite = true)))
        // A newer state that grants is tried again; the server still has the last word.
        assertTrue(subject.mayShareInviteLink(chatId, viewer(version = 7, canInvite = true)))
        serverSays(version = 7, canInvite = true)
        subject.refresh(chatId)
        assertTrue(subject.grantsNow(chatState(version = 7, canInvite = true)))
    }

    @Test
    fun `a screen's refused call outlasts a yes still on its way`() = runTest(UnconfinedTestDispatcher()) {
        val calls = heldGetChats()
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }
        // Nothing held for this state: binding asks, and the answer is still out.
        watch.bind(chatState(version = 5, canInvite = true).inviteAccessKey())
        assertEquals(1, calls.size)

        // The screen's own call came back `DENIED` first.
        watch.refused(chatId)
        assertTrue(watch.denied)
        calls[0].complete(Result.success(chat(version = 5, canInvite = true)))

        assertTrue(watch.denied)
        assertEquals(1, lost)
        assertEquals(InviteAccess(allowed = false, version = 5), hostInvites.access.value[chatId])
        assertFalse(subject.mayShareInviteLink(chatId, viewer(version = 5, canInvite = true)))
    }

    @Test
    fun `a grant with no version gives way to a newer state that takes it away`() = runTest(UnconfinedTestDispatcher()) {
        // The server's yes came with no version, under a stored state that has none either.
        serverSays(version = 0, canInvite = true)
        subject.refresh(chatId)
        val before = chatState(version = 0, canInvite = true)
        assertTrue(subject.grantsNow(before))
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }
        watch.bind(before.inviteAccessKey())
        assertEquals(0, lost)

        // The stored state moves to 1 without the grant.
        val after = chatState(version = 1, canInvite = false)
        watch.bind(after.inviteAccessKey())

        assertTrue("the open sheet", watch.denied)
        assertEquals(1, lost)
        assertFalse("Join Requests", subject.grantsNow(after))
    }

    private fun getChatFails() {
        coEvery { chatController.getChat(chatId, any()) } returns Result.failure(IOException("offline"))
    }

    @Test
    fun `a grant the state takes away ends an open screen whose GetChat failed`() = runTest(UnconfinedTestDispatcher()) {
        getChatFails()
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }

        // A manager at 5: the watch asks, the call fails, and no answer is held.
        watch.bind(chatState(version = 5, canInvite = true).inviteAccessKey())
        coVerify(exactly = 1) { chatController.getChat(chatId, any()) }
        assertNull(hostInvites.access.value[chatId])
        assertFalse(watch.denied)
        assertEquals(0, lost)

        // The stored state moves to 6 without the grant.
        watch.bind(chatState(version = 6, canInvite = false).inviteAccessKey())

        assertNull("no answer was ever held", hostInvites.access.value[chatId])
        assertTrue("the grant at 5 is gone at 6", watch.denied)
        assertEquals(1, lost)
    }

    @Test
    fun `a grant the state takes away ends an open screen whose GetChat has not answered`() = runTest(UnconfinedTestDispatcher()) {
        val calls = heldGetChats()
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }

        // A manager at 5: the watch asks, and the call stays out.
        watch.bind(chatState(version = 5, canInvite = true).inviteAccessKey())
        assertEquals(1, calls.size)
        assertFalse(watch.denied)

        // The stored state moves to 6 without the grant, with that call still out.
        watch.bind(chatState(version = 6, canInvite = false).inviteAccessKey())

        assertNull("no answer was ever held", hostInvites.access.value[chatId])
        assertTrue("the grant at 5 is gone at 6", watch.denied)
        assertEquals(1, lost)
    }

    @Test
    fun `a grant with no version taken away with no version ends an open screen nobody answered for`() =
        runTest(UnconfinedTestDispatcher()) {
            getChatFails()
            val watch = InviteAccessWatch(hostInvites, backgroundScope)
            var lost = 0
            backgroundScope.launch { watch.lost.collect { lost++ } }
            watch.bind(chatState(version = 0, canInvite = true).inviteAccessKey())
            assertFalse(watch.denied)

            // Neither state has a version: the one the screen was given last is the newer.
            watch.bind(chatState(version = 0, canInvite = false).inviteAccessKey())

            assertTrue(watch.denied)
            assertEquals(1, lost)
        }

    @Test
    fun `a viewer first seen without the grant and never answered for stays unresolved`() = runTest(UnconfinedTestDispatcher()) {
        getChatFails()
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }

        // No grant was ever seen here: the stored no may be a stale one the server has granted over.
        watch.bind(chatState(version = 6, canInvite = false).inviteAccessKey())
        assertFalse(watch.denied)
        // The state moves on for another reason, still without the grant.
        watch.bind(chatState(version = 7, canInvite = false).inviteAccessKey())

        assertNull(hostInvites.access.value[chatId])
        assertFalse(watch.denied)
        assertEquals(0, lost)
        // Each unresolved state is asked about.
        coVerify(exactly = 2) { chatController.getChat(chatId, any()) }
    }

    @Test
    fun `a manager nobody answered for keeps the screen as their state moves on`() = runTest(UnconfinedTestDispatcher()) {
        getChatFails()
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }

        watch.bind(chatState(version = 5, canInvite = true).inviteAccessKey())
        // A mute moves the version and nothing about inviting.
        watch.bind(chatState(version = 7, canInvite = true).inviteAccessKey())
        // An older state without the grant turns up late: the grant at 7 is the newer of the two.
        watch.bind(chatState(version = 3, canInvite = false).inviteAccessKey())

        assertFalse(watch.denied)
        assertEquals(0, lost)
    }

    @Test
    fun `a grant seen in one chat says nothing about another`() = runTest(UnconfinedTestDispatcher()) {
        val other = ChatId(ByteArray(32) { 6 })
        getChatFails()
        coEvery { chatController.getChat(other, any()) } returns Result.failure(IOException("offline"))
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        var lost = 0
        backgroundScope.launch { watch.lost.collect { lost++ } }

        watch.bind(InviteAccessKey(chatId, localGrant = true, revision = 5))
        watch.bind(InviteAccessKey(other, localGrant = false, revision = 6))

        assertFalse(watch.denied)
        assertEquals(0, lost)
    }

    @Test
    fun `a grant that comes back after it was taken away is asked about again`() = runTest(UnconfinedTestDispatcher()) {
        getChatFails()
        val watch = InviteAccessWatch(hostInvites, backgroundScope)
        watch.bind(chatState(version = 5, canInvite = true).inviteAccessKey())
        watch.bind(chatState(version = 6, canInvite = false).inviteAccessKey())

        // The stored state grants again at 7: nothing is known until the server answers.
        serverSays(version = 7, canInvite = true)
        watch.bind(chatState(version = 7, canInvite = true).inviteAccessKey())

        assertFalse(watch.denied)
        assertEquals(InviteAccess(allowed = true, version = 7), hostInvites.access.value[chatId])
    }
}
