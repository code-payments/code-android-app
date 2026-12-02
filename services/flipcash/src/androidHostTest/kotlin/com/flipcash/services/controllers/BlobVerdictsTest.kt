package com.flipcash.services.controllers

import com.flipcash.services.models.ModerationResult
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobRejection
import com.flipcash.services.models.chat.BlobVerdict
import com.flipcash.services.models.chat.RejectionReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class BlobVerdictsTest {

    private val verdicts = BlobVerdicts()
    private val blobId = BlobId(byteArrayOf(1, 2))
    private val other = BlobId(byteArrayOf(3, 4))

    @Test
    fun `every watch on a blob hears its verdict`() {
        val first = verdicts.watch(blobId)
        val second = verdicts.watch(blobId)

        verdicts.settled(BlobVerdict.Ready(blobId))

        assertEquals(BlobVerdict.Ready(blobId), first.verdict.getCompleted())
        assertEquals(BlobVerdict.Ready(blobId), second.verdict.getCompleted())
    }

    @Test
    fun `a rejection reaches the watch with its reason`() {
        val watch = verdicts.watch(blobId)
        val rejection = BlobRejection(RejectionReason.MODERATION, ModerationResult.FlaggedCategory.NONE)

        verdicts.settled(BlobVerdict.Rejected(blobId, rejection))

        assertEquals(BlobVerdict.Rejected(blobId, rejection), watch.verdict.getCompleted())
    }

    @Test
    fun `a verdict for a blob nobody watches is dropped`() {
        val watch = verdicts.watch(blobId)

        verdicts.settled(BlobVerdict.Ready(other))

        assertFalse(watch.verdict.isCompleted)
        assertEquals(1, verdicts.openWatches)
    }

    @Test
    fun `a closed watch hears nothing and leaves the others open`() {
        val closed = verdicts.watch(blobId)
        val kept = verdicts.watch(blobId)

        closed.close()
        verdicts.settled(BlobVerdict.Ready(blobId))

        assertFalse(closed.verdict.isCompleted)
        assertEquals(BlobVerdict.Ready(blobId), kept.verdict.getCompleted())
        assertEquals(1, verdicts.openWatches)
    }

    @Test
    fun `a verdict before the watch opens is not replayed`() {
        verdicts.settled(BlobVerdict.Ready(blobId))

        assertFalse(verdicts.watch(blobId).verdict.isCompleted)
    }

    @Test
    fun `a parked watch is claimed once`() {
        val watch = verdicts.watch(blobId)
        verdicts.park(watch)

        assertSame(watch, verdicts.claim(blobId))
        assertNull(verdicts.claim(blobId))
    }

    @Test
    fun `closing a parked watch unparks it`() {
        val watch = verdicts.watch(blobId)
        verdicts.park(watch)

        watch.close()

        assertNull(verdicts.claim(blobId))
        assertEquals(0, verdicts.openWatches)
    }

    @Test
    fun `parking a second watch on a blob closes the first`() {
        val first = verdicts.watch(blobId)
        val second = verdicts.watch(blobId)
        verdicts.park(first)

        verdicts.park(second)

        assertSame(second, verdicts.claim(blobId))
        assertEquals(1, verdicts.openWatches)
    }
}
