package com.flipcash.client

import com.codeinc.flipcash.wire.account.v1.LoginResponse
import com.codeinc.flipcash.wire.chat.v1.GetRosterRequest
import com.codeinc.flipcash.wire.chat.v1.GetRosterResponse
import com.codeinc.flipcash.wire.chat.v1.Member
import com.codeinc.flipcash.wire.chat.v1.Metadata
import com.codeinc.flipcash.wire.chat.v1.StartChatRequest
import com.codeinc.flipcash.wire.chat.v1.StartChatResponse
import com.codeinc.flipcash.wire.common.v1.ChatId
import com.codeinc.flipcash.wire.common.v1.PagingToken
import com.codeinc.flipcash.wire.common.v1.PublicKey
import com.codeinc.flipcash.wire.common.v1.UserId
import com.codeinc.flipcash.wire.messaging.v1.Message
import com.codeinc.flipcash.wire.messaging.v1.MessageId
import com.codeinc.flipcash.wire.messaging.v1.SendMessageRequest
import com.codeinc.flipcash.wire.messaging.v1.SendMessageResponse
import com.codeinc.flipcash.wire.resolver.v1.Resolution
import com.codeinc.flipcash.wire.resolver.v1.ResolveResponse
import com.flipcash.chat.ContentCodec
import com.flipcash.chat.MessageContent
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.transport.GrpcTransport
import com.squareup.wire.Message as WireMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [BotCalls] against a transport that answers with constructed responses. Nothing reaches a
 * server. The request types are in `signed_flipcash_requests.json`, so their canonical bytes are
 * already gated against protobuf-java; here each builder's signature must verify over those bytes.
 */
class BotCallsTest {

    private val owner = Ed25519.createKeyPair(ByteArray(32) { (it + 7).toByte() })
    private val chatId = Id(ByteArray(32) { 3 })
    private val user = Id(ByteArray(16) { 9 })
    private val key16 = ByteArray(16) { (it * 5).toByte() }

