package com.flipcash.services.controllers

import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.CashMessageReturnStatus
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.models.chat.EmojiReaction
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.PointerAdvance
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.models.chat.Reactor
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.models.chat.ViewMode
import com.flipcash.services.repository.ChatMessagingRepository
import com.flipcash.services.repository.DeltaUpdate
import com.flipcash.services.repository.ReactorsPage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.flipcash.services.user.AccountChanged
import com.flipcash.services.user.UserManager
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.accounts.AccountCluster
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ChatMessagingControllerTest {

    private val repository = FakeChatMessagingRepository()
    private val userManager = mockk<UserManager>(relaxed = true)
    private val controller = ChatMessagingController(repository, userManager)

    private val testChatId = ChatId(ByteArray(32) { 0x01 })

    private fun stubOwner() {
        val keyPair = mockk<Ed25519.KeyPair>(relaxed = true)
        val cluster = mockk<AccountCluster>(relaxed = true) {
            every { authority } returns mockk { every { this@mockk.keyPair } returns keyPair }
        }
        every { userManager.accountCluster } returns cluster
    }

    private fun stubMessage(id: Long = 1, text: String = "hello") = ChatMessage(
        messageId = id,
        senderId = listOf(1.toByte()),
        content = listOf(MessageContent.Text(text)),
        timestamp = Instant.fromEpochSeconds(1000),
        unreadSeq = id,
    )

    private fun stubReaction(emoji: Emoji, count: Long = 1) = EmojiReaction(
        emoji = emoji,
        count = count,
        selfReactor = null,
        sampleReactors = emptyList(),
        version = 1,
    )

    // region getMessage

    @Test
    fun `getMessage fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.getMessage(testChatId, 1)
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `getMessage forwards chatId and messageId`() = runTest {
        stubOwner()
        val msg = stubMessage(42)
        repository.getMessageResult = Result.success(msg)

        controller.getMessage(testChatId, 42)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(42L, repository.lastMessageId)
    }

    @Test
    fun `getMessage returns the message from repository`() = runTest {
        stubOwner()
        val msg = stubMessage(1, "world")
        repository.getMessageResult = Result.success(msg)

        val result = controller.getMessage(testChatId, 1)

        assertEquals("world", (result.getOrThrow().content.first() as MessageContent.Text).text)
    }

    // endregion

    // region sendMessage

    @Test
    fun `sendMessage fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.sendMessage(testChatId, listOf(MessageContent.Text("hi")), ClientMessageId(ByteArray(16)))
        assertTrue(result.isFailure)
    }

    @Test
    fun `sendMessage forwards content and clientMessageId`() = runTest {
        stubOwner()
        val clientId = ClientMessageId(ByteArray(16) { 0xAB.toByte() })
        val content = listOf(MessageContent.Text("test"))
        repository.sendMessageResult = Result.success(stubMessage())

        controller.sendMessage(testChatId, content, clientId)

        assertEquals(content, repository.lastContent)
        assertEquals(clientId, repository.lastClientMessageId)
    }

    @Test
    fun `sendMessage returns server-assigned message`() = runTest {
        stubOwner()
        val serverMsg = stubMessage(99, "confirmed")
        repository.sendMessageResult = Result.success(serverMsg)

        val result = controller.sendMessage(testChatId, listOf(MessageContent.Text("test")), ClientMessageId(ByteArray(16)))

        assertEquals(99L, result.getOrThrow().messageId)
    }

    // endregion

    // region requests held to one account

    private val asked = listOf<Byte>(1)
    private val next = listOf<Byte>(2)

    private suspend fun sendAs(account: List<Byte>?) = controller.sendMessage(
        testChatId, listOf(MessageContent.Text("hi")), ClientMessageId(ByteArray(16)), onlyAs = account,
    )

    private suspend fun readAs(account: List<Byte>?) =
        controller.advancePointer(testChatId, PointerType.READ, 50, onlyAs = account)

    @Test
    fun `sendMessage for an account no longer signed in signs nothing`() = runTest {
        stubOwner()
        every { userManager.accountId } returns next

        assertIs<AccountChanged>(sendAs(asked).exceptionOrNull())
        assertEquals(0, repository.sendMessageCalls)
    }

    @Test
    fun `sendMessage for an account that leaves as its key is read signs nothing`() = runTest {
        stubOwner()
        // The id is read on both sides of the key: still the asker before, the next account after.
        every { userManager.accountId } returnsMany listOf(asked, next)

        assertIs<AccountChanged>(sendAs(asked).exceptionOrNull())
        assertEquals(0, repository.sendMessageCalls)
    }

    @Test
    fun `sendMessage for the account still signed in is sent once`() = runTest {
        stubOwner()
        every { userManager.accountId } returns asked

        sendAs(asked)

        assertEquals(1, repository.sendMessageCalls)
    }

    @Test
    fun `advancePointer for an account no longer signed in signs nothing`() = runTest {
        stubOwner()
        every { userManager.accountId } returns next

        assertIs<AccountChanged>(readAs(asked).exceptionOrNull())
        assertEquals(0, repository.advancePointerCalls)
    }

    @Test
    fun `advancePointer for an account that leaves as its key is read signs nothing`() = runTest {
        stubOwner()
        every { userManager.accountId } returnsMany listOf(asked, next)

        assertIs<AccountChanged>(readAs(asked).exceptionOrNull())
        assertEquals(0, repository.advancePointerCalls)
    }

    @Test
    fun `advancePointer for the account still signed in is sent once`() = runTest {
        stubOwner()
        every { userManager.accountId } returns asked

        readAs(asked)

        assertEquals(1, repository.advancePointerCalls)
    }

    @Test
    fun `a request without an account to hold it to goes out as whoever is signed in`() = runTest {
        stubOwner()
        every { userManager.accountId } returns next

        sendAs(null)
        readAs(null)

        assertEquals(1, repository.sendMessageCalls)
        assertEquals(1, repository.advancePointerCalls)
    }

    // endregion

    // region advancePointer

    @Test
    fun `advancePointer forwards pointer type and message id`() = runTest {
        stubOwner()
        repository.advancePointerResult = Result.success(Unit)

        controller.advancePointer(testChatId, PointerType.READ, 50)

        assertEquals(PointerType.READ, repository.lastPointerType)
        assertEquals(50L, repository.lastMessageId)
    }

    @Test
    fun `advancePointer surfaces repository failure`() = runTest {
        stubOwner()
        val cause = RuntimeException("not found")
        repository.advancePointerResult = Result.failure(cause)

        val result = controller.advancePointer(testChatId, PointerType.DELIVERED, 10)

        assertTrue(result.isFailure)
        assertSame(cause, result.exceptionOrNull())
    }

    // endregion

    // region advancePointers

    private fun chat(seed: Int) = ChatId(ByteArray(32) { seed.toByte() })

    // A1
    @Test
    fun `advancePointers collapses the same chat and pointer type to its highest value`() = runTest {
        stubOwner()
        val a = chat(1)
        val b = chat(2)

        controller.advancePointers(
            listOf(
                PointerAdvance(a, PointerType.READ, 5),
                PointerAdvance(b, PointerType.READ, 3),
                PointerAdvance(a, PointerType.READ, 9),
                PointerAdvance(a, PointerType.READ, 7),
            )
        )

        assertEquals(
            listOf(listOf(PointerAdvance(a, PointerType.READ, 9), PointerAdvance(b, PointerType.READ, 3))),
            repository.batchAdvancePointerCalls,
        )
    }

    // A1
    @Test
    fun `advancePointers keeps READ and DELIVERED for the same chat as separate entries`() = runTest {
        stubOwner()
        val a = chat(1)

        controller.advancePointers(
            listOf(PointerAdvance(a, PointerType.DELIVERED, 8), PointerAdvance(a, PointerType.READ, 6))
        )

        assertEquals(
            listOf(listOf(PointerAdvance(a, PointerType.DELIVERED, 8), PointerAdvance(a, PointerType.READ, 6))),
            repository.batchAdvancePointerCalls,
        )
    }

    // A1
    @Test
    fun `advancePointers chunks at 100`() = runTest {
        stubOwner()
        val advances = List(250) { PointerAdvance(chat(it), PointerType.READ, it.toLong() + 1) }

        val results = controller.advancePointers(advances)

        assertEquals(listOf(100, 100, 50), repository.batchAdvancePointerCalls.map { it.size })
        assertEquals(advances, repository.batchAdvancePointerCalls.flatten())
        assertEquals(250, results.size)
        assertTrue(results.values.all { it.isSuccess })
    }

    // A2: a failed chunk fails only its own entries, and later chunks still go out.
    @Test
    fun `advancePointers fails a failed chunk's entries and still sends the next chunk`() = runTest {
        stubOwner()
        val advances = List(250) { PointerAdvance(chat(it), PointerType.READ, it.toLong() + 1) }
        val cause = RuntimeException("unavailable")
        var call = 0
        repository.batchAdvancePointerResult = { chunk ->
            call++
            if (call == 2) Result.failure(cause) else Result.success(chunk.map { Result.success(Unit) })
        }

        val results = controller.advancePointers(advances)

        assertEquals(3, repository.batchAdvancePointerCalls.size)
        advances.forEachIndexed { index, advance ->
            val result = results.getValue(advance)
            if (index in 100 until 200) assertSame(cause, result.exceptionOrNull()) else assertTrue(result.isSuccess)
        }
    }

    // A2
    @Test
    fun `advancePointers returns each entry's own result`() = runTest {
        stubOwner()
        val ok = PointerAdvance(chat(1), PointerType.READ, 4)
        val denied = PointerAdvance(chat(2), PointerType.READ, 5)
        val cause = RuntimeException("denied")
        repository.batchAdvancePointerResult = { Result.success(listOf(Result.success(Unit), Result.failure(cause))) }

        val results = controller.advancePointers(listOf(ok, denied))

        assertTrue(results.getValue(ok).isSuccess)
        assertSame(cause, results.getValue(denied).exceptionOrNull())
    }

    @Test
    fun `advancePointers sends nothing for no advances`() = runTest {
        stubOwner()

        val results = controller.advancePointers(emptyList())

        assertTrue(results.isEmpty())
        assertTrue(repository.batchAdvancePointerCalls.isEmpty())
    }

    @Test
    fun `advancePointers without an owner fails every entry and sends nothing`() = runTest {
        every { userManager.accountCluster } returns null
        val advance = PointerAdvance(chat(1), PointerType.READ, 4)

        val results = controller.advancePointers(listOf(advance))

        assertIs<IllegalStateException>(results.getValue(advance).exceptionOrNull())
        assertTrue(repository.batchAdvancePointerCalls.isEmpty())
    }

    // endregion

    // region notifyIsTyping

    @Test
    fun `notifyIsTyping forwards typing state`() = runTest {
        stubOwner()
        repository.notifyIsTypingResult = Result.success(Unit)

        controller.notifyIsTyping(testChatId, TypingState.STARTED_TYPING)

        assertEquals(TypingState.STARTED_TYPING, repository.lastTypingState)
    }

    // endregion

    // region getMessages

    @Test
    fun `getMessages uses default QueryOptions`() = runTest {
        stubOwner()
        repository.getMessagesResult = Result.success(emptyList())

        controller.getMessages(testChatId)

        assertEquals(QueryOptions(), repository.lastQueryOptions)
    }

    @Test
    fun `getMessagesByIds forwards message ids`() = runTest {
        stubOwner()
        val ids = listOf(1L, 2L, 3L)
        repository.getMessagesByIdsResult = Result.success(listOf(stubMessage(1), stubMessage(2), stubMessage(3)))

        val result = controller.getMessagesByIds(testChatId, ids)

        assertEquals(ids, repository.lastMessageIds)
        assertEquals(3, result.getOrThrow().size)
    }

    // endregion

    // region editMessage

    @Test
    fun `editMessage fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.editMessage(testChatId, 1, listOf(MessageContent.Text("edited")), 5)
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `editMessage forwards parameters`() = runTest {
        stubOwner()
        val content = listOf(MessageContent.Text("edited"))
        repository.editMessageResult = Result.success(stubMessage(1, "edited"))

        controller.editMessage(testChatId, 1, content, 5)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(1L, repository.lastMessageId)
        assertEquals(content, repository.lastContent)
        assertEquals(5L, repository.lastExpectedEventSequence)
    }

    @Test
    fun `editMessage returns updated message`() = runTest {
        stubOwner()
        val edited = stubMessage(1, "edited")
        repository.editMessageResult = Result.success(edited)

        val result = controller.editMessage(testChatId, 1, listOf(MessageContent.Text("edited")), 5)

        assertEquals("edited", (result.getOrThrow().content.first() as MessageContent.Text).text)
    }

    // endregion

    // region deleteMessage

    @Test
    fun `deleteMessage fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.deleteMessage(testChatId, 1, 5)
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `deleteMessage forwards parameters`() = runTest {
        stubOwner()
        repository.deleteMessageResult = Result.success(stubMessage(1))

        controller.deleteMessage(testChatId, 1, 5)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(1L, repository.lastMessageId)
        assertEquals(5L, repository.lastExpectedEventSequence)
    }

    @Test
    fun `deleteMessage surfaces repository failure`() = runTest {
        stubOwner()
        val cause = RuntimeException("not found")
        repository.deleteMessageResult = Result.failure(cause)

        val result = controller.deleteMessage(testChatId, 1, 5)

        assertTrue(result.isFailure)
        assertSame(cause, result.exceptionOrNull())
    }

    // endregion

    // region addReaction

    @Test
    fun `addReaction fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.addReaction(testChatId, 1, Emoji("\uD83D\uDC4D"))
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `addReaction forwards parameters`() = runTest {
        stubOwner()
        val emoji = Emoji("\uD83D\uDC4D")
        repository.addReactionResult = Result.success(stubReaction(emoji))

        controller.addReaction(testChatId, 1, emoji)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(1L, repository.lastMessageId)
        assertEquals(emoji, repository.lastEmoji)
    }

    @Test
    fun `addReaction returns reaction from repository`() = runTest {
        stubOwner()
        val emoji = Emoji("\uD83D\uDC4D")
        val reaction = stubReaction(emoji, count = 3)
        repository.addReactionResult = Result.success(reaction)

        val result = controller.addReaction(testChatId, 1, emoji)

        assertEquals(3L, result.getOrThrow().count)
        assertEquals(emoji, result.getOrThrow().emoji)
    }

    // endregion

    // region removeReaction

    @Test
    fun `removeReaction fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.removeReaction(testChatId, 1, Emoji("\uD83D\uDC4D"))
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `removeReaction forwards parameters`() = runTest {
        stubOwner()
        val emoji = Emoji("\uD83D\uDE00")
        repository.removeReactionResult = Result.success(stubReaction(emoji, count = 0))

        controller.removeReaction(testChatId, 1, emoji)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(1L, repository.lastMessageId)
        assertEquals(emoji, repository.lastEmoji)
    }

    // endregion

    // region getReactors

    @Test
    fun `getReactors fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.getReactors(testChatId, 1, Emoji("\uD83D\uDC4D"))
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `getReactors forwards parameters with default QueryOptions`() = runTest {
        stubOwner()
        val emoji = Emoji("\uD83D\uDC4D")
        repository.getReactorsResult = Result.success(ReactorsPage(emptyList(), hasMore = false))

        controller.getReactors(testChatId, 1, emoji)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(1L, repository.lastMessageId)
        assertEquals(emoji, repository.lastEmoji)
        assertEquals(QueryOptions(), repository.lastQueryOptions)
    }

    @Test
    fun `getReactors returns page from repository`() = runTest {
        stubOwner()
        val emoji = Emoji("\uD83D\uDC4D")
        val page = ReactorsPage(
            reactors = listOf(Reactor(userId = listOf(1.toByte()), reactedAt = Instant.fromEpochSeconds(1000))),
            hasMore = true,
        )
        repository.getReactorsResult = Result.success(page)

        val result = controller.getReactors(testChatId, 1, emoji)

        assertEquals(1, result.getOrThrow().reactors.size)
        assertTrue(result.getOrThrow().hasMore)
    }

    // endregion

    // region getReactionSummary

    @Test
    fun `getReactionSummary fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.getReactionSummary(testChatId, 1)
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `getReactionSummary forwards chatId and messageId`() = runTest {
        stubOwner()
        repository.getReactionSummaryResult = Result.success(ReactionSummary(messageId = 42, reactions = emptyList()))

        controller.getReactionSummary(testChatId, 42)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(42L, repository.lastMessageId)
    }

    @Test
    fun `getReactionSummary returns summary from repository`() = runTest {
        stubOwner()
        val summary = ReactionSummary(
            messageId = 1,
            reactions = listOf(stubReaction(Emoji("\uD83D\uDC4D"), count = 5)),
        )
        repository.getReactionSummaryResult = Result.success(summary)

        val result = controller.getReactionSummary(testChatId, 1)

        assertEquals(1, result.getOrThrow().reactions.size)
        assertEquals(5L, result.getOrThrow().reactions.first().count)
    }

    // endregion

    // region getReactionSummaries

    @Test
    fun `getReactionSummaries fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.getReactionSummaries(testChatId)
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `getReactionSummaries uses default QueryOptions`() = runTest {
        stubOwner()
        repository.getReactionSummariesResult = Result.success(emptyList())

        controller.getReactionSummaries(testChatId)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(QueryOptions(), repository.lastQueryOptions)
    }

    @Test
    fun `getReactionSummaries returns list from repository`() = runTest {
        stubOwner()
        val summaries = listOf(
            ReactionSummary(messageId = 1, reactions = listOf(stubReaction(Emoji("\uD83D\uDC4D")))),
            ReactionSummary(messageId = 2, reactions = emptyList()),
        )
        repository.getReactionSummariesResult = Result.success(summaries)

        val result = controller.getReactionSummaries(testChatId)

        assertEquals(2, result.getOrThrow().size)
    }

    // endregion

    // region getReactionSummariesByIds

    @Test
    fun `getReactionSummariesByIds fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = controller.getReactionSummariesByIds(testChatId, listOf(1L))
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `getReactionSummariesByIds succeeds without touching the repository when empty`() = runTest {
        stubOwner()

        val result = controller.getReactionSummariesByIds(testChatId, emptyList())

        assertEquals(emptyList(), result.getOrThrow())
        assertEquals(emptyList<List<Long>>(), repository.getReactionSummariesByIdsCalls)
    }

    @Test
    fun `getReactionSummariesByIds sends ids under 100 as a single chunk`() = runTest {
        stubOwner()
        val ids = (1L..5L).toList()
        repository.getReactionSummariesByIdsResult = { chunk -> Result.success(chunk.map { ReactionSummary(messageId = it, reactions = emptyList()) }) }

        val result = controller.getReactionSummariesByIds(testChatId, ids)

        assertEquals(listOf(ids), repository.getReactionSummariesByIdsCalls)
        assertEquals(5, result.getOrThrow().size)
    }

    @Test
    fun `getReactionSummariesByIds chunks over 100 ids and merges results`() = runTest {
        stubOwner()
        val ids = (1L..150L).toList()
        repository.getReactionSummariesByIdsResult = { chunk -> Result.success(chunk.map { ReactionSummary(messageId = it, reactions = emptyList()) }) }

        val result = controller.getReactionSummariesByIds(testChatId, ids)

        assertEquals(2, repository.getReactionSummariesByIdsCalls.size)
        assertEquals(100, repository.getReactionSummariesByIdsCalls[0].size)
        assertEquals(50, repository.getReactionSummariesByIdsCalls[1].size)
        assertEquals(150, result.getOrThrow().size)
        assertEquals(ids, result.getOrThrow().map { it.messageId })
    }

    @Test
    fun `getReactionSummariesByIds fails fast on the first failing chunk`() = runTest {
        stubOwner()
        val ids = (1L..150L).toList()
        val cause = RuntimeException("boom")
        var calls = 0
        repository.getReactionSummariesByIdsResult = { chunk ->
            calls++
            if (calls == 1) {
                Result.success(chunk.map { ReactionSummary(messageId = it, reactions = emptyList()) })
            } else {
                Result.failure(cause)
            }
        }

        val result = controller.getReactionSummariesByIds(testChatId, ids)

        assertTrue(result.isFailure)
        assertSame(cause, result.exceptionOrNull())
        assertEquals(2, repository.getReactionSummariesByIdsCalls.size)
    }

    // endregion

    // region getDelta

    @Test
    fun `getDelta fails when no account cluster`() = runTest {
        every { userManager.accountCluster } returns null
        val result = runCatching { controller.getDelta(testChatId, 0) }
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
    }

    @Test
    fun `getDelta forwards chatId and afterSequence`() = runTest {
        stubOwner()

        controller.getDelta(testChatId, 10)

        assertEquals(testChatId, repository.lastChatId)
        assertEquals(10L, repository.lastAfterSequence)
    }

    // endregion
}

