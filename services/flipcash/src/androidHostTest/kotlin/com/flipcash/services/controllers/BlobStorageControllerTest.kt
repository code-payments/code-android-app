package com.flipcash.services.controllers

import com.flipcash.services.BlobUploader
import com.flipcash.services.ForegroundGate
import com.flipcash.services.internal.extensions.withoutJpegMetadata
import com.flipcash.services.models.BlobNotReadyException
import com.flipcash.services.models.BlobRejectedException
import com.flipcash.services.models.blob.UploadReservation
import com.flipcash.services.models.blob.UploadTarget
import com.flipcash.services.models.ModerationResult
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.BlobState
import com.flipcash.services.models.chat.BlobStatus
import com.flipcash.services.models.chat.RejectionReason
import com.flipcash.services.repository.BlobStorageRepository
import com.flipcash.services.user.UserManager
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.utils.base58
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class BlobStorageControllerTest {

    private val repository = mockk<BlobStorageRepository>()
    private val uploader = mockk<BlobUploader>()
    private val userManager = mockk<UserManager>(relaxed = true)
    private val foreground = ForegroundGate { }
    private val controller = BlobStorageController(repository, uploader, userManager, foreground)

    private val blobId = BlobId(ByteArray(16) { 1 })
    private val target = UploadTarget(
        method = UploadTarget.Method.PUT,
        url = "https://storage.example/upload",
        headers = emptyMap(),
        formFields = emptyMap(),
        expiresAt = Instant.fromEpochSeconds(10_000),
    )

    private fun stubOwner() {
        val keyPair = mockk<Ed25519.KeyPair>(relaxed = true)
        val cluster = mockk<AccountCluster>(relaxed = true) {
            every { authority } returns mockk { every { this@mockk.keyPair } returns keyPair }
        }
        every { userManager.accountCluster } returns cluster
    }

    // The sealed model only represents terminal outcomes; non-terminal polls surface as an empty
    // getBlobs list (the service filters PENDING/PROCESSING out), so tests model those with emptyList().
    private fun readyBlob() = BlobState.Ready(id = blobId, metadata = mockk(relaxed = true))
    private fun rejectedBlob() = BlobState.Rejected(
        id = blobId,
        reason = BlobRejection(RejectionReason.UNKNOWN, ModerationResult.FlaggedCategory.NONE),
    )

    private fun happyPathStubs() {
        coEvery { repository.initiateExternalUpload(any(), any(), any()) } returns
            Result.success(UploadReservation(blobId, target))
        coEvery { uploader.upload(any(), any(), any()) } returns Result.success(Unit)
        coEvery { repository.completeExternalUpload(any(), any()) } returns Result.success(BlobStatus.PROCESSING)
    }

    @Test
    fun `upload fails when there is no account cluster`() = runTest {
        every { userManager.accountCluster } returns null

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { repository.initiateExternalUpload(any(), any(), any()) }
    }

    @Test
    fun `upload returns the blob id once READY`() = runTest {
        stubOwner()
        happyPathStubs()
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(readyBlob()))

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertEquals(blobId, result.getOrNull())
    }

    @Test
    fun `upload polls until the blob becomes READY`() = runTest {
        stubOwner()
        happyPathStubs()
        coEvery { repository.getBlobs(any(), any(), any()) } returnsMany listOf(
            // Non-terminal polls resolve to an empty list; the controller keeps polling.
            Result.success(emptyList()),
            Result.success(emptyList()),
            Result.success(listOf(readyBlob())),
        )

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertEquals(blobId, result.getOrNull())
        coVerify(exactly = 3) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `upload fails with BlobRejectedException when the blob is REJECTED`() = runTest {
        stubOwner()
        happyPathStubs()
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(rejectedBlob()))

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertIs<BlobRejectedException>(result.exceptionOrNull())
    }

    @Test
    fun `upload times out with BlobNotReadyException when never READY`() = runTest {
        stubOwner()
        happyPathStubs()
        // Never terminal — every poll resolves to an empty list until the timeout trips.
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(emptyList())

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertIs<BlobNotReadyException>(result.exceptionOrNull())
    }

    @Test
    fun `upload fails and does not PUT when initiate fails`() = runTest {
        stubOwner()
        coEvery { repository.initiateExternalUpload(any(), any(), any()) } returns
            Result.failure(RuntimeException("initiate denied"))

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { uploader.upload(any(), any(), any()) }
    }

    @Test
    fun `upload fails and does not complete when the byte upload fails`() = runTest {
        stubOwner()
        coEvery { repository.initiateExternalUpload(any(), any(), any()) } returns
            Result.success(UploadReservation(blobId, target))
        coEvery { uploader.upload(any(), any(), any()) } returns Result.failure(RuntimeException("network"))

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { repository.completeExternalUpload(any(), any()) }
    }

    @Test
    fun `upload still succeeds when the advisory complete call fails`() = runTest {
        stubOwner()
        coEvery { repository.initiateExternalUpload(any(), any(), any()) } returns
            Result.success(UploadReservation(blobId, target))
        coEvery { uploader.upload(any(), any(), any()) } returns Result.success(Unit)
        coEvery { repository.completeExternalUpload(any(), any()) } returns
            Result.failure(RuntimeException("complete failed"))
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(readyBlob()))

        val result = controller.upload(byteArrayOf(1, 2, 3), "image/png")

        assertEquals(blobId, result.getOrNull())
    }

    @Test
    fun `upload strips EXIF metadata and reserves the stripped size`() = runTest {
        stubOwner()
        val jpegWithExif = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0x00, 0x11) +
            "Exif\u0000\u0000GPS 51.5N".toByteArray() +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val stripped = jpegWithExif.withoutJpegMetadata()
        check(stripped.size < jpegWithExif.size) { "fixture must actually carry a stripped segment" }

        val sizes = mutableListOf<Long>()
        coEvery { repository.initiateExternalUpload(any(), capture(sizes), any()) } returns
            Result.success(UploadReservation(blobId, target))
        val uploadedBytes = slot<ByteArray>()
        coEvery { uploader.upload(capture(uploadedBytes), any(), any()) } returns Result.success(Unit)
        coEvery { repository.completeExternalUpload(any(), any()) } returns Result.success(BlobStatus.PROCESSING)
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(readyBlob()))

        val result = controller.upload(jpegWithExif, "image/jpeg")

        assertEquals(blobId, result.getOrNull())
        assertContentEquals(stripped, uploadedBytes.captured)
        assertEquals(stripped.size.toLong(), sizes.single())
    }

    @Test
    fun `refreshMetadata returns only READY blobs that carry metadata`() = runTest {
        stubOwner()
        val withMetadata = BlobId(ByteArray(16) { 2 })
        val withoutMetadata = BlobId(ByteArray(16) { 3 })
        val metadata = BlobMetadata(
            mimeType = "image/jpeg",
            sizeBytes = 48_213,
            downloadUrl = "https://blobs.example/b1",
            image = null,
        )
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(
            listOf(
                BlobState.Ready(withMetadata, metadata),
                // Final for an upload, but nothing to replace a stored copy's metadata with.
                BlobState.Ready(withoutMetadata, metadata = null),
                rejectedBlob(),
            )
        )

        val refreshed = controller.refreshMetadata(
            listOf(withMetadata, withoutMetadata, blobId),
            BlobAccessContext.Owned,
        )

        assertEquals(mapOf(withMetadata.bytes.base58 to metadata), refreshed.getOrNull())
    }

    @Test
    fun `getUploadPolicy fails without an account`() = runTest {
        every { userManager.accountCluster } returns null

        assertTrue(controller.getUploadPolicy().isFailure)
        coVerify(exactly = 0) { repository.getUploadPolicy(any()) }
    }
}
