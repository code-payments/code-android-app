package com.flipcash.shared.chat.media

import com.flipcash.shared.chat.testing.tempRoot
import com.flipcash.app.blob.PickedPhoto
import com.flipcash.shared.chat.testing.FakePhoto
import com.flipcash.app.blob.BlobStorageCoordinator
import com.flipcash.app.blob.ChatMediaEncoder
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.PendingMediaDataSource
import com.flipcash.app.persistence.sources.PendingMediaRecord
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.BlobRejectedException
import com.flipcash.services.models.ModerationResult
import com.flipcash.services.models.SendMessageError
import com.flipcash.services.models.blob.EncryptedConstraints
import com.flipcash.services.models.blob.MimeTypeConstraints
import com.flipcash.services.models.blob.UploadPolicy
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.DeliveryStatus
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.RejectionReason
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.DmPhotoRefused
import com.flipcash.shared.chat.internal.Outgoing
import com.flipcash.shared.chat.internal.OutgoingEncryption
import com.flipcash.shared.chat.internal.delegates.MediaSendDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class MediaSendDelegateTest {

    private val root = tempRoot()

    private val chatId = ChatId(byteArrayOf(1, 1))
    private val self = listOf<Byte>(7, 7)

    /** `pending_media`, as the data source would hold it. */
    private val records = LinkedHashMap<String, PendingMediaRecord>()
    private val pendingMedia = mockk<PendingMediaDataSource>().also { m ->
        with(m) { stubPending() }
    }

    private fun PendingMediaDataSource.stubPending() {
        val self = this
        coEvery { self.insert(any()) } coAnswers { firstArg<List<PendingMediaRecord>>().forEach { records[it.clientIdHex] = it } }
        coEvery { self.get(any()) } coAnswers { records[firstArg()] }
        coEvery { self.getAll() } coAnswers { records.values.toList() }
        coEvery { self.delete(any()) } coAnswers { records.remove(firstArg<String>()); Unit }
        coEvery { self.markStored(any(), any(), any(), any(), any()) } coAnswers {
            val hex = firstArg<String>()
            records[hex] = records.getValue(hex).copy(
                storedBlobIdHex = secondArg(), sealedForHex = thirdArg(),
                sizeBytes = arg(3), blurhash = arg(4),
            )
        }
    }

    private class Inserted(val clientMessageId: ClientMessageId, val content: List<MessageContent>)

    private val inserted = ArrayList<Inserted>()
    private val messageDataSource = mockk<ChatMessageDataSource>(relaxed = true) {
        coEvery { insertPending(any(), any(), any(), any(), any()) } coAnswers {
            inserted += Inserted(arg(3), secondArg())
            mockk(relaxed = true)
        }
        coEvery { getRecentSentBy(any(), any(), any()) } returns emptyList()
        coEvery { getPending(any(), any()) } returns null
    }

    private val sent = ArrayList<Pair<ClientMessageId, List<MessageContent>>>()
    private var sendResult: (ClientMessageId) -> Result<ChatMessage> = { Result.success(serverMessage(5)) }
    private val controller = mockk<ChatMessagingController> {
        coEvery { sendMessage(any(), any(), any()) } coAnswers {
            val id = thirdArg<ClientMessageId>()
            sent += id to secondArg()
            sendResult(id)
        }
    }

    private val messaging = mockk<MessagingDelegate>(relaxed = true)
    private val userManager = mockk<UserManager> { every { accountId } returns self }

    private val encoder = mockk<ChatMediaEncoder>()
    private val blobs = mockk<BlobStorageCoordinator>()
    private val storeBehavior = HashMap<String, suspend () -> Result<BlobId>>()
    private var ready: (BlobId) -> Result<BlobId> = { Result.success(it) }
    private var next = 0

    private fun serverMessage(id: Long) = ChatMessage(
        messageId = id, senderId = self, content = emptyList(),
        timestamp = Instant.fromEpochMilliseconds(1_000), unreadSeq = 0,
    )

    private fun TestScope.delegate(outgoing: OutgoingEncryption = OutgoingEncryption.None): Pair<MediaSendDelegate, ChatMediaUploads> {
        every { blobs.policy } returns MutableStateFlow(
            UploadPolicy("v1", 1.hours, listOf(MimeTypeConstraints("image/jpeg", 1_000_000, null)), EncryptedConstraints(1_000_000, null)),
        )
        // The photo's bytes carry its name, so a store knows which chip it is for.
        coEvery { encoder.encode(any(), any()) } coAnswers {
            Result.success(ChatMediaEncoder.Encoded((firstArg<PickedPhoto>() as FakePhoto).name.toByteArray(), 100, 50))
        }
        coEvery { blobs.storeChatMediaUnfinalized(any(), any(), any(), any(), any()) } coAnswers {
            val name = String(firstArg<ByteArray>())
            storeBehavior[name]?.invoke() ?: Result.success(BlobId(name.toByteArray()))
        }
        coEvery { blobs.awaitChatMediaReady(any()) } coAnswers { ready(firstArg()) }
        val uploads = ChatMediaUploads(
            directory = { File(root, "pending-media") },
            encoder = encoder, blobs = blobs, outgoing = outgoing,
            sourceSize = { 4000 to 3000 }, blurhashOf = { null }, photos = { error("tests stage photos directly") },
            scope = backgroundScope, newId = { "chip${next++}" },
        )
        val delegate = MediaSendDelegate(
            messaging = messaging, messagingController = controller, messageDataSource = messageDataSource,
            metadataDataSource = mockk<ChatMetadataDataSource>(relaxed = true), pendingMedia = pendingMedia,
            uploads = uploads, outgoing = outgoing, userManager = userManager,
            scope = backgroundScope, now = { 1_000 },
        )
        return delegate to uploads
    }

    private fun stage(uploads: ChatMediaUploads, name: String) = uploads.stage(chatId, FakePhoto(name))

    private fun hex(id: ClientMessageId) = id.bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `inserts every pending row up front`() = runTest {
        val (delegate, uploads) = delegate()
        val chips = listOf("a", "b", "c").map { stage(uploads, it) }
        runCurrent()

        val ids = delegate.sendMedia(chatId, chips, "hello", 42).getOrThrow()

        assertEquals(3, ids.size)
        assertEquals(3, inserted.size)
        assertEquals(0, sent.size)
        assertEquals(ids.toSet(), records.keys)
        val captions = inserted.map { (it.content.single().let { c -> (c as? MessageContent.Reply)?.content?.single() ?: c } as MessageContent.Media).caption }
        assertEquals(listOf(null, null, MessageContent.Text("hello")), captions)
        assertIs<MessageContent.Reply>(inserted.first().content.single())
        assertEquals(100, rendition(inserted.first()).blob?.image?.width)
    }

    private fun rendition(i: Inserted) =
        ((i.content.single().let { (it as? MessageContent.Reply)?.content?.single() ?: it }) as MessageContent.Media)
            .items.single().renditions.single()

    @Test
    fun `an account switch while the photo uploads stops its post`() = runTest {
        val (delegate, uploads) = delegate()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        storeBehavior["a"] = { gate.await(); Result.success(BlobId("a".toByteArray())) }
        val chip = stage(uploads, "a")
        runCurrent()
        delegate.sendMedia(chatId, listOf(chip), "for the first account", null).getOrThrow()
        runCurrent()

        every { userManager.accountId } returns listOf<Byte>(8, 8)
        gate.complete(Unit)
        runCurrent()

        assertEquals(0, sent.size)
        coVerify(exactly = 0) { messageDataSource.confirmPending(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { messageDataSource.failPending(any(), any()) }
    }

    @Test
    fun `a send dropped by an account switch can still be retried by its account`() = runTest {
        val (delegate, uploads) = delegate()
        val chip = stage(uploads, "a")
        runCurrent()
        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()

        // The switch lands before the send's post starts, and the account switches back.
        every { userManager.accountId } returns listOf<Byte>(8, 8)
        runCurrent()
        assertEquals(0, sent.size)
        every { userManager.accountId } returns self

        delegate.retryMedia(chatId, ids[0]).getOrThrow()
        runCurrent()

        assertEquals(listOf(ids[0]), sent.map { hex(it.first) })
    }

    @Test
    fun `a send whose row could not be read can still be retried`() = runTest {
        val (delegate, uploads) = delegate()
        var hidden = true
        coEvery { pendingMedia.get(any()) } coAnswers { if (hidden) null else records[firstArg()] }
        val chip = stage(uploads, "a")
        runCurrent()
        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()
        assertEquals(0, sent.size)

        hidden = false
        delegate.retryMedia(chatId, ids[0]).getOrThrow()
        runCurrent()

        assertEquals(listOf(ids[0]), sent.map { hex(it.first) })
    }

    @Test
    fun `a shot its screen gave up on is kept for a retry, not read half written by the send`() = runTest {
        val (delegate, uploads) = delegate()
        // Until the camera finishes the file, decoding it fails the way a cut-short JPEG does.
        var written = false
        coEvery { encoder.encode(any(), any()) } coAnswers {
            if (!written) Result.failure(com.flipcash.app.blob.ChatMediaEncodingException.EncodingFailed())
            else Result.success(ChatMediaEncoder.Encoded("a".toByteArray(), 100, 50))
        }
        val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val chip = uploads.stage(chatId, FakePhoto("a"), ready)
        runCurrent()

        // The chat screen goes away before the camera says the shot is written.
        ready.complete(false)
        runCurrent()
        assertTrue(assertIs<ChatMediaUploadState.Failed>(uploads.current(chip)).retryable)

        // The send that outlives the screen queues the photo without reading the file.
        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()
        coVerify(exactly = 0) { encoder.encode(any(), any()) }
        assertEquals(setOf(ids[0]), records.keys)
        assertEquals(MediaSendProgress.Failed(retryable = true), delegate.progressOf(ids[0]))

        // A retry by hand reads it once the file is whole and posts it.
        written = true
        delegate.retryMedia(chatId, ids[0]).getOrThrow()
        runCurrent()
        assertEquals(listOf(ids[0]), sent.map { hex(it.first) })
    }

    @Test
    fun `a re-login keeps a queued shot the camera has not finished, with its original`() = runTest {
        val (delegate, uploads) = delegate()
        var written = false
        coEvery { encoder.encode(any(), any()) } coAnswers {
            if (!written) Result.failure(com.flipcash.app.blob.ChatMediaEncodingException.EncodingFailed())
            else Result.success(ChatMediaEncoder.Encoded("a".toByteArray(), 100, 50))
        }
        val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val chip = uploads.stage(chatId, FakePhoto("a"), ready)
        runCurrent()
        // The chat screen deletes the camera original once the chip has its encoded copy.
        var originalDeleted = false
        uploads.afterEncoded(chip) { originalDeleted = true }
        ready.complete(false)
        runCurrent()
        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()

        // Same process, the account signs in again: there is no encoded copy on disk yet.
        assertFalse(uploads.hasFile("$chip.jpg"))
        delegate.reconcilePendingMedia()
        runCurrent()

        assertEquals(setOf(ids[0]), records.keys)
        assertTrue(uploads.has(chip))
        assertFalse(originalDeleted)
        assertEquals(MediaSendProgress.Failed(retryable = true), delegate.progressOf(ids[0]))

        // The camera finishes after the re-login; a retry reads the whole file and posts it.
        written = true
        delegate.retryMedia(chatId, ids[0]).getOrThrow()
        runCurrent()
        assertEquals(listOf(ids[0]), sent.map { hex(it.first) })
        assertTrue(originalDeleted)
    }

    @Test
    fun `a re-login while the camera is still writing keeps the shot for its retry`() = runTest {
        val (delegate, uploads) = delegate()
        val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val chip = uploads.stage(chatId, FakePhoto("a"), ready)
        runCurrent()
        var originalDeleted = false
        uploads.afterEncoded(chip) { originalDeleted = true }
        // The account goes before the send posts, so its post is dropped.
        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        every { userManager.accountId } returns listOf<Byte>(8, 8)
        runCurrent()
        every { userManager.accountId } returns self

        delegate.reconcilePendingMedia()
        runCurrent()
        assertEquals(setOf(ids[0]), records.keys)
        assertFalse(originalDeleted)

        ready.complete(true)
        runCurrent()
        delegate.retryMedia(chatId, ids[0]).getOrThrow()
        runCurrent()
        assertEquals(listOf(ids[0]), sent.map { hex(it.first) })
    }

    @Test
    fun `a retried shot that still cannot be decoded stays retryable`() = runTest {
        val (_, uploads) = delegate()
        coEvery { encoder.encode(any(), any()) } returns
            Result.failure(com.flipcash.app.blob.ChatMediaEncodingException.EncodingFailed())
        val chip = uploads.stage(chatId, FakePhoto("a"), kotlinx.coroutines.CompletableDeferred(false))
        runCurrent()

        uploads.retry(chip)
        runCurrent()

        assertTrue(assertIs<ChatMediaUploadState.Failed>(uploads.current(chip)).retryable)
    }

    @Test
    fun `posts strictly in chip order even when a later upload finishes first`() = runTest {
        val (delegate, uploads) = delegate()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        storeBehavior["a"] = { gate.await(); Result.success(BlobId("a".toByteArray())) }
        val chips = listOf("a", "b", "c").map { stage(uploads, it) }
        runCurrent()
        val ids = delegate.sendMedia(chatId, chips, "", null).getOrThrow()
        runCurrent()
        assertEquals(0, sent.size) // b and c are uploaded, but a is first
        gate.complete(Unit)
        runCurrent()

        assertEquals(ids, sent.map { hex(it.first) })
        assertTrue(records.isEmpty())
        coVerify(exactly = 3) { messageDataSource.confirmPending(any(), any(), any(), true, any()) }
    }

    @Test
    fun `each confirmation carries the photos of the send still to post`() = runTest {
        val (delegate, uploads) = delegate()
        val chips = listOf("a", "b", "c").map { stage(uploads, it) }
        runCurrent()
        val ids = delegate.sendMedia(chatId, chips, "", null).getOrThrow()
        runCurrent()

        coVerifyOrder {
            messageDataSource.confirmPending(chatId, any(), any(), true, ids.drop(1))
            messageDataSource.confirmPending(chatId, any(), any(), true, ids.drop(2))
            messageDataSource.confirmPending(chatId, any(), any(), true, emptyList())
        }
    }

    @Test
    fun `nothing posts until every upload in the send has settled`() = runTest {
        val (delegate, uploads) = delegate()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        storeBehavior["c"] = { gate.await(); Result.success(BlobId("c".toByteArray())) }
        val chips = listOf("a", "b", "c").map { stage(uploads, it) }
        runCurrent()
        val ids = delegate.sendMedia(chatId, chips, "", null).getOrThrow()
        runCurrent()
        assertEquals(0, sent.size) // a and b are uploaded, but c, the slowest, holds the set back
        gate.complete(Unit)
        runCurrent()

        assertEquals(ids, sent.map { hex(it.first) })
    }

    @Test
    fun `a failed upload does not hold back the rest of the send`() = runTest {
        val (delegate, uploads) = delegate()
        storeBehavior["a"] = { Result.failure(IOException("offline")) }
        val chips = listOf("a", "b").map { stage(uploads, it) }
        val ids = delegate.sendMedia(chatId, chips, "", null).getOrThrow()
        runCurrent()

        assertEquals(listOf(ids[1]), sent.map { hex(it.first) })
        coVerify(exactly = 1) { messageDataSource.failPending(chatId, match { hex(it) == ids[0] }) }
    }

    @Test
    fun `a send that confirms at once holds its progress until the row has been seen`() = runTest {
        val (delegate, uploads) = delegate()
        val chip = stage(uploads, "a")
        runCurrent() // uploaded before the send, so the post confirms straight away
        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()

        assertEquals(1, sent.size)
        assertEquals(MediaSendProgress.Sending, delegate.progressOf(ids[0]))
        advanceTimeBy(MediaSendDelegate.SENDING_VISIBLE_MILLIS)
        runCurrent()
        assertEquals(MediaSendProgress.Sent, delegate.progressOf(ids[0]))
    }

    @Test
    fun `a failed upload fails only its row`() = runTest {
        val (delegate, uploads) = delegate()
        storeBehavior["b"] = { Result.failure(IOException("offline")) }
        val chips = listOf("a", "b", "c").map { stage(uploads, it) }
        val ids = delegate.sendMedia(chatId, chips, "", null).getOrThrow()
        runCurrent()

        assertEquals(listOf(ids[0], ids[2]), sent.map { hex(it.first) })
        coVerify(exactly = 1) { messageDataSource.failPending(chatId, match { hex(it) == ids[1] }) }
        assertEquals(setOf(ids[1]), records.keys) // kept for retry
    }

    @Test
    fun `a denied post settles the row and drops the stored photo`() = runTest {
        val (delegate, uploads) = delegate()
        sendResult = { Result.failure(SendMessageError.Denied()) }
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()

        coVerify { messageDataSource.denyPending(chatId, match { hex(it) == ids[0] }) }
        coVerify { messaging.rereadAfterDenied(chatId) }
        coVerify(exactly = 0) { messageDataSource.failPending(any(), any()) }
        assertNull(records[ids[0]])
        assertEquals(MediaSendProgress.Failed(false), delegate.progressOf(ids[0]))
    }

    @Test
    fun `a failed post fails the row and keeps the stored photo`() = runTest {
        val (delegate, uploads) = delegate()
        sendResult = { Result.failure(IOException("down")) }
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()

        coVerify { messageDataSource.failPending(chatId, match { hex(it) == ids[0] }) }
        assertNotNull(records[ids[0]]?.storedBlobIdHex)
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf(ids[0]))
    }

    /** The request errs after the server stored the photo, and the echo already sent its row. */
    @Test
    fun `a post that fails after its echo sent the row finishes as sent`() = runTest {
        val (delegate, uploads) = delegate()
        sendResult = { Result.failure(IOException("deadline")) }
        coEvery { messageDataSource.getPending(chatId, any()) } returns
            serverMessage(5).copy(deliveryStatus = DeliveryStatus.SENT)
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()

        coVerify(exactly = 0) { messageDataSource.failPending(any(), any()) }
        assertNull(records[ids[0]])
        advanceTimeBy(MediaSendDelegate.SENDING_VISIBLE_MILLIS)
        runCurrent()
        assertEquals(MediaSendProgress.Sent, delegate.progressOf(ids[0]))
    }

    @Test
    fun `a post denied after its echo sent the row finishes as sent`() = runTest {
        val (delegate, uploads) = delegate()
        sendResult = { Result.failure(SendMessageError.Denied()) }
        coEvery { messageDataSource.getPending(chatId, any()) } returns
            serverMessage(5).copy(deliveryStatus = DeliveryStatus.SENT)
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()

        coVerify(exactly = 0) { messageDataSource.denyPending(any(), any()) }
        coVerify(exactly = 0) { messaging.rereadAfterDenied(any()) }
        assertNull(records[ids[0]])
        advanceTimeBy(MediaSendDelegate.SENDING_VISIBLE_MILLIS)
        runCurrent()
        assertEquals(MediaSendProgress.Sent, delegate.progressOf(ids[0]))
    }

    /** The request errs and the row fails; the server had the photo, and a resync brings its echo. */
    @Test
    fun `a failed photo whose echo later sends its row finishes as sent`() = runTest {
        val sentRows = MutableStateFlow<Set<String>>(emptySet())
        every { messageDataSource.observeSentClientIds(self, any()) } answers {
            val asked = secondArg<Map<String, ChatId>>()
            sentRows.map { it intersect asked.keys }
        }
        val (delegate, uploads) = delegate()
        sendResult = { Result.failure(IOException("deadline")) }
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf(ids[0]))

        sentRows.value = setOf(ids[0])
        runCurrent()

        assertEquals(MediaSendProgress.Sent, delegate.progressOf(ids[0]))
        assertNull(records[ids[0]])
        assertEquals(1, sent.size) // settled by the echo, not by a second post
    }

    @Test
    fun `a failed photo stays failed while only another photo's row is sent`() = runTest {
        val sentRows = MutableStateFlow<Set<String>>(emptySet())
        every { messageDataSource.observeSentClientIds(self, any()) } answers {
            val asked = secondArg<Map<String, ChatId>>()
            sentRows.map { it intersect asked.keys }
        }
        val (delegate, uploads) = delegate()
        sendResult = { Result.failure(IOException("deadline")) }
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()

        sentRows.value = setOf("ffff")
        runCurrent()

        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf(ids[0]))
        assertNotNull(records[ids[0]])
    }

    @Test
    fun `the pending row falls back to source pixels before encoding finishes`() = runTest {
        val (delegate, uploads) = delegate()
        coEvery { encoder.encode(any(), any()) } coAnswers { delay(10_000); Result.failure(IOException()) }
        val chip = stage(uploads, "a")
        runCurrent()
        delegate.sendMedia(chatId, listOf(chip), "", null)
        val image = rendition(inserted.single()).blob?.image
        assertEquals(4000 to 3000, image?.width to image?.height)
    }

    @Test
    fun `retry posts a stored photo again under the same client id`() = runTest {
        val (delegate, uploads) = delegate()
        sendResult = { Result.failure(IOException("down")) }
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()
        sendResult = { Result.success(serverMessage(9)) }

        delegate.retryMedia(chatId, ids[0]).getOrThrow()
        runCurrent()

        assertEquals(listOf(ids[0], ids[0]), sent.map { hex(it.first) })
        coVerify(exactly = 1) { blobs.storeChatMediaUnfinalized(any(), any(), any(), any(), any()) }
        assertTrue(records.isEmpty())
    }

    @Test
    fun `sending a photo whose upload already failed uploads it again`() = runTest {
        val (delegate, uploads) = delegate()
        var attempts = 0
        storeBehavior["a"] = { if (attempts++ == 0) Result.failure(IOException("offline")) else Result.success(BlobId("a".toByteArray())) }
        val chip = stage(uploads, "a")
        runCurrent()
        assertTrue(uploads.current(chip) is ChatMediaUploadState.Failed)

        delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()

        assertEquals(1, sent.size)
        coVerify(exactly = 0) { messageDataSource.failPending(any(), any()) }
    }

    @Test
    fun `retry uploads the stored file again when nothing reached storage`() = runTest {
        val (delegate, uploads) = delegate()
        var attempts = 0
        storeBehavior["a"] = { if (attempts++ == 0) Result.failure(IOException("offline")) else Result.success(BlobId("a".toByteArray())) }
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()
        assertEquals(0, sent.size)

        delegate.retryMedia(chatId, ids[0]).getOrThrow()
        runCurrent()

        assertEquals(1, sent.size)
        coVerify(exactly = 1) { encoder.encode(any(), any()) }
        coVerify(exactly = 2) { blobs.storeChatMediaUnfinalized(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a moderation rejection is not retried and leaves the queue`() = runTest {
        val (delegate, uploads) = delegate()
        ready = {
            Result.failure(BlobRejectedException(BlobRejection(RejectionReason.MODERATION, ModerationResult.FlaggedCategory.entries.first())))
        }
        val ids = delegate.sendMedia(chatId, listOf(stage(uploads, "a")), "", null).getOrThrow()
        runCurrent()

        assertTrue(records.isEmpty())
        assertFalse(File(root, "pending-media/chip0.jpg").exists())
        assertTrue(delegate.retryMedia(chatId, ids[0]).isFailure)
        assertEquals(0, sent.size)
        coVerify { messageDataSource.failPending(chatId, match { hex(it) == ids[0] }) }
    }

    @Test
    fun `a photo that must be sealed is queued with its chat as the sealing target`() = runTest {
        val (delegate, uploads) = delegate()
        val sealed = uploads.stage(chatId, FakePhoto("a"), requireSealing = true)
        val plain = stage(uploads, "b")
        runCurrent()

        val ids = delegate.sendMedia(chatId, listOf(sealed, plain), "", null).getOrThrow()

        assertEquals("0101", records.getValue(ids[0]).sealedForHex)
        assertNull(records.getValue(ids[1]).sealedForHex)
        coVerify(exactly = 0) { blobs.storeChatMediaUnfinalized(match { String(it) == "a" }, any(), any(), any(), any()) }
    }

    @Test
    fun `an unstored entry that must be sealed is not uploaded plain after a restart`() = runTest {
        val (delegate, _) = delegate()
        File(root, "pending-media").mkdirs()
        File(root, "pending-media/old.jpg").writeBytes("a".toByteArray())
        records["aa"] = record("aa", stored = null).copy(sealedForHex = "0101")

        delegate.reconcilePendingMedia()
        delegate.retryMedia(chatId, "aa")
        runCurrent()

        assertEquals(0, sent.size)
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf("aa"))
        coVerify(exactly = 0) { blobs.storeChatMediaUnfinalized(any(), any(), any(), any(), any()) }
    }

    // region launch reconciliation

    private fun record(hex: String, stored: String?, file: String = "old.jpg") = PendingMediaRecord(
        clientIdHex = hex, chatIdHex = "0101", fileName = file, caption = null, replyToMessageId = null,
        storedBlobIdHex = stored, sealedForHex = null, width = 100, height = 50, blurhash = null,
        sizeBytes = 4, createdAt = 1,
    )

    @Test
    fun `an unstored entry is restored failed and waits for a retry`() = runTest {
        val (delegate, uploads) = delegate()
        File(root, "pending-media").mkdirs()
        File(root, "pending-media/old.jpg").writeBytes(byteArrayOf(1))
        records["aa"] = record("aa", stored = null)

        delegate.reconcilePendingMedia()
        runCurrent()

        assertEquals(0, sent.size)
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf("aa"))
        assertTrue(uploads.has("old"))
        assertTrue(records.containsKey("aa"))
    }

    @Test
    fun `a stored entry resumes and posts without being asked`() = runTest {
        val (delegate, _) = delegate()
        File(root, "pending-media").mkdirs()
        records["aa"] = record("aa", stored = "0909")

        delegate.reconcilePendingMedia()
        runCurrent()

        assertEquals(listOf("aa"), sent.map { hex(it.first) })
        coVerify(exactly = 0) { blobs.storeChatMediaUnfinalized(any(), any(), any(), any(), any()) }
        coVerify { messageDataSource.retryPending(chatId, "aa") }
        assertTrue(records.isEmpty())
    }

    @Test
    fun `an entry whose message is already in the chat is dropped`() = runTest {
        val (delegate, _) = delegate()
        File(root, "pending-media").mkdirs()
        File(root, "pending-media/old.jpg").writeBytes(byteArrayOf(1))
        records["aa"] = record("aa", stored = "0909")
        val arrived = serverMessage(12).copy(
            content = listOf(
                MessageContent.Media(
                    listOf(
                        com.flipcash.services.models.chat.MediaItem(
                            listOf(
                                com.flipcash.services.models.chat.MediaItemRendition(
                                    com.flipcash.services.models.chat.MediaItemRendition.Role.ORIGINAL,
                                    BlobId(byteArrayOf(9, 9)), null,
                                ),
                            ),
                        ),
                    ),
                    null,
                ),
            ),
        )
        coEvery { messageDataSource.getRecentSentBy(any(), any(), any()) } returns listOf(arrived)

        delegate.reconcilePendingMedia()
        runCurrent()

        assertEquals(0, sent.size)
        assertTrue(records.isEmpty())
        assertFalse(File(root, "pending-media/old.jpg").exists())
        coVerify { messageDataSource.confirmPending(chatId, any(), arrived, true, any()) }
    }

    @Test
    fun `an unstored entry whose file is gone is dropped`() = runTest {
        val (delegate, _) = delegate()
        records["aa"] = record("aa", stored = null)
        delegate.reconcilePendingMedia()
        runCurrent()
        assertTrue(records.isEmpty())
    }

    // endregion

    // region first-DM photo binding

    private val recipient = listOf<Byte>(8, 8)
    private val group = ChatId(byteArrayOf(6, 6))
    private val binding = DmPhotoBinding(self, recipient, chatId, mustSeal = false, rosterProof = group)

    /** Whether the binding holds, as the real guard would answer; every binding it is asked about. */
    private var cleared = true
    private val asked = ArrayList<DmPhotoBinding>()
    private var beforeSend: () -> Unit = {}
    /** Checks past this many are refused, for a binding that stops holding after a given step. */
    private var refuseAfter = Int.MAX_VALUE
    /** Runs inside each check, for a change that lands while it reads. */
    private var duringCheck: () -> Unit = {}
    private val guard = object : OutgoingEncryption by OutgoingEncryption.None {
        override suspend fun dmPhotoSealer(binding: DmPhotoBinding) =
            if (cleared) Result.success(null) else Result.failure(DmPhotoRefused("refused"))

        override suspend fun dmPhotoCleared(binding: DmPhotoBinding): Result<Unit> {
            asked += binding
            duringCheck()
            val holds = cleared && asked.size <= refuseAfter
            return if (holds) Result.success(Unit) else Result.failure(DmPhotoRefused("refused"))
        }

        override suspend fun prepare(
            chatId: ChatId,
            content: List<MessageContent>,
            wasEncrypted: Boolean,
            blobSealedFor: ChatId?,
        ): Result<Outgoing> {
            beforeSend()
            return OutgoingEncryption.None.prepare(chatId, content, wasEncrypted, blobSealedFor)
        }
    }

    private fun dmRecord(hex: String, stored: String?) =
        record(hex, stored).copy(dmOwnerHex = "0707", dmRecipientHex = "0808", dmRosterProofHex = "0606")

    @Test
    fun `a first-DM photo is queued with its binding and posted while it holds`() = runTest {
        val (delegate, uploads) = delegate(guard)
        val chip = uploads.stage(chatId, FakePhoto("a"), dm = binding)
        runCurrent()

        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()

        assertEquals(ids, sent.map { hex(it.first) })
        // Read back from the row it was queued under, the binding is the one it was staged with.
        assertEquals(binding, asked.last())
    }

    @Test
    fun `a first-DM photo whose binding no longer holds at the post is not sent`() = runTest {
        val (delegate, uploads) = delegate(guard)
        val chip = uploads.stage(chatId, FakePhoto("a"), dm = binding)
        runCurrent()
        // It holds when queued and stops holding before the post.
        refuseAfter = asked.size + 1

        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()

        assertEquals(0, sent.size)
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf(ids.single()))
        assertTrue(records.containsKey(ids.single()))
    }

    @Test
    fun `a binding that stops holding between prepare and send is not sent`() = runTest {
        val (delegate, uploads) = delegate(guard)
        val chip = uploads.stage(chatId, FakePhoto("a"), dm = binding)
        runCurrent()
        // The account switches while the content is being sealed into a message.
        beforeSend = { cleared = false }

        val ids = delegate.sendMedia(chatId, listOf(chip), "", null).getOrThrow()
        runCurrent()

        assertEquals(0, sent.size)
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf(ids.single()))
    }

    @Test
    fun `a first-DM photo whose binding fails when queued writes no row`() = runTest {
        val (delegate, uploads) = delegate(guard)
        val chip = uploads.stage(chatId, FakePhoto("a"), dm = binding)
        runCurrent()
        cleared = false

        assertIs<DmPhotoRefused>(delegate.sendMedia(chatId, listOf(chip), "", null).exceptionOrNull())
        runCurrent()
        assertTrue(records.isEmpty())
        assertEquals(0, sent.size)
    }

    @Test
    fun `an account switch during the queue check writes no row for the new account`() = runTest {
        val (delegate, uploads) = delegate(guard)
        val chip = uploads.stage(chatId, FakePhoto("a"), dm = binding)
        runCurrent()
        // The check passes for the account it began under, which is gone by the time it returns.
        duringCheck = { every { userManager.accountId } returns listOf<Byte>(9, 9) }

        assertIs<DmPhotoRefused>(delegate.sendMedia(chatId, listOf(chip), "", null).exceptionOrNull())
        runCurrent()
        assertTrue(records.isEmpty())
        assertEquals(0, sent.size)
    }

    @Test
    fun `a photo bound to another DM is refused before anything is queued`() = runTest {
        val (delegate, uploads) = delegate(guard)
        val chip = uploads.stage(chatId, FakePhoto("a"), dm = binding.copy(chatId = ChatId(byteArrayOf(2, 2))))
        runCurrent()

        assertIs<DmPhotoRefused>(delegate.sendMedia(chatId, listOf(chip), "", null).exceptionOrNull())
        assertTrue(records.isEmpty())
        assertEquals(0, sent.size)
    }

    @Test
    fun `a stored first-DM photo resumed after a restart is checked before it posts`() = runTest {
        val (delegate, _) = delegate(guard)
        File(root, "pending-media").mkdirs()
        records["aa"] = dmRecord("aa", stored = "0909")
        cleared = false

        delegate.reconcilePendingMedia()
        runCurrent()

        assertEquals(0, sent.size)
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf("aa"))
        assertEquals(binding, asked.single())

        // A manual retry once it holds again posts it.
        cleared = true
        delegate.retryMedia(chatId, "aa").getOrThrow()
        runCurrent()
        assertEquals(listOf("aa"), sent.map { hex(it.first) })
    }

    @Test
    fun `an unstored first-DM photo retried after a restart is not uploaded while its binding fails`() = runTest {
        val (delegate, _) = delegate(guard)
        File(root, "pending-media").mkdirs()
        File(root, "pending-media/old.jpg").writeBytes("a".toByteArray())
        records["aa"] = dmRecord("aa", stored = null)
        cleared = false

        delegate.reconcilePendingMedia()
        delegate.retryMedia(chatId, "aa")
        runCurrent()

        assertEquals(0, sent.size)
        assertEquals(MediaSendProgress.Failed(true), delegate.progressOf("aa"))
        coVerify(exactly = 0) { blobs.storeChatMediaUnfinalized(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a row with only half a binding is checked with an empty id, not sent unbound`() = runTest {
        val (delegate, _) = delegate(guard)
        File(root, "pending-media").mkdirs()
        records["aa"] = dmRecord("aa", stored = "0909").copy(dmRecipientHex = null)

        delegate.reconcilePendingMedia()
        runCurrent()

        // Both checks of the post see it; the real guard refuses an empty id.
        assertEquals(2, asked.size)
        assertTrue(asked.all { it.recipient.isEmpty() && it.owner == self })
    }

    // endregion

    private suspend fun MediaSendDelegate.progressOf(hex: String): MediaSendProgress? =
        observeMediaSendProgress().first()[hex]
}