// region Fakes

private class FakeChatMessagingRepository : ChatMessagingRepository {
    var getMessageResult: Result<ChatMessage> = Result.failure(RuntimeException("not configured"))
    var getMessagesResult: Result<List<ChatMessage>> = Result.failure(RuntimeException("not configured"))
    var getMessagesByIdsResult: Result<List<ChatMessage>> = Result.failure(RuntimeException("not configured"))
    var sendMessageResult: Result<ChatMessage> = Result.failure(RuntimeException("not configured"))
    var sendMessageCalls = 0
    var advancePointerCalls = 0
    var editMessageResult: Result<ChatMessage> = Result.failure(RuntimeException("not configured"))
    var deleteMessageResult: Result<ChatMessage> = Result.failure(RuntimeException("not configured"))
    var addReactionResult: Result<EmojiReaction> = Result.failure(RuntimeException("not configured"))
    var removeReactionResult: Result<EmojiReaction> = Result.failure(RuntimeException("not configured"))
    var getReactorsResult: Result<ReactorsPage> = Result.failure(RuntimeException("not configured"))
    var getReactionSummaryResult: Result<ReactionSummary> = Result.failure(RuntimeException("not configured"))
    var getReactionSummariesResult: Result<List<ReactionSummary>> = Result.failure(RuntimeException("not configured"))
    var getReactionSummariesByIdsResult: (List<Long>) -> Result<List<ReactionSummary>> = { Result.failure(RuntimeException("not configured")) }
    val getReactionSummariesByIdsCalls: MutableList<List<Long>> = mutableListOf()
    var advancePointerResult: Result<Unit> = Result.failure(RuntimeException("not configured"))
    var notifyIsTypingResult: Result<Unit> = Result.failure(RuntimeException("not configured"))

