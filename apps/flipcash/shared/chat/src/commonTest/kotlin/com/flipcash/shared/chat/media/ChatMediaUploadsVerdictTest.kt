package com.flipcash.shared.chat.media

import com.flipcash.app.blob.BlobStorageCoordinator
import com.flipcash.app.blob.ChatMediaEncoder
import com.flipcash.services.models.BlobRejectedException
import com.flipcash.services.models.ModerationResult
import com.flipcash.services.models.blob.EncryptedConstraints
import com.flipcash.services.models.blob.MimeTypeConstraints
import com.flipcash.services.models.blob.UploadPolicy
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.RejectionReason
import com.flipcash.shared.chat.internal.OutgoingEncryption
import com.flipcash.shared.chat.testing.FakePhoto
import com.flipcash.shared.chat.testing.tempRoot
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * The event stream's verdict on a stored photo settles its chip as soon as it lands, racing the
 * GetBlobs poll that still runs underneath it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatMediaUploadsVerdictTest {

    private val root = tempRoot()

    private val chatId = ChatId(byteArrayOf(1))
    private val blobId = BlobId(byteArrayOf(9, 9))
    private val jpeg = byteArrayOf(1, 2, 3, 4)
    private val stored = UploadedPhoto(blobId, 100, 50, null, 4, null)

    private val moderated = BlobRejection(RejectionReason.MODERATION, ModerationResult.FlaggedCategory.entries.first())

    /** Set when the poll a verdict outran is cancelled. */
    private val pollCancelled = CompletableDeferred<Unit>()

    private val blobs = mockk<BlobStorageCoordinator> {
        every { policy } returns MutableStateFlow(
            UploadPolicy(
                version = "v1",
                ttl = 1.hours,
                mimeTypeConstraints = listOf(MimeTypeConstraints("image/jpeg", 1_000_000, null)),
                encrypted = EncryptedConstraints(1_000_000, null),
            )
        )
        coEvery { storeChatMediaUnfinalized(any(), any(), any(), any()) } returns Result.success(blobId)
        // The server is slow to finalize: no poll answers until the test says so.
        coEvery { awaitChatMediaReady(any()) } coAnswers {
            try {
                awaitCancellation()
            } finally {
                pollCancelled.complete(Unit)
            }
        }
    }

    private fun TestScope.uploads() = ChatMediaUploads(
        directory = { File(root, "pending-media") },
        encoder = mockk<ChatMediaEncoder> {
            coEvery { encode(any(), any()) } returns Result.success(ChatMediaEncoder.Encoded(jpeg, 100, 50))
        },
        blobs = blobs,
        outgoing = OutgoingEncryption.None,
        sourceSize = { 4000 to 3000 },
        blurhashOf = { "HASH" },
        photos = { error("tests stage photos directly") },
        scope = backgroundScope,
        newId = { "chip" },
    )

    /** A chip whose bytes are stored and which the server has not finished. */
    private fun TestScope.processing(): Pair<ChatMediaUploads, String> {
        val uploads = uploads()
        val id = uploads.stage(chatId, FakePhoto("1"))
        runCurrent()
        assertEquals(ChatMediaUploadState.Processing(stored), uploads.current(id))
        return uploads to id
    }

    // B1
    @Test
    fun `a READY verdict uploads a processing chip without waiting on the poll`() = runTest {
        val (uploads, id) = processing()

        uploads.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(ChatMediaUploadState.Uploaded(stored), uploads.current(id))
        assertTrue(pollCancelled.isCompleted, "the poll the verdict outran is stopped")
    }

    // B2
    @Test
    fun `a REJECTED verdict fails the chip the way a rejected poll does`() = runTest {
        val (uploads, id) = processing()

        uploads.settled(BlobVerdict.Rejected(blobId, moderated))
        runCurrent()

        val failed = assertIs<ChatMediaUploadState.Failed>(uploads.current(id))
        assertEquals(moderated, assertIs<BlobRejectedException>(failed.cause).rejection)
        assertFalse(failed.retryable)
        assertEquals(stored, failed.stored)
    }

    // B3
    @Test
    fun `with no verdict the poll still finishes the chip`() = runTest {
        coEvery { blobs.awaitChatMediaReady(blobId) } coAnswers {
            delay(6.seconds)
            Result.success(blobId)
        }
        val uploads = uploads()
        val id = uploads.stage(chatId, FakePhoto("1"))
        runCurrent()
        assertEquals(ChatMediaUploadState.Processing(stored), uploads.current(id))

        advanceTimeBy(6.seconds + 1.seconds)

        assertEquals(ChatMediaUploadState.Uploaded(stored), uploads.current(id))
        coVerify(exactly = 1) { blobs.awaitChatMediaReady(blobId) }
    }

    // B3
    @Test
    fun `a verdict that landed before the chip was waiting is left to the poll`() = runTest {
        coEvery { blobs.awaitChatMediaReady(blobId) } returns Result.success(blobId)
        val uploads = uploads()

        uploads.settled(BlobVerdict.Rejected(blobId, moderated))
        val id = uploads.stage(chatId, FakePhoto("1"))
        runCurrent()

        assertEquals(ChatMediaUploadState.Uploaded(stored), uploads.current(id))
    }

    // B4
    @Test
    fun `a READY verdict leaves the stored photo as the chip's only record`() = runTest {
        val (uploads, id) = processing()

        uploads.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        // UploadedPhoto is what MediaSendDelegate posts and persists; the verdict adds nothing to it.
        val uploaded = assertIs<ChatMediaUploadState.Uploaded>(uploads.current(id))
        assertEquals(stored, uploaded.photo)
    }

    // B6
    @Test
    fun `a verdict for a blob no chip waits on is ignored without a call`() = runTest {
        val (uploads, id) = processing()

        uploads.settled(BlobVerdict.Ready(BlobId(byteArrayOf(7, 7))))
        uploads.settled(BlobVerdict.Rejected(BlobId(byteArrayOf(7, 7)), moderated))
        runCurrent()

        assertEquals(ChatMediaUploadState.Processing(stored), uploads.current(id))
        coVerify(exactly = 1) { blobs.storeChatMediaUnfinalized(any(), any(), any(), any()) }
        coVerify(exactly = 1) { blobs.awaitChatMediaReady(any()) }

        // The chip's own blob still settles it.
        uploads.settled(BlobVerdict.Ready(blobId))
        runCurrent()
        assertEquals(ChatMediaUploadState.Uploaded(stored), uploads.current(id))
    }

    // B6
    @Test
    fun `a verdict after the chip settled changes nothing`() = runTest {
        val (uploads, id) = processing()
        uploads.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        uploads.settled(BlobVerdict.Rejected(blobId, moderated))
        runCurrent()

        assertEquals(ChatMediaUploadState.Uploaded(stored), uploads.current(id))
    }

    @Test
    fun `a verdict for a removed chip does not bring it back`() = runTest {
        val (uploads, id) = processing()
        uploads.remove(id)
        runCurrent()

        uploads.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(null, uploads.current(id))
        assertFalse(uploads.has(id))
    }

    @Test
    fun `a retried chip waits on the stream again`() = runTest {
        coEvery { blobs.awaitChatMediaReady(blobId) } returns Result.failure(IllegalStateException("offline"))
        val uploads = uploads()
        val id = uploads.stage(chatId, FakePhoto("1"))
        runCurrent()
        assertIs<ChatMediaUploadState.Failed>(uploads.current(id))

        coEvery { blobs.awaitChatMediaReady(blobId) } coAnswers { awaitCancellation() }
        uploads.retry(id)
        runCurrent()
        uploads.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(ChatMediaUploadState.Uploaded(stored), uploads.current(id))
    }
}