    @Test
    fun everyBuilderSignsItsCanonicalBytes() {
        val clock = fixedClock()
        val built: List<Pair<String, WireMessage<*, *>>> = listOf(
            "login" to BotRequests.login(owner, clock),
            "startChat" to BotRequests.startPrivateGroup(owner, "Arcade", key16),
            "roster" to BotRequests.getRoster(owner, chatId, token = Id(byteArrayOf(1, 2))),
            "resolve" to BotRequests.resolveUser(owner, user),
            "send" to BotRequests.sendMessage(owner, chatId, MessageContent.Text("gg"), key16),
        )
        val failures = built.mapNotNull { (name, request) ->
            val (auth, unsigned) = when (request) {
                is com.codeinc.flipcash.wire.account.v1.LoginRequest -> request.auth to request.copy(auth = null)
                is StartChatRequest -> request.auth to request.copy(auth = null)
                is GetRosterRequest -> request.auth to request.copy(auth = null)
                is com.codeinc.flipcash.wire.resolver.v1.ResolveRequest -> request.auth to request.copy(auth = null)
                is SendMessageRequest -> request.auth to request.copy(auth = null)
                else -> error("unexpected $name")
            }
            val keyPair = auth!!.key_pair!!
            when {
                !keyPair.pub_key!!.value_.toByteArray().contentEquals(owner.publicKeyBytes) -> "$name: public key"
                !Ed25519.verify(keyPair.signature!!.value_.toByteArray(), unsigned.encodeFlipcash(), owner.publicKeyBytes) -> "$name: signature"
                else -> null
            }
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun builtRequestsCarryTheirArguments() {
        val start = BotRequests.startPrivateGroup(owner, "Arcade", key16)
        assertEquals("Arcade", start.private_group!!.title)
        assertContentEquals(key16, start.idempotency_key!!.value_.toByteArray())

        val roster = BotRequests.getRoster(owner, chatId, token = null)
        assertContentEquals(chatId.bytes, roster.chat_id!!.value_.toByteArray())
        assertEquals(100, roster.query_options!!.page_size)

        val send = BotRequests.sendMessage(owner, chatId, MessageContent.Text("gg"), key16)
        assertEquals(1, send.content.size)
        assertEquals(MessageContent.Text("gg"), ContentCodec.decode(com.codeinc.flipcash.wire.messaging.v1.Content.ADAPTER.encode(send.content.single())))
        assertContentEquals(key16, send.client_message_id!!.value_.toByteArray())
    }

    @Test
    fun buildersRejectBadArguments() {
        assertFailsWith<IllegalArgumentException> { BotRequests.startPrivateGroup(owner, "Arcade", ByteArray(15)) }
        assertFailsWith<IllegalArgumentException> { BotRequests.startPrivateGroup(owner, "", key16) }
        assertFailsWith<IllegalArgumentException> { BotRequests.startPrivateGroup(owner, "x".repeat(65), key16) }
        assertFailsWith<IllegalArgumentException> { BotRequests.sendMessage(owner, chatId, MessageContent.Text("gg"), ByteArray(17)) }
    }

    @Test
    fun callsGoToTheirMethodsAndDecodeOk() = runTest {
        val transport = CannedTransport(
            BotRequests.LOGIN to LoginResponse(user_id = UserId(value_ = user.bytes.toByteString())).encode(),
            BotRequests.START_CHAT to StartChatResponse(chat = Metadata(chat_id = ChatId(value_ = chatId.bytes.toByteString()))).encode(),
            BotRequests.RESOLVE to ResolveResponse(resolution = Resolution(address = PublicKey(value_ = owner.publicKeyBytes.toByteString()))).encode(),
            BotRequests.SEND_MESSAGE to SendMessageResponse(message = Message(message_id = MessageId(value_ = 42))).encode(),
        )
        val calls = BotCalls(transport, fixedClock())
        assertEquals(user, calls.login(owner))
        assertEquals(chatId, calls.startPrivateGroup(owner, "Arcade", key16))
        assertContentEquals(owner.publicKeyBytes, calls.resolveOwner(owner, user))
        assertEquals(42L, calls.sendMessage(owner, chatId, MessageContent.Text("gg"), key16))
        assertEquals(listOf(BotRequests.LOGIN, BotRequests.START_CHAT, BotRequests.RESOLVE, BotRequests.SEND_MESSAGE), transport.methods)
    }

    @Test
    fun refusedResultsThrowWithTheirName() = runTest {
        val transport = CannedTransport(
            BotRequests.START_CHAT to StartChatResponse(result = StartChatResponse.Result.TITLE_MODERATED).encode(),
            BotRequests.SEND_MESSAGE to SendMessageResponse(result = SendMessageResponse.Result.ENCRYPTION_REQUIRED).encode(),
            BotRequests.RESOLVE to ResolveResponse(result = ResolveResponse.Result.NOT_FOUND).encode(),
        )
        val calls = BotCalls(transport, fixedClock())
        assertEquals("TITLE_MODERATED", assertFailsWith<BotCallException> { calls.startPrivateGroup(owner, "Arcade", key16) }.result)
        assertEquals("ENCRYPTION_REQUIRED", assertFailsWith<BotCallException> { calls.sendMessage(owner, chatId, MessageContent.Text("gg"), key16) }.result)
        assertEquals("NOT_FOUND", assertFailsWith<BotCallException> { calls.resolveOwner(owner, user) }.result)
    }

    /** Wire reads an unknown enum number as the zero value, OK; the decoders must not. */
    @Test
    fun unknownResultNumbersAreNotOk() {
        val unknownResult = byteArrayOf(0x08, 0x63) // field 1, varint 99
        val failures = listOf<Pair<String, (ByteArray) -> Any>>(
            "Login" to ::decodeLogin,
            "StartChat" to ::decodeStartChat,
            "GetRoster" to ::decodeGetRoster,
            "Resolve" to ::decodeResolve,
            "SendMessage" to ::decodeSendMessage,
        ).mapNotNull { (name, decode) ->
            val error = runCatching { decode(unknownResult) }.exceptionOrNull()
            if (error is BotCallException && error.result == "UNRECOGNIZED(99)") null else "$name: $error"
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun okWithoutTheValueIsAnError() {
        assertFailsWith<BotCallException> { decodeLogin(LoginResponse().encode()) }
        assertFailsWith<BotCallException> { decodeStartChat(StartChatResponse().encode()) }
        assertFailsWith<BotCallException> { decodeResolve(ResolveResponse(resolution = Resolution(address = PublicKey(value_ = ByteArray(31).toByteString()))).encode()) }
        assertFailsWith<BotCallException> { decodeSendMessage(SendMessageResponse().encode()) }
    }

    @Test
    fun allMembersFollowsPagingTokens() = runTest {
        val first = (1..100).map { Id(byteArrayOf(it.toByte())) }
        val second = listOf(Id(byteArrayOf(101)))
        val pages = ArrayDeque(
            listOf(
                GetRosterResponse(members = first.map(::member), has_more = true, paging_token = PagingToken(value_ = "p2".encodeToByteArray().toByteString())),
                GetRosterResponse(members = second.map(::member), has_more = false),
            ),
        )
        val tokens = mutableListOf<String?>()
        val transport = object : GrpcTransport by NoStreams {
            override suspend fun unary(method: String, request: ByteArray): ByteArray {
                assertEquals(BotRequests.GET_ROSTER, method)
                tokens += GetRosterRequest.ADAPTER.decode(request).query_options?.paging_token?.value_?.utf8()
                return pages.removeFirst().encode()
            }
        }
        assertEquals(first + second, BotCalls(transport, fixedClock()).allMembers(owner, chatId))
        assertEquals(listOf(null, "p2"), tokens)
    }

    private fun member(id: Id) = Member(user_id = UserId(value_ = id.bytes.toByteString()))
}

private class CannedTransport(vararg responses: Pair<String, ByteArray>) : GrpcTransport by NoStreams {
    private val byMethod = responses.toMap()
    val methods = mutableListOf<String>()
    override suspend fun unary(method: String, request: ByteArray): ByteArray {
        methods += method
        return byMethod[method] ?: error("no response for $method")
    }
}

private object NoStreams : GrpcTransport {
    override suspend fun unary(method: String, request: ByteArray): ByteArray = error("unary $method")
    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> = error("stream $method")
    override fun close() = Unit
}

private fun fixedClock() = object : kotlin.time.Clock {
    override fun now() = kotlin.time.Instant.fromEpochSeconds(1_763_000_000)
}
