package com.flipcash.services.internal.network.extensions

import com.codeinc.flipcash.gen.blob.v1.Model as BlobModel
import com.flipcash.services.models.chat.BlobState
import com.google.protobuf.ByteString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs the cross-platform `blob_status.json` vectors (synced from the orchestrator's `test-vectors/`)
 * through [toBlobState], the step the event stream's BlobUpdate and the GetBlobs poll share. The
 * status alone decides: READY is sent, REJECTED is failed, anything else keeps the upload waiting.
 */
class BlobStatusVectorsTest {

    @Test
    fun `every blob status vector maps to its expected upload result`() {
        val text = javaClass.getResourceAsStream("/blob_status.json")!!.bufferedReader().use { it.readText() }
        val cases = Json.parseToJsonElement(text).jsonObject["cases"]!!.jsonArray
        assertEquals(16, cases.size, "blob_status.json case count")

        val mismatches = cases.mapNotNull { element ->
            val case = element.jsonObject
            val name = case["name"]!!.jsonPrimitive.content
            val expected = case["expected"]!!.jsonObject["result"]!!.jsonPrimitive.content
            val actual = when (blob(case["blob"]!!.jsonObject).toBlobState()) {
                is BlobState.Ready -> "sent"
                is BlobState.Rejected -> "failed"
                null -> "uploading"
            }
            "$name: expected $expected, got $actual".takeIf { actual != expected }
        }

        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    // Unset fields stay unset: a null or missing key in the vector means the proto never had it.
    private fun blob(json: JsonObject): BlobModel.Blob = BlobModel.Blob.newBuilder()
        .setId(BlobModel.BlobId.newBuilder().setValue(ByteString.copyFrom(byteArrayOf(1))))
        // The wire number, so a value the enum doesn't know (99) arrives as it would off the wire.
        .setStatusValue(json["status"]!!.jsonPrimitive.int)
        .apply { json.present("metadata")?.let { setMetadata(metadata(it.jsonObject)) } }
        .apply {
            json.present("rejection")?.let {
                setRejection(
                    BlobModel.RejectionMetadata.newBuilder()
                        .setReasonValue(it.jsonObject["reason"]!!.jsonPrimitive.int)
                )
            }
        }
        .build()

    private fun metadata(json: JsonObject): BlobModel.BlobMetadata = BlobModel.BlobMetadata.newBuilder()
        .setMimeType(json["mimeType"]!!.jsonPrimitive.content)
        .setSizeBytes(json["sizeBytes"]!!.jsonPrimitive.long)
        .apply {
            json.present("downloadUrl")?.let {
                setDownloadUrl(BlobModel.DownloadUrl.newBuilder().setUrl(it.jsonPrimitive.content))
            }
        }
        .apply {
            json.present("image")?.jsonObject?.let { image ->
                setImage(
                    BlobModel.ImageMetadata.newBuilder()
                        .setWidth(image["width"]!!.jsonPrimitive.int)
                        .setHeight(image["height"]!!.jsonPrimitive.int)
                        .setBlurhash(image["blurhash"]!!.jsonPrimitive.content)
                )
            }
        }
        .build()

    private fun JsonObject.present(key: String): JsonElement? = this[key]?.takeIf { it != JsonNull }
}
