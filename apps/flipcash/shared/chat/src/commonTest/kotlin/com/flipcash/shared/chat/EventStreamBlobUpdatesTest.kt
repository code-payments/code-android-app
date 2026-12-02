package com.flipcash.shared.chat

import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.ModerationResult
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.BlobState
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.models.chat.RejectionReason
import com.flipcash.services.models.chat.TypingNotification
import com.flipcash.services.models.chat.TypingState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.services.models.chat.BlobVerdict
import com.flipcash.services.controllers.BlobVerdictSink
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Blob updates from the stream reach the [BlobVerdictSink] as bare verdicts, only while the stream is open. */
@OptIn(ExperimentalCoroutinesApi::class)
class EventStreamBlobUpdatesTest {

    private val self = listOf<Byte>(1)
    private val alice = listOf<Byte>(2)
    private val chat = ChatId("aabbccdd")
    private val blobId = BlobId(byteArrayOf(9, 9))

    private val chatUpdates = Channel<ChatUpdate>(Channel.UNLIMITED)
    private val blobUpdates = Channel<BlobUpdate>(Channel.UNLIMITED)
    private val stateHolder = ChatStateHolder()

    private val metadata = mockk<ChatMetadataDataSource>(relaxed = true)
    private val messages = mockk<ChatMessageDataSource>(relaxed = true)
    private val members = mockk<ChatMemberDataSource>(relaxed = true)

    private val verdicts = ArrayList<BlobVerdict>()

    private fun delegate(sink: BlobVerdictSink = BlobVerdictSink { verdicts += it }) = EventStreamDelegate(
        eventStreamingController = mockk<EventStreamingController>(relaxed = true).also {
            every { it.chatUpdates } returns chatUpdates.receiveAsFlow()
            every { it.blobUpdates } returns blobUpdates.receiveAsFlow()
            every { it.streamFailures } returns emptyFlow()
            every { it.isConnected } returns false
        },
        messagingController = mockk(relaxed = true),
        metadataDataSource = metadata,
        messageDataSource = messages,
        memberDataSource = members,
        tokenCoordinator = mockk(relaxed = true),
        userManager = mockk<UserManager>(relaxed = true).also { every { it.accountId } returns self },
        stateHolder = stateHolder,
        analytics = mockk(relaxed = true),
        exchange = mockk(relaxed = true),
        blobVerdicts = sink,
    )

    private val moderated = BlobRejection(RejectionReason.MODERATION, ModerationResult.FlaggedCategory.entries.first())

    private fun ready(id: BlobId = blobId) = BlobState.Ready(
        id,
        BlobMetadata(
            mimeType = "image/jpeg",
            sizeBytes = 4,
            downloadUrl = "https://cdn.example/blob?sig=secret",
            image = null,
            expiresAtMillis = 1_000,
        ),
    )

    private fun TestScope.opened(sink: BlobVerdictSink = BlobVerdictSink { verdicts += it }) =
        delegate(sink).also {
            it.initialize(backgroundScope)
            it.open()
        }

    // B1, B2
    @Test
    fun `READY and REJECTED updates reach the sink while the stream is open`() = runTest {
        opened()

        blobUpdates.send(BlobUpdate(listOf(ready(), BlobState.Rejected(BlobId(byteArrayOf(7)), moderated))))
        runCurrent()

        assertEquals(
            listOf(BlobVerdict.Ready(blobId), BlobVerdict.Rejected(BlobId(byteArrayOf(7)), moderated)),
            verdicts,
        )
    }

    // B4
    @Test
    fun `a READY update reaches the sink without its download URL and writes nothing`() = runTest {
        opened()

        blobUpdates.send(BlobUpdate(listOf(ready())))
        runCurrent()

        // BlobVerdict.Ready holds the id alone; equality pins that nothing else rides along.
        assertEquals(listOf<BlobVerdict>(BlobVerdict.Ready(blobId)), verdicts)
        confirmVerified(metadata, messages, members)
    }

    // B5
    @Test
    fun `a closed stream forwards nothing until it opens again`() = runTest {
        val delegate = opened()
        blobUpdates.send(BlobUpdate(listOf(ready())))
        runCurrent()
        assertEquals(1, verdicts.size)

        delegate.close()
        runCurrent()
        blobUpdates.send(BlobUpdate(listOf(ready(BlobId(byteArrayOf(5))))))
        runCurrent()

        assertEquals(listOf<BlobVerdict>(BlobVerdict.Ready(blobId)), verdicts)

        // Reopening for the same account (onStart after onStop) picks up what queued meanwhile;
        // clearAll() on an account switch empties the queue before the next account opens.
        delegate.open()
        runCurrent()
        assertEquals(listOf<BlobVerdict>(BlobVerdict.Ready(blobId), BlobVerdict.Ready(BlobId(byteArrayOf(5)))), verdicts)
    }

    @Test
    fun `a sink that throws does not stop blob or chat updates`() = runTest {
        var calls = 0
        opened(BlobVerdictSink {
            calls++
            if (calls == 1) error("boom")
            verdicts += it
        })

        blobUpdates.send(BlobUpdate(listOf(ready(BlobId(byteArrayOf(5))))))
        blobUpdates.send(BlobUpdate(listOf(ready())))
        chatUpdates.send(ChatUpdate(chatId = chat, typingNotifications = listOf(TypingNotification(alice, TypingState.STARTED_TYPING))))
        runCurrent()

        assertEquals(listOf<BlobVerdict>(BlobVerdict.Ready(blobId)), verdicts)
        assertEquals(listOf(alice), stateHolder.current.typingIndicators[chat]?.map { it.userId })
    }
}
