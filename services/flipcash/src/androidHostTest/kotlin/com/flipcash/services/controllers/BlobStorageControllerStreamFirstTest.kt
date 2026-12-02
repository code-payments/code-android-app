package com.flipcash.services.controllers

import com.flipcash.services.BlobUploader
import com.flipcash.services.EventStreamLiveness
import com.flipcash.services.ForegroundGate
import com.flipcash.services.models.BlobNotReadyException
import com.flipcash.services.models.BlobRejectedException
import com.flipcash.services.models.ModerationResult
import com.flipcash.services.models.blob.UploadReservation
import com.flipcash.services.models.blob.UploadTarget
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.BlobState
import com.flipcash.services.models.chat.BlobStatus
import com.flipcash.services.models.chat.BlobVerdict
import com.flipcash.services.models.chat.RejectionReason
import com.flipcash.services.repository.BlobStorageRepository
import com.flipcash.services.user.UserManager
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.accounts.AccountCluster
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Instant

/**
 * A blob's wait ends on the event stream's verdict; GetBlobs polls only when the stream is down,
 * drops, or stays silent for [BlobStorageController.STREAM_GRACE].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BlobStorageControllerStreamFirstTest {

    private val repository = mockk<BlobStorageRepository>()
    private val uploader = mockk<BlobUploader>()
    private val userManager = mockk<UserManager>(relaxed = true)
    private val verdicts = BlobVerdicts()
    private val stream = MutableStateFlow(true)
    private val liveness = object : EventStreamLiveness {
        override val live: StateFlow<Boolean> = stream
    }

    private val blobId = BlobId(ByteArray(16) { 7 })
    private val target = UploadTarget(
        method = UploadTarget.Method.PUT,
        url = "https://storage.example/upload",
        headers = emptyMap(),
        formFields = emptyMap(),
        expiresAt = Instant.fromEpochSeconds(10_000),
    )
    private val moderated = BlobRejection(RejectionReason.MODERATION, ModerationResult.FlaggedCategory.NONE)

    private fun controller(foreground: ForegroundGate = ForegroundGate { }) =
        BlobStorageController(repository, uploader, userManager, foreground, verdicts, liveness)

    init {
        val keyPair = mockk<Ed25519.KeyPair>(relaxed = true)
        val cluster = mockk<AccountCluster>(relaxed = true) {
            every { authority } returns mockk { every { this@mockk.keyPair } returns keyPair }
        }
        every { userManager.accountCluster } returns cluster
        coEvery { repository.initiateExternalUpload(any(), any(), any(), any()) } returns
            Result.success(UploadReservation(blobId, target))
        coEvery { uploader.upload(any(), any(), any(), any()) } returns Result.success(Unit)
        coEvery { repository.completeExternalUpload(any(), any()) } returns Result.success(BlobStatus.PROCESSING)
        // Unless a test says otherwise, the blob is still processing at every read.
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(emptyList())
    }

    private fun ready() = BlobState.Ready(id = blobId, metadata = mockk(relaxed = true))

    private fun getBlobsNeverAnswers() {
        coEvery { repository.getBlobs(any(), any(), any()) } coAnswers { awaitCancellation() }
    }

    private fun TestScope.chatPhoto() = async { controller().uploadChatMedia(byteArrayOf(1), "image/jpeg") }
    private fun TestScope.avatar() = async { controller().upload(byteArrayOf(1), "image/png") }

    // MARK: - Settled by the stream -

    @Test
    fun `a chat photo settles on the stream's verdict without reading GetBlobs`() = runTest {
        val upload = chatPhoto()
        advanceTimeBy(1_000)

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(blobId, upload.await().getOrNull())
        assertEquals(1_000L, testScheduler.currentTime)
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a generic upload settles on the stream's verdict without reading GetBlobs`() = runTest {
        val upload = avatar()
        advanceTimeBy(1_000)

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(blobId, upload.await().getOrNull())
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a verdict that lands before the upload is marked complete still settles the wait`() = runTest {
        coEvery { repository.completeExternalUpload(any(), any()) } coAnswers {
            verdicts.settled(BlobVerdict.Ready(blobId))
            Result.success(BlobStatus.PROCESSING)
        }

        val result = controller().uploadChatMedia(byteArrayOf(1), "image/jpeg")

        assertEquals(blobId, result.getOrNull())
        assertEquals(0L, testScheduler.currentTime)
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a verdict in hand before the stream drops settles the wait without reading GetBlobs`() =
        runTest(UnconfinedTestDispatcher()) {
            coEvery { repository.completeExternalUpload(any(), any()) } coAnswers {
                verdicts.settled(BlobVerdict.Ready(blobId))
                stream.value = false
                Result.success(BlobStatus.PROCESSING)
            }

            val result = controller().uploadChatMedia(byteArrayOf(1), "image/jpeg")

            assertEquals(blobId, result.getOrNull())
            coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
        }

    @Test
    fun `a rejection from the stream fails the wait with its reason`() = runTest {
        val upload = chatPhoto()
        runCurrent()

        verdicts.settled(BlobVerdict.Rejected(blobId, moderated))
        runCurrent()

        assertEquals(moderated, assertIs<BlobRejectedException>(upload.await().exceptionOrNull()).rejection)
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `two waits on one blob both take its verdict`() = runTest {
        getBlobsNeverAnswers()
        val first = async { controller().awaitChatMediaReady(blobId) }
        val second = async { controller().awaitChatMediaReady(blobId) }
        runCurrent()

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(blobId, first.await().getOrNull())
        assertEquals(blobId, second.await().getOrNull())
    }

    @Test
    fun `a verdict for another blob leaves the wait open`() = runTest {
        val upload = chatPhoto()
        runCurrent()

        verdicts.settled(BlobVerdict.Ready(BlobId(byteArrayOf(5))))
        runCurrent()

        assertFalse(upload.isCompleted)
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
        upload.cancel()
    }

    // MARK: - Falling back to GetBlobs -

    @Test
    fun `a silent live stream starts the poll after the grace and the poll finalizes the blob`() = runTest {
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(ready()))
        val upload = chatPhoto()

        advanceTimeBy(2_999)
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }

        advanceUntilIdle()
        assertEquals(blobId, upload.await().getOrNull())
        assertEquals(3_000L, testScheduler.currentTime)
        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a silent live stream starts the generic poll after the grace too`() = runTest {
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(ready()))

        val result = controller().upload(byteArrayOf(1), "image/png")

        assertEquals(blobId, result.getOrNull())
        assertEquals(3_000L, testScheduler.currentTime)
        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `with the stream down the poll starts at once`() = runTest {
        stream.value = false
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(ready()))

        val result = controller().uploadChatMedia(byteArrayOf(1), "image/jpeg")

        assertEquals(blobId, result.getOrNull())
        assertEquals(0L, testScheduler.currentTime)
        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a stream that drops during the grace starts the poll at once`() = runTest {
        val upload = chatPhoto()
        advanceTimeBy(1_000)
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }

        stream.value = false
        runCurrent()

        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }
        assertEquals(1_000L, testScheduler.currentTime)
        upload.cancel()
    }

    @Test
    fun `the poll keeps its cadence and budget once it starts`() = runTest {
        val result = controller().uploadChatMedia(byteArrayOf(1), "image/jpeg")

        assertIs<BlobNotReadyException>(result.exceptionOrNull())
        coVerify(exactly = 30) { repository.getBlobs(any(), any(), any()) }
        // The grace, then thirty polls two seconds apart.
        assertEquals(3_000L + 58_000L, testScheduler.currentTime)
    }

    @Test
    fun `a processing read keeps the poll going`() = runTest {
        stream.value = false
        coEvery { repository.getBlobs(any(), any(), any()) } returnsMany listOf(
            Result.success(emptyList()),
            Result.success(listOf(ready())),
        )

        val result = controller().uploadChatMedia(byteArrayOf(1), "image/jpeg")

        assertEquals(blobId, result.getOrNull())
        coVerify(exactly = 2) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `the stream's verdict still wins after the poll has started`() = runTest {
        stream.value = false
        val upload = chatPhoto()
        advanceTimeBy(5_000)
        coVerify(exactly = 3) { repository.getBlobs(any(), any(), any()) }

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()
        assertEquals(blobId, upload.await().getOrNull())

        // The poll stopped with the wait.
        advanceUntilIdle()
        coVerify(exactly = 3) { repository.getBlobs(any(), any(), any()) }
    }

    // MARK: - Retry of a blob stored earlier -

    @Test
    fun `a retry reads GetBlobs once up front`() = runTest {
        coEvery { repository.getBlobs(any(), any(), any()) } returns Result.success(listOf(ready()))

        val result = controller().awaitChatMediaReady(blobId)

        assertEquals(blobId, result.getOrNull())
        assertEquals(0L, testScheduler.currentTime)
        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a retry's up-front read counts toward the poll budget`() = runTest {
        val result = controller().awaitChatMediaReady(blobId)

        assertIs<BlobNotReadyException>(result.exceptionOrNull())
        coVerify(exactly = 30) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a retry whose read finds the blob still processing waits on the stream`() = runTest {
        val wait = async { controller().awaitChatMediaReady(blobId) }
        runCurrent()
        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(blobId, wait.await().getOrNull())
        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }
    }

    // MARK: - Awaits that never answer -

    @Test
    fun `a retry read that never answers does not hold back the verdict`() = runTest {
        getBlobsNeverAnswers()
        val wait = async { controller().awaitChatMediaReady(blobId) }
        runCurrent()

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(blobId, wait.await().getOrNull())
    }

    @Test
    fun `a poll read that never answers does not hold back the verdict`() = runTest {
        getBlobsNeverAnswers()
        val upload = chatPhoto()
        advanceTimeBy(10_000)
        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(blobId, upload.await().getOrNull())
    }

    @Test
    fun `a foreground that never comes does not hold back the verdict`() = runTest {
        stream.value = false
        val upload = async {
            controller(ForegroundGate { awaitCancellation() }).uploadChatMedia(byteArrayOf(1), "image/jpeg")
        }
        advanceTimeBy(10_000)

        verdicts.settled(BlobVerdict.Ready(blobId))
        runCurrent()

        assertEquals(blobId, upload.await().getOrNull())
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
    }

    @Test
    fun `a stream that never answers and never drops still hands over to the poll`() = runTest {
        // Neither the verdict nor a change of liveness ever comes; only the grace bounds the wait.
        val upload = chatPhoto()

        advanceTimeBy(3_001)

        coVerify(exactly = 1) { repository.getBlobs(any(), any(), any()) }
        upload.cancel()
    }

    // MARK: - Watches close -

    @Test
    fun `a wait that ends closes its watch`() = runTest {
        val upload = chatPhoto()
        runCurrent()
        verdicts.settled(BlobVerdict.Ready(blobId))
        upload.await()

        assertEquals(0, verdicts.openWatches)
    }

    @Test
    fun `a cancelled wait closes its watch`() = runTest {
        val upload = chatPhoto()
        runCurrent()
        assertEquals(1, verdicts.openWatches)

        upload.cancel()
        runCurrent()

        assertEquals(0, verdicts.openWatches)
    }

    @Test
    fun `a store that fails closes its watch`() = runTest {
        coEvery { uploader.upload(any(), any(), any(), any()) } returns Result.failure(RuntimeException("offline"))

        val result = controller().storeChatMedia(byteArrayOf(1), "image/jpeg")

        assertFalse(result.isSuccess)
        assertEquals(0, verdicts.openWatches)
    }

    @Test
    fun `a wait with no account closes the watch its store left`() = runTest {
        controller().storeChatMedia(byteArrayOf(1), "image/jpeg")
        assertEquals(1, verdicts.openWatches)
        every { userManager.accountCluster } returns null

        val result = controller().awaitChatMediaReady(blobId)

        assertFalse(result.isSuccess)
        assertEquals(0, verdicts.openWatches)
    }

    @Test
    fun `a stored blob's wait takes the watch its store opened`() = runTest {
        // Store and wait run on different controller instances, as they do in the app.
        controller().storeChatMedia(byteArrayOf(1), "image/jpeg")
        verdicts.settled(BlobVerdict.Ready(blobId))

        val result = controller().awaitChatMediaReady(blobId)

        assertEquals(blobId, result.getOrNull())
        coVerify(exactly = 0) { repository.getBlobs(any(), any(), any()) }
    }
}
