package com.flipcash.shared.chat.media

import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.BlobState

/**
 * How the server finished a blob the user uploaded, as the event stream reported it: the id and the
 * outcome, nothing else. A READY blob's metadata holds a download URL that expires, so it stops at
 * [toVerdict] and nothing downstream can keep it.
 */
sealed interface BlobVerdict {
    val blobId: BlobId

    data class Ready(override val blobId: BlobId) : BlobVerdict

    data class Rejected(override val blobId: BlobId, val rejection: BlobRejection) : BlobVerdict
}

/** [BlobState] without its metadata. */
internal fun BlobState.toVerdict(): BlobVerdict = when (this) {
    is BlobState.Ready -> BlobVerdict.Ready(id)
    is BlobState.Rejected -> BlobVerdict.Rejected(id, reason)
}

/**
 * Where the event stream reports a blob reaching READY or REJECTED. Delivery is best-effort: a
 * receiver still polls GetBlobs, and drops a verdict for a blob it isn't waiting on.
 */
fun interface BlobVerdictSink {
    fun settled(verdict: BlobVerdict)

    companion object {
        val None = BlobVerdictSink { }
    }
}