    var lastChatId: ChatId? = null
    var lastMessageId: Long? = null
    var lastMessageIds: List<Long>? = null
    var lastAfterSequence: Long? = null
    var lastQueryOptions: QueryOptions? = null
    var lastContent: List<MessageContent>? = null
    var lastClientMessageId: ClientMessageId? = null
    var lastExpectedEventSequence: Long? = null
    var lastEmoji: Emoji? = null
    var lastPointerType: PointerType? = null
    var lastTypingState: TypingState? = null

    override suspend fun getMessage(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long, viewMode: ViewMode): Result<ChatMessage> {
        lastChatId = chatId; lastMessageId = messageId
        return getMessageResult
    }

    var getCashMessageReturnStatusResult: Result<CashMessageReturnStatus> = Result.failure(RuntimeException("not configured"))

    override suspend fun getCashMessageReturnStatus(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long): Result<CashMessageReturnStatus> {
        lastChatId = chatId; lastMessageId = messageId
        return getCashMessageReturnStatusResult
    }

    override suspend fun getMessages(owner: Ed25519.KeyPair, chatId: ChatId, queryOptions: QueryOptions, viewMode: ViewMode): Result<List<ChatMessage>> {
        lastChatId = chatId; lastQueryOptions = queryOptions
        return getMessagesResult
    }

