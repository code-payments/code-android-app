package com.flipcash.services.controllers

import com.flipcash.services.BlobUploader
import com.flipcash.services.EventStreamLiveness
import com.flipcash.services.ForegroundGate
import com.flipcash.services.internal.extensions.withoutJpegMetadata
import com.flipcash.services.models.BlobNotReadyException
import com.flipcash.services.models.BlobRejectedException
import com.flipcash.services.models.BlobStoreRefused
import com.flipcash.services.models.GetBlobsError
import com.flipcash.services.models.InitiateExternalUploadError
import com.flipcash.services.models.blob.UploadPolicy
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.BlobState
import com.flipcash.services.models.chat.BlobVerdict
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.blob.UploadReservation
import com.flipcash.services.repository.BlobStorageRepository
import com.flipcash.services.user.UserManager
import com.getcode.ed25519kmp.Ed25519
import com.getcode.utils.base58
import com.getcode.utils.trace
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Client for blob-storage uploads. [upload] performs the entire direct-to-storage handshake behind a
 * single call — reserve, PUT/POST the bytes, advise completion, and poll until the blob is READY —
 * returning the durable [BlobId] to hand to e.g. `ProfileController.setProfilePicture`. Callers use
 * [getUploadPolicy] up front to filter selection and validate size before uploading.
 *
 * Photos for a chat use [uploadChatMedia] or, when sealed for the chat, [uploadSealed].
 *
 * Every wait for READY listens to the event stream's verdict first, through [BlobVerdicts], and
 * polls GetBlobs only as a fallback (see [finalize]).
 */
