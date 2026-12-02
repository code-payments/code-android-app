package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.BlobState
import com.flipcash.services.models.chat.BlobUpdate
import com.flipcash.services.repository.FakeEventStreamingRepository
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.services.models.chat.BlobVerdict
import com.flipcash.services.controllers.BlobVerdictSink
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * B5 against the real [EventStreamingController]: a blob update from a stream that is no longer the
 * open one, or one the last account's stream queued before logout, never reaches the
 * [BlobVerdictSink] of the stream that replaced it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EventStreamBlobUpdatesSessionTest {

    private val userManager = mockk<UserManager>(relaxed = true).also {
        every { it.accountId } returns listOf<Byte>(1)
        // The controller reads the stream's owner from the signed-in account.
        every { it.accountCluster } returns mockk(relaxed = true)
    }
    private val repository = FakeEventStreamingRepository()
    private val controller = EventStreamingController(repository, userManager)

    private val metadata = mockk<ChatMetadataDataSource>(relaxed = true)
    private val messages = mockk<ChatMessageDataSource>(relaxed = true)
    private val members = mockk<ChatMemberDataSource>(relaxed = true)

    private val verdicts = ArrayList<BlobVerdict>()

    private val delegate = EventStreamDelegate(
        eventStreamingController = controller,
        messagingController = mockk(relaxed = true),
        metadataDataSource = metadata,
        messageDataSource = messages,
        memberDataSource = members,
        tokenCoordinator = mockk(relaxed = true),
        userManager = userManager,
        stateHolder = ChatStateHolder(),
        analytics = mockk(relaxed = true),
        exchange = mockk(relaxed = true),
        blobVerdicts = BlobVerdictSink { verdicts += it },
    )

    private fun ready(id: Byte) = BlobUpdate(
        listOf(
            BlobState.Ready(
                BlobId(byteArrayOf(id)),
                BlobMetadata(
                    mimeType = "image/jpeg",
                    sizeBytes = 4,
                    downloadUrl = "https://cdn.example/blob?sig=secret",
                    image = null,
                    expiresAtMillis = 1_000,
                ),
            ),
        ),
    )

    private fun TestScope.openStream(): FakeEventStreamingRepository.OpenedStream {
        delegate.initialize(backgroundScope)
        delegate.open()
        return repository.opened.last()
    }

    // B5
    @Test
    fun `a blob update from a replaced stream does not reach the sink`() = runTest {
        val stale = openStream()
        // Backgrounding or a reconnect: the same account closes its stream and opens another.
        delegate.close()
        val current = openStream()
        assertEquals(2, repository.opened.size)

        stale.onBlobUpdate(ready(1))
        current.onBlobUpdate(ready(2))
        runCurrent()

        assertEquals(listOf<BlobVerdict>(BlobVerdict.Ready(BlobId(byteArrayOf(2)))), verdicts)
    }

    // B5
    @Test
    fun `a blob update the last account queued does not reach the next account's sink`() = runTest {
        // The first account's stream delivers before its collector has run.
        val first = openStream()
        first.onBlobUpdate(ready(1))

        // Logout: RealChatCoordinator.teardown() closes the stream, then clears the delegate.
        delegate.close()
        delegate.clearAll()
        // An update the closed stream had in flight.
        first.onBlobUpdate(ready(3))

        val next = openStream()
        runCurrent()
        assertEquals(emptyList(), verdicts)

        next.onBlobUpdate(ready(2))
        runCurrent()
        assertEquals(listOf<BlobVerdict>(BlobVerdict.Ready(BlobId(byteArrayOf(2)))), verdicts)
        confirmVerified(metadata, messages, members)
    }
}
