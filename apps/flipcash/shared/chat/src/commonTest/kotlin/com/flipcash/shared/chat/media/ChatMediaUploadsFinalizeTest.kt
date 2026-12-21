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
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.hours

/**
 * How a chip takes the outcome of the wait on its stored blob. Whether the event stream or a
 * GetBlobs poll settled that wait is BlobStorageController's business, tested in services.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatMediaUploadsFinalizeTest {

    private val root = tempRoot()

    private val chatId = ChatId(byteArrayOf(1))
    private val blobId = BlobId(byteArrayOf(9, 9))
    private val jpeg = byteArrayOf(1, 2, 3, 4)
    private val stored = UploadedPhoto(blobId, 100, 50, null, 4, null)

    private val moderated = BlobRejection(RejectionReason.MODERATION, ModerationResult.FlaggedCategory.entries.first())

    /** The wait on the stored blob; the test completes it with the server's outcome. */
    private val outcome = CompletableDeferred<Result<BlobId>>()

    private val blobs = mockk<BlobStorageCoordinator> {
        every { policy } returns MutableStateFlow(
            UploadPolicy(
                version = "v1",
                ttl = 1.hours,
                mimeTypeConstraints = listOf(MimeTypeConstraints("image/jpeg", 1_000_000, null)),
                encrypted = EncryptedConstraints(1_000_000, null),
            )
        )
        coEvery { storeChatMediaUnfinalized(any(), any(), any(), any(), any()) } returns Result.success(blobId)
        coEvery { awaitChatMediaReady(blobId) } coAnswers { outcome.await() }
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

    // B1, B4
    @Test
    fun `a ready blob leaves the stored photo as the chip's only record`() = runTest {
        val (uploads, id) = processing()

        outcome.complete(Result.success(blobId))
        runCurrent()

        // UploadedPhoto is what MediaSendDelegate posts and persists; finalizing adds nothing to it.
        val uploaded = assertIs<ChatMediaUploadState.Uploaded>(uploads.current(id))
        assertEquals(stored, uploaded.photo)
    }

    // B2
    @Test
    fun `a rejected blob fails the chip for good and keeps its rejection`() = runTest {
        val (uploads, id) = processing()

        outcome.complete(Result.failure(BlobRejectedException(moderated)))
        runCurrent()

        val failed = assertIs<ChatMediaUploadState.Failed>(uploads.current(id))
        assertEquals(moderated, assertIs<BlobRejectedException>(failed.cause).rejection)
        assertFalse(failed.retryable)
        assertEquals(stored, failed.stored)
    }

    @Test
    fun `a chip removed while processing stays removed`() = runTest {
        val (uploads, id) = processing()
        uploads.remove(id)
        runCurrent()

        outcome.complete(Result.success(blobId))
        runCurrent()

        assertEquals(null, uploads.current(id))
        assertFalse(uploads.has(id))
    }
}
