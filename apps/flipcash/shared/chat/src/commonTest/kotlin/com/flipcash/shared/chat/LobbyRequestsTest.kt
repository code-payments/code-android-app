package com.flipcash.shared.chat

import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.PropertyValue
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.EnterLobbyError
import com.flipcash.services.models.LeaveLobbyError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.Lobby
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.RosterSummary
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class LobbyRequestsTest {

    private class MemoryStore : LobbyRequestStore {
        val entries = MutableStateFlow<Map<ChatId, Instant>>(emptyMap())
        override fun observe(): Flow<Map<ChatId, Instant>> = entries
        override suspend fun put(chatId: ChatId, enteredAt: Instant) { entries.value += chatId to enteredAt }
        override suspend fun remove(chatId: ChatId) { entries.value -= chatId }
    }

    private val chatController = mockk<ChatController>()
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true) {
        coEvery { isMember(any()) } returns false
        every { observeById(any()) } returns emptyFlow()
    }
    private val messageDataSource = mockk<ChatMessageDataSource>(relaxed = true) {
        every { observeMessages(any()) } returns emptyFlow()
    }
    private val selfId: ID = listOf(0x11, 0x22, 0x33)
    private val hostId: ID = listOf(0x02, 0xee.toByte())
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } returns selfId
    }
    private val analytics = RecordingAnalytics()
    private val store = MemoryStore()
    private val admission = LobbyAdmissionTracker(
        store = store,
        metadataDataSource = metadataDataSource,
        messageDataSource = messageDataSource,
        userManager = userManager,
        analytics = analytics,
    )
    private val requests = LobbyRequests(chatController, store, chatCoordinator, analytics, admission)

    private val aa = ChatId(byteArrayOf(0x0a, 0x0b))
    private val bb = ChatId(byteArrayOf(0x0c, 0x0d))
    private val enteredAt = Instant.fromEpochSeconds(1_000)

    private fun group(
        chatId: ChatId,
        inLobby: Boolean,
        memberCount: Long = 0,
        lastMessage: ChatMessage? = null,
    ) = ChatMetadata(
        chatId = chatId,
        type = ChatType.GROUP,
        members = emptyList(),
        lastMessage = lastMessage,
        lastActivity = Instant.fromEpochMilliseconds(0),
        title = "group",
        isPrivate = true,
        inLobby = inLobby,
        rosterSummary = RosterSummary(memberCount = memberCount, version = 1),
    )

    private fun admittedMessage(userId: ID = selfId, admittedBy: ID? = hostId) = ChatMessage(
        messageId = 1L,
        senderId = null,
        content = listOf(
            MessageContent.System(
                fallbackText = "Joined",
                event = MessageContent.SystemEvent.UserJoined(userId = userId, admittedBy = admittedBy),
            )
        ),
        timestamp = Instant.fromEpochSeconds(2_000),
        unreadSeq = 1L,
    )

    private fun joinRequested(chatId: ChatId, error: String? = null) = AnalyticsEvent(
        "Group: Join Requested",
        buildMap {
            put("State", PropertyValue.Text(if (error == null) "Success" else "Failure"))
            if (error != null) put("Error", PropertyValue.Text(error))
            put("Chat ID", PropertyValue.Text(chatId.analyticsId))
        },
    )

    private fun approvedJoin(chatId: ChatId, memberCount: Int, approvedBy: ID? = null) = AnalyticsEvent(
        "Group: Joined",
        buildMap {
            put("State", PropertyValue.Text("Success"))
            put("Member Count", PropertyValue.Number(memberCount.toDouble()))
            put("Gated", PropertyValue.Flag(false))
            put("Chat ID", PropertyValue.Text(chatId.analyticsId))
            put("Join Method", PropertyValue.Text("Approved"))
            if (approvedBy != null) put("Approved By", PropertyValue.Text(approvedBy.analyticsId))
        },
    )

    @Test
    fun `a request that goes in is kept with the server's entered_at and tracks Join Requested`() = runTest {
        coEvery { chatController.enterLobby(aa) } returns Result.success(Lobby(group(aa, true), enteredAt))

        assertEquals(enteredAt, requests.request(aa).getOrThrow())

        assertEquals(mapOf(aa to enteredAt), requests.observe().first())
        assertEquals(listOf(joinRequested(aa)), analytics.events)
    }

    @Test
    fun `a full lobby keeps nothing and tracks Join Requested failure`() = runTest {
        coEvery { chatController.enterLobby(aa) } returns Result.failure(EnterLobbyError.LobbyFull())

        assertIs<EnterLobbyError.LobbyFull>(requests.request(aa).exceptionOrNull())

        assertEquals(emptyMap(), requests.observe().first())
        verify(exactly = 0) { chatCoordinator.refreshFeed() }
        assertEquals(listOf(joinRequested(aa, error = "LobbyFull")), analytics.events)
    }

    @Test
    fun `already a member drops the request, tracks AlreadyMember, and emits Approved once feed confirms membership`() = runTest {
        store.put(aa, enteredAt)
        coEvery { chatController.enterLobby(aa) } returns Result.failure(EnterLobbyError.AlreadyMember())

        assertIs<EnterLobbyError.AlreadyMember>(requests.request(aa).exceptionOrNull())

        assertEquals(emptyMap(), requests.observe().first())
        verify { chatCoordinator.refreshFeed() }
        assertEquals(listOf(joinRequested(aa, error = "AlreadyMember")), analytics.events)

        val admittedChat = group(aa, inLobby = false, memberCount = 6, lastMessage = admittedMessage())
        admission.onGroupFeedSynced(listOf(admittedChat))
        // A second sync must not double-fire.
        admission.onGroupFeedSynced(listOf(admittedChat))

        assertEquals(
            listOf(
                joinRequested(aa, error = "AlreadyMember"),
                approvedJoin(aa, memberCount = 5, approvedBy = hostId),
            ),
            analytics.events,
        )
    }

    @Test
    fun `already a member for an untracked chat does not emit Approved join`() = runTest {
        coEvery { chatController.enterLobby(aa) } returns Result.failure(EnterLobbyError.AlreadyMember())

        assertIs<EnterLobbyError.AlreadyMember>(requests.request(aa).exceptionOrNull())
        admission.onGroupFeedSynced(listOf(group(aa, inLobby = false, memberCount = 4)))

        assertEquals(listOf(joinRequested(aa, error = "AlreadyMember")), analytics.events)
    }

    @Test
    fun `cancel drops the request, not found counts as cancelled, and neither fires analytics`() = runTest {
        store.put(aa, enteredAt)
        store.put(bb, enteredAt)
        coEvery { chatController.leaveLobby(aa) } returns Result.success(Unit)
        coEvery { chatController.leaveLobby(bb) } returns Result.failure(LeaveLobbyError.NotFound())

        assertTrue(requests.cancel(aa).isSuccess)
        assertTrue(requests.cancel(bb).isSuccess)

        assertEquals(emptyMap(), requests.observe().first())
        assertTrue(analytics.events.isEmpty())
    }

    @Test
    fun `a failed cancel keeps the request and fires no analytics`() = runTest {
        store.put(aa, enteredAt)
        coEvery { chatController.leaveLobby(aa) } returns Result.failure(LeaveLobbyError.Other())

        assertTrue(requests.cancel(aa).isFailure)

        assertEquals(mapOf(aa to enteredAt), requests.observe().first())
        assertTrue(analytics.events.isEmpty())
    }

    @Test
    fun `refresh drops requests no longer in the lobby and syncs the feed`() = runTest {
        store.put(aa, enteredAt)
        store.put(bb, enteredAt)
        coEvery { chatController.getChat(aa, any()) } returns Result.success(group(aa, inLobby = false))
        coEvery { chatController.getChat(bb, any()) } returns Result.success(group(bb, inLobby = true))

        requests.refresh()

        assertEquals(mapOf(bb to enteredAt), requests.observe().first())
        verify(exactly = 1) { chatCoordinator.refreshFeed() }
    }

    @Test
    fun `denied lobby request emits no Group Joined after feed sync`() = runTest {
        store.put(aa, enteredAt)
        coEvery { chatController.getChat(aa, any()) } returns Result.success(group(aa, inLobby = false))

        requests.refresh()
        // Two feed sync passes without aa confirm denial and clear pending admission.
        admission.onGroupFeedSynced(emptyList())
        admission.onGroupFeedSynced(emptyList())
        // Even if aa shows up later, the denied request must not fire Approved.
        admission.onGroupFeedSynced(listOf(group(aa, inLobby = false, memberCount = 5)))

        assertTrue(analytics.events.isEmpty())
    }

    @Test
    fun `approved join detected via refresh when already member emits once with approvedBy from messages`() = runTest {
        store.put(aa, enteredAt)
        coEvery { chatController.getChat(aa, any()) } returns Result.success(group(aa, inLobby = false, memberCount = 4))
        coEvery { metadataDataSource.isMember(aa) } returns true
        every { messageDataSource.observeMessages(aa) } returns flowOf(listOf(admittedMessage()))

        requests.refresh()
        // Subsequent feed sync and roster observation must not double-fire.
        admission.onGroupFeedSynced(listOf(group(aa, inLobby = false, memberCount = 4)))
        admission.onMemberChatObserved(group(aa, inLobby = false, memberCount = 4))

        assertEquals(listOf(approvedJoin(aa, memberCount = 3, approvedBy = hostId)), analytics.events)
    }

    @Test
    fun `approved join detected via real-time roster observation emits once and omits approvedBy when absent`() = runTest {
        store.put(aa, enteredAt)
        val joined = group(aa, inLobby = false, memberCount = 1)

        admission.onMemberChatObserved(joined)
        admission.onMemberChatObserved(joined)

        assertEquals(emptyMap(), requests.observe().first())
        assertEquals(listOf(approvedJoin(aa, memberCount = 0, approvedBy = null)), analytics.events)
    }

    @Test
    fun `invite join suppresses Approved join even when chat was pending in lobby`() = runTest {
        store.put(aa, enteredAt)

        admission.beginInviteJoin(aa)
        admission.onMemberChatObserved(group(aa, inLobby = false, memberCount = 5, lastMessage = admittedMessage()))
        admission.onGroupFeedSynced(listOf(group(aa, inLobby = false, memberCount = 5, lastMessage = admittedMessage())))
        admission.clear(aa)
        admission.onGroupFeedSynced(listOf(group(aa, inLobby = false, memberCount = 5)))

        assertEquals(emptyMap(), requests.observe().first())
        assertTrue(analytics.events.isEmpty())
    }

    @Test
    fun `refresh keeps a request GetChat could not answer for`() = runTest {
        store.put(aa, enteredAt)
        coEvery { chatController.getChat(aa, any()) } returns Result.failure(Throwable("offline"))

        requests.refresh()

        assertEquals(mapOf(aa to enteredAt), requests.observe().first())
        verify(exactly = 0) { chatCoordinator.refreshFeed() }
        assertTrue(analytics.events.isEmpty())
    }

    @Test
    fun `refresh of one chat asks only about that chat, and only if it was requested`() = runTest {
        store.put(aa, enteredAt)
        coEvery { chatController.getChat(aa, any()) } returns Result.success(group(aa, inLobby = true))

        requests.refresh(listOf(aa, bb))

        assertEquals(mapOf(aa to enteredAt), requests.observe().first())
        assertTrue(analytics.events.isEmpty())
    }

    @Test
    fun `clearAll drops awaitingFeedAdmission and inviteJoinsInFlight across account switches`() = runTest {
        // Account A leaves lobby for aa (now awaiting feed admission) and starts an invite join for bb.
        store.put(aa, enteredAt)
        admission.onLeftLobby(aa)
        admission.beginInviteJoin(bb)

        // Account switch teardown clears in-memory tracking.
        admission.clearAll()

        // Account B's feed sync with aa must not emit a stale Approved join from Account A.
        admission.onGroupFeedSynced(listOf(group(aa, inLobby = false, memberCount = 5)))
        admission.onMemberChatObserved(group(aa, inLobby = false, memberCount = 5))
        assertTrue(analytics.events.isEmpty())

        // Account B's pending lobby request for bb must not remain suppressed by Account A's invite join.
        store.put(bb, enteredAt)
        admission.onMemberChatObserved(group(bb, inLobby = false, memberCount = 3, lastMessage = admittedMessage()))
        assertEquals(listOf(approvedJoin(bb, memberCount = 2, approvedBy = hostId)), analytics.events)
    }
}