    override suspend fun getMessagesByIds(owner: Ed25519.KeyPair, chatId: ChatId, messageIds: List<Long>, viewMode: ViewMode): Result<List<ChatMessage>> {
        lastChatId = chatId; lastMessageIds = messageIds
        return getMessagesByIdsResult
    }

    override fun getDelta(owner: Ed25519.KeyPair, chatId: ChatId, afterSequence: Long, viewMode: ViewMode): Flow<Result<DeltaUpdate>> {
        lastChatId = chatId; lastAfterSequence = afterSequence
        return flowOf(Result.failure(RuntimeException("not configured")))
    }

    override suspend fun sendMessage(owner: Ed25519.KeyPair, chatId: ChatId, content: List<MessageContent>, clientMessageId: ClientMessageId): Result<ChatMessage> {
        lastChatId = chatId; lastContent = content; lastClientMessageId = clientMessageId
        sendMessageCalls++
        return sendMessageResult
    }

    override suspend fun editMessage(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long, content: List<MessageContent>, expectedEventSequence: Long): Result<ChatMessage> {
        lastChatId = chatId; lastMessageId = messageId; lastContent = content; lastExpectedEventSequence = expectedEventSequence
        return editMessageResult
    }

    override suspend fun deleteMessage(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long, expectedEventSequence: Long): Result<ChatMessage> {
        lastChatId = chatId; lastMessageId = messageId; lastExpectedEventSequence = expectedEventSequence
        return deleteMessageResult
    }

