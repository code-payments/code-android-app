package com.flipcash.services.internal.network.extensions

import com.codeinc.flipcash.gen.blob.v1.Model as BlobModel
import com.codeinc.flipcash.gen.events.v1.Model as EventModel
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobState
import com.google.protobuf.ByteString
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** A blob update carries only finished blobs: a stream wait must never end on one still in work. */
class BlobUpdateMappingTest {

    private fun blob(id: Byte, status: BlobModel.BlobStatus) = BlobModel.Blob.newBuilder()
        .setId(BlobModel.BlobId.newBuilder().setValue(ByteString.copyFrom(byteArrayOf(id))))
        .setStatus(status)
        .build()

    @Test
    fun `pending and processing blobs map to nothing`() {
        assertNull(blob(1, BlobModel.BlobStatus.BLOB_STATUS_PENDING).toBlobState())
        assertNull(blob(1, BlobModel.BlobStatus.BLOB_STATUS_PROCESSING).toBlobState())
    }

    @Test
    fun `an update keeps its finished blobs and drops the ones still processing`() {
        val update = EventModel.BlobUpdate.newBuilder()
            .setBlobs(
                BlobModel.BlobBatch.newBuilder()
                    .addBlobs(blob(1, BlobModel.BlobStatus.BLOB_STATUS_PROCESSING))
                    .addBlobs(blob(2, BlobModel.BlobStatus.BLOB_STATUS_REJECTED))
            )
            .build()

        val blobs = update.toBlobUpdate().blobs

        assertEquals(1, blobs.size)
        val rejected = assertIs<BlobState.Rejected>(blobs.single())
        assertEquals(BlobId(byteArrayOf(2)), rejected.id)
    }
}
