package com.flipcash.services.chat

import com.codeinc.flipcash.gen.chat.v1.ChatService as RpcChatService
import com.flipcash.services.internal.network.api.ChatApi
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.chat.StartChatParameters
import com.getcode.ed25519kmp.Ed25519
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `StartChat` for a DM carries the recipient and the roster proof in its `dm` arm and nothing in the
 * group arms. The request goes through the real [ChatApi] into a channel that records it and fails
 * the call, so nothing is sent.
 */
class StartDmRequestTest {

    private val owner = Ed25519.createKeyPair(ByteArray(32) { it.toByte() })
    private val recipient = List(16) { (0x30 + it).toByte() }
    private val proof = ChatId(ByteArray(32) { (0x40 + it).toByte() })

    @Test
    fun `a DM start sends the recipient and the roster proof in the dm arm`() = runBlocking {
        val channel = CapturingChannel()
        val key = IdempotencyKey(ByteArray(16) { (0x70 + it).toByte() })

        runCatching { ChatApi(channel).startChat(owner, StartChatParameters.Dm(recipient, proof), key) }

        val request = RpcChatService.StartChatRequest.parseFrom(channel.takeOnly())
        assertEquals(RpcChatService.StartChatRequest.ParametersCase.DM, request.parametersCase)
        assertEquals(recipient, request.dm.recipient.value.toByteArray().toList())
        assertEquals(proof.bytes.toList(), request.dm.rosterProof.value.toByteArray().toList())
        assertEquals(key.bytes.toList(), request.idempotencyKey.value.toByteArray().toList())
        assertTrue(request.hasAuth())
    }
}