    override suspend fun addReaction(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long, emoji: Emoji): Result<EmojiReaction> {
        lastChatId = chatId; lastMessageId = messageId; lastEmoji = emoji
        return addReactionResult
    }

    override suspend fun removeReaction(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long, emoji: Emoji): Result<EmojiReaction> {
        lastChatId = chatId; lastMessageId = messageId; lastEmoji = emoji
        return removeReactionResult
    }

    override suspend fun getReactors(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long, emoji: Emoji, queryOptions: QueryOptions): Result<ReactorsPage> {
        lastChatId = chatId; lastMessageId = messageId; lastEmoji = emoji; lastQueryOptions = queryOptions
        return getReactorsResult
    }

    override suspend fun getReactionSummary(owner: Ed25519.KeyPair, chatId: ChatId, messageId: Long): Result<ReactionSummary> {
        lastChatId = chatId; lastMessageId = messageId
        return getReactionSummaryResult
    }

    override suspend fun getReactionSummaries(owner: Ed25519.KeyPair, chatId: ChatId, queryOptions: QueryOptions): Result<List<ReactionSummary>> {
        lastChatId = chatId; lastQueryOptions = queryOptions
        return getReactionSummariesResult
    }

    override suspend fun getReactionSummariesByIds(owner: Ed25519.KeyPair, chatId: ChatId, messageIds: List<Long>): Result<List<ReactionSummary>> {
        lastChatId = chatId
        getReactionSummariesByIdsCalls += messageIds
        return getReactionSummariesByIdsResult(messageIds)
    }

    override suspend fun advancePointer(owner: Ed25519.KeyPair, chatId: ChatId, pointerType: PointerType, messageId: Long): Result<Unit> {
        lastChatId = chatId; lastPointerType = pointerType; lastMessageId = messageId
        advancePointerCalls++
        return advancePointerResult
    }

    var batchAdvancePointerResult: (List<PointerAdvance>) -> Result<List<Result<Unit>>> =
        { advances -> Result.success(advances.map { Result.success(Unit) }) }
    val batchAdvancePointerCalls: MutableList<List<PointerAdvance>> = mutableListOf()

    override suspend fun batchAdvancePointer(owner: Ed25519.KeyPair, advances: List<PointerAdvance>): Result<List<Result<Unit>>> {
        batchAdvancePointerCalls += advances
        return batchAdvancePointerResult(advances)
    }

    override suspend fun notifyIsTyping(owner: Ed25519.KeyPair, chatId: ChatId, state: TypingState): Result<Unit> {
        lastChatId = chatId; lastTypingState = state
        return notifyIsTypingResult
    }
}

// endregion