class BlobStorageController @Inject constructor(
    private val repository: BlobStorageRepository,
    private val uploader: BlobUploader,
    private val userManager: UserManager,
    private val foreground: ForegroundGate,
    private val verdicts: BlobVerdicts = BlobVerdicts(),
    private val liveness: EventStreamLiveness = EventStreamLiveness.Down,
) {

    companion object {
        private const val TAG = "BlobStorageController"

        private val POLL_INTERVAL = 500.milliseconds
        private val POLL_TIMEOUT = 30.seconds
        private val POLL_BUDGET = (POLL_TIMEOUT / POLL_INTERVAL).toInt()

        /**
         * How long a wait listens to a live event stream alone before it also polls GetBlobs. The
         * stream reports READY and REJECTED as they happen, so a poll inside this window would
         * only repeat what the stream is about to say.
         */
        internal val STREAM_GRACE = 3.seconds

        // Chat media finalizes slower than an avatar (moderation, and for sealed bytes nothing to
        // transcode), and a user may background the app mid-send. So it polls on a poll budget
        // rather than wall time, and only while foregrounded.
        internal val CHAT_MEDIA_POLL_INTERVAL = 2.seconds
        internal const val CHAT_MEDIA_POLL_BUDGET = 30

        const val MIME_SEALED = "application/octet-stream"

        /** XChaCha20-Poly1305 framing on a sealed blob: 24-byte nonce plus 16-byte tag. */
        const val SEAL_OVERHEAD = 40
    }

    /** The server's current upload constraints (accepted MIME types + size ceilings). */
    suspend fun getUploadPolicy(): Result<UploadPolicy> {
        val owner = owner() ?: return noAccount()
        return repository.getUploadPolicy(owner)
    }

    /**
     * Uploads [bytes] to storage and returns the READY [BlobId]. Reserves a presigned target,
     * PUTs/POSTs the bytes directly to storage, signals completion, and polls until the server
     * finishes validating/transcoding — so callers never orchestrate the individual steps.
     *
     * [onProgress] reports `(sentBytes, totalBytes)` of the upload itself.
     */
    suspend fun upload(
        bytes: ByteArray,
        mimeType: String,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Result<BlobId> {
        val owner = owner() ?: return noAccount()

        // Strip EXIF/GPS/XMP here, at the choke point every upload passes through, rather than
        // trusting each call site to have already re-encoded its bytes clean. The reservation
        // signs the byte count, so this must run before it — the size reserved has to match the
        // size actually uploaded.
        val bytes = bytes.withoutJpegMetadata()

        val reservation = repository.initiateExternalUpload(mimeType, bytes.size.toLong(), owner)
            .getOrElse { return Result.failure(it) }

        val stored = store(bytes, mimeType, reservation, owner, onProgress).getOrElse { return Result.failure(it) }
        return awaitReady(stored, owner)
    }

    /**
     * [upload] for a photo going into a chat: same handshake, but finalization polls the way chat
     * media needs (see [awaitChatMediaReady]). Plaintext, so the server can moderate it.
     */
    suspend fun uploadChatMedia(
        bytes: ByteArray,
        mimeType: String,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Result<BlobId> {
        val stored = storeChatMedia(bytes, mimeType, onProgress).getOrElse { return Result.failure(it) }
        return awaitChatMediaReady(stored)
    }

    /**
     * The first half of [uploadChatMedia]: reserve, PUT/POST and signal completion, without waiting
     * for the server to finalize. Success means the bytes are in storage under the returned id;
     * [awaitChatMediaReady] finishes the job. A caller that must tell "never stored" from "stored
     * but not ready yet" — to re-upload in one case and only re-poll in the other — uses the pair.
     *
     * [guard], when given, runs before the reservation and again right before the bytes go up; a
     * failure, or an account switch since the reservation, stops the store with
     * [BlobStoreRefused] and nothing uploaded.
     */
    suspend fun storeChatMedia(
        bytes: ByteArray,
        mimeType: String,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null,
        guard: StoreGuard? = null,
    ): Result<BlobId> {
        guard?.check()?.onFailure { return Result.failure(BlobStoreRefused(it)) }
        val owner = owner() ?: return noAccount()
        val bytes = bytes.withoutJpegMetadata()

        val reservation = repository.initiateExternalUpload(mimeType, bytes.size.toLong(), owner)
            .getOrElse { return Result.failure(it) }

        return store(bytes, mimeType, reservation, owner, onProgress, guard)
    }

    /**
     * Waits for a stored chat photo to finalize, by the event stream first and by
     * [CHAT_MEDIA_POLL_BUDGET] GetBlobs polls as the fallback (see [finalize]).
     *
     * Right after this controller stored the blob, the watch opened for it is still waiting here.
     * Without one, this is a retry of a blob stored earlier, whose verdict the stream may already
     * have sent: the wait reads GetBlobs once up front.
     */
    suspend fun awaitChatMediaReady(blobId: BlobId): Result<BlobId> {
        val parked = verdicts.claim(blobId)
        val owner = owner() ?: run {
            parked?.close()
            return noAccount()
        }
        return finalize(
            watch = parked ?: verdicts.watch(blobId),
            retry = parked == null,
            poll = chatMediaPoll(blobId, owner),
        )
    }

    /**
     * Uploads [plaintext] end-to-end encrypted for [e2eeChat]. The bytes are reserved as an opaque
     * `application/octet-stream` of `plaintext + SEAL_OVERHEAD`, and [seal] is called with the
     * reserved blob id — the cipher binds the ciphertext to it, so it can't run before the
     * reservation. The cipher itself stays with the caller.
     *
     * [seal] must return exactly `plaintext.size + SEAL_OVERHEAD` bytes: the reserved size is
     * signed into the upload target, so anything else would be refused by storage after the fact.
     * The plaintext is not metadata-stripped here; the encoder already ships clean JPEGs.
     */
    suspend fun uploadSealed(
        plaintext: ByteArray,
        e2eeChat: ChatId,
        seal: suspend (blobId: BlobId) -> ByteArray,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Result<BlobId> {
        val stored = storeSealed(plaintext, e2eeChat, seal, onProgress).getOrElse { return Result.failure(it) }
        return awaitChatMediaReady(stored)
    }

    /**
     * The first half of [uploadSealed]; see [storeChatMedia] for why it is split from finalization
     * and what [guard] does.
     */
    suspend fun storeSealed(
        plaintext: ByteArray,
        e2eeChat: ChatId,
        seal: suspend (blobId: BlobId) -> ByteArray,
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null,
        guard: StoreGuard? = null,
    ): Result<BlobId> {
        guard?.check()?.onFailure { return Result.failure(BlobStoreRefused(it)) }
        val owner = owner() ?: return noAccount()
        val reservedSize = plaintext.size + SEAL_OVERHEAD

        val reservation = repository.initiateExternalUpload(
            mimeType = MIME_SEALED,
            sizeBytes = reservedSize.toLong(),
            owner = owner,
            e2eeChat = e2eeChat,
        ).getOrElse { return Result.failure(it) }

        val sealed = runCatching { seal(reservation.blobId) }
            .getOrElse { return Result.failure(InitiateExternalUploadError.Other(it)) }
        if (sealed.size != reservedSize) {
            return Result.failure(
                InitiateExternalUploadError.Other(
                    IllegalStateException("Sealed ${sealed.size} bytes but reserved $reservedSize")
                )
            )
        }

        return store(sealed, MIME_SEALED, reservation, owner, onProgress, guard)
    }

    private suspend fun store(
        bytes: ByteArray,
        mimeType: String,
        reservation: UploadReservation,
        owner: Ed25519.KeyPair,
        onProgress: ((Long, Long) -> Unit)?,
        guard: StoreGuard? = null,
    ): Result<BlobId> {
        // The reservation and the seal wait. Checked last, with nothing suspending between the
        // account read and the upload, so a switch since the reservation sends nothing.
        guard?.check()?.onFailure { return Result.failure(BlobStoreRefused(it)) }
        if (owner() != owner) {
            return Result.failure(BlobStoreRefused(IllegalStateException("The account changed after the reservation")))
        }

        // Watch before the bytes go up: storage can finish the blob, and the stream report it,
        // before completeExternalUpload returns. Parked for the wait once the bytes are stored;
        // closed on any other way out.
        val watch = verdicts.watch(reservation.blobId)
        var parked = false
        try {
            uploader.upload(bytes, mimeType, reservation.target, onProgress)
                .getOrElse { return Result.failure(it) }

            // Advisory — the storage-completion event finalizes the blob even if this is skipped/fails.
            repository.completeExternalUpload(reservation.blobId, owner)

            verdicts.park(watch)
            parked = true
            return Result.success(reservation.blobId)
        } finally {
            if (!parked) watch.close()
        }
    }

    /**
     * Re-resolves [blobIds] to freshly minted [BlobMetadata] — the recovery `DownloadUrl.expires_at`
     * calls for. A blob's bytes are immutable but its `download_url` is per-fetch and expiring, so
     * any metadata that has been held a while (persisted profile pictures, chat media) needs this
     * before its URL can be fetched again.
     *
     * Returns only the ids that came back READY with metadata, keyed by base58 blob id — ids still
     * processing, rejected, or READY without metadata are simply absent, leaving the caller's
     * existing metadata in place.
     *
     * [context] names the surface the blobs are being read from. It is what authorizes ids the
     * caller does not own — another user's avatar resolves only through
     * [BlobAccessContext.Profile], chat media only through [BlobAccessContext.Chat] — and without
     * it the server omits them from the response rather than failing, so a wrong context looks
     * exactly like a blob that isn't ready yet.
     */
    suspend fun refreshMetadata(
        blobIds: List<BlobId>,
        context: BlobAccessContext,
    ): Result<Map<String, BlobMetadata>> {
        if (blobIds.isEmpty()) return Result.success(emptyMap())
        val owner = owner() ?: return noAccount()
        return repository.getBlobs(blobIds, owner, context).map { blobs ->
            blobs.filterIsInstance<BlobState.Ready>()
                .mapNotNull { ready -> ready.metadata?.let { ready.id.bytes.base58 to it } }
                .toMap()
        }
    }

    /** The generic wait [upload] uses: [POLL_BUDGET] polls [POLL_INTERVAL] apart, as fallback. */
    private suspend fun awaitReady(blobId: BlobId, owner: Ed25519.KeyPair): Result<BlobId> {
        val parked = verdicts.claim(blobId)
        return finalize(
            watch = parked ?: verdicts.watch(blobId),
            retry = parked == null,
            poll = Poll(
                blobId = blobId,
                owner = owner,
                path = "upload",
                budget = POLL_BUDGET,
                interval = POLL_INTERVAL,
                gated = false,
                // Any failed read ends the wait, as it did before the stream reported verdicts.
                fails = { true },
            ),
        )
    }

    /**
     * Chat-media polling: [CHAT_MEDIA_POLL_BUDGET] polls [CHAT_MEDIA_POLL_INTERVAL] apart, each one
     * waiting for the app to be foregrounded first. The budget counts polls, not time, so a
     * backgrounded app doesn't spend it.
     *
     * A poll that fails in transit is swallowed and still counts — the next one may get through. A
     * denial is not transient and ends it.
     */
    private fun chatMediaPoll(blobId: BlobId, owner: Ed25519.KeyPair) = Poll(
        blobId = blobId,
        owner = owner,
        path = "chat media",
        budget = CHAT_MEDIA_POLL_BUDGET,
        interval = CHAT_MEDIA_POLL_INTERVAL,
        gated = true,
        fails = { it is GetBlobsError.Denied },
    )

    /**
     * Waits for [watch]'s blob to finalize. The event stream's verdict settles it whenever it
     * arrives. GetBlobs [poll]s run only as a fallback:
     * - with the stream down, they start right away;
     * - with it live, they start after [STREAM_GRACE], or as soon as it drops within that time.
     *
     * A [retry] (no watch was open while the blob was stored, so its verdict may have been missed)
     * first reads GetBlobs once; that read counts toward the poll budget. Both race the verdict, so
     * a read that hangs, or waits on the foreground, never holds back a verdict that arrives.
     */
    private suspend fun finalize(
        watch: BlobVerdicts.Watch,
        retry: Boolean,
        poll: Poll,
    ): Result<BlobId> = try {
        // A verdict already in hand settles it before a poll can start on another thread.
        if (watch.verdict.isCompleted) {
            watch.verdict.await().toResult().also { traceSettled(poll, by = "stream", it) }
        } else coroutineScope {
            val polled = async {
                if (retry) {
                    traceFallback(poll, "retry")
                    poll.next()?.let { return@async it }
                }
                traceFallback(poll, fallbackReason())
                poll.rest()
            }
            // select prefers the first clause, so a verdict that is in hand wins a tie.
            select {
                watch.verdict.onAwait { verdict ->
                    polled.cancel()
                    verdict.toResult().also { traceSettled(poll, by = "stream", it) }
                }
                polled.onAwait { result -> result.also { traceSettled(poll, by = "poll", it) } }
            }
        }
    } finally {
        watch.close()
    }

    /** Why the fallback poll is starting: the stream is down, dropped, or stayed silent. */
    private suspend fun fallbackReason(): String {
        if (!liveness.live.value) return "stream down"
        return withTimeoutOrNull(STREAM_GRACE) {
            liveness.live.first { !it }
            "stream down"
        } ?: "grace elapsed"
    }

    private fun traceFallback(poll: Poll, reason: String) = trace(
        tag = TAG,
        message = "Fallback poll started",
        metadata = {
            "blob" to poll.blobId.bytes.base58
            "path" to poll.path
            "reason" to reason
        },
    )

    private fun traceSettled(poll: Poll, by: String, result: Result<BlobId>) = trace(
        tag = TAG,
        message = "Blob settled",
        metadata = {
            "blob" to poll.blobId.bytes.base58
            "path" to poll.path
            "by" to by
            "outcome" to when (val error = result.exceptionOrNull()) {
                null -> "ready"
                is BlobRejectedException -> "rejected"
                is BlobNotReadyException -> "not ready"
                else -> "failed: ${error::class.simpleName}"
            }
        },
    )

    private fun BlobVerdict.toResult(): Result<BlobId> = when (this) {
        is BlobVerdict.Ready -> Result.success(blobId)
        is BlobVerdict.Rejected -> Result.failure(BlobRejectedException(rejection))
    }

    /** GetBlobs reads for one wait, counted against [budget] across [next] and [rest]. */
    private inner class Poll(
        val blobId: BlobId,
        private val owner: Ed25519.KeyPair,
        val path: String,
        private val budget: Int,
        private val interval: Duration,
        // Wait for the app to be foregrounded before each read.
        private val gated: Boolean,
        // Whether a failed read ends the wait; otherwise it counts and the next read follows.
        private val fails: (Throwable) -> Boolean,
    ) {
        private var reads = 0

        /** One read: the wait's outcome when it settles, or null while the blob is still pending. */
        suspend fun next(): Result<BlobId>? {
            if (gated) foreground.awaitForeground()
            reads++
            trace(
                tag = TAG,
                message = "GetBlobs poll for $path",
                metadata = { "poll" to "$reads/$budget" },
            )
            val polled = repository.getBlobs(listOf(blobId), owner, BlobAccessContext.Owned)
            polled.exceptionOrNull()?.let { if (fails(it)) return Result.failure(it) }

            // A single-id query resolves to at most one blob. Pending and processing resolve to null.
            return when (val blob = polled.getOrNull()?.firstOrNull()) {
                is BlobState.Ready -> Result.success(blobId)
                is BlobState.Rejected -> Result.failure(BlobRejectedException(blob.reason))
                null -> null
            }
        }

        /** Reads [interval] apart until the blob settles or the budget is spent. */
        suspend fun rest(): Result<BlobId> {
            while (reads < budget) {
                if (reads > 0) delay(interval)
                next()?.let { return it }
            }
            return Result.failure(BlobNotReadyException())
        }
    }

    private fun owner(): Ed25519.KeyPair? = userManager.accountCluster?.authority?.keyPair

    /**
     * A caller's check that its store may still go ahead, run before the reservation and right
     * before the upload. It must end without suspending after its last read, so what it read
     * still holds when the bytes go up.
     */
    fun interface StoreGuard {
        suspend fun check(): Result<Unit>
    }

    private fun <T> noAccount(): Result<T> =
        Result.failure(Throwable("No account cluster in UserManager"))
}
