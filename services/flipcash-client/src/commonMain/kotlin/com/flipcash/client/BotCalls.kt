package com.flipcash.client

import com.codeinc.flipcash.wire.account.v1.LoginRequest
import com.codeinc.flipcash.wire.account.v1.LoginResponse
import com.codeinc.flipcash.wire.chat.v1.GetRosterRequest
import com.codeinc.flipcash.wire.chat.v1.GetRosterResponse
import com.codeinc.flipcash.wire.chat.v1.IdempotencyKey
import com.codeinc.flipcash.wire.chat.v1.StartChatRequest
import com.codeinc.flipcash.wire.chat.v1.StartChatResponse
import com.codeinc.flipcash.wire.common.v1.ChatId
import com.codeinc.flipcash.wire.common.v1.UserId
import com.codeinc.flipcash.wire.messaging.v1.ClientMessageId
import com.codeinc.flipcash.wire.messaging.v1.Content
import com.codeinc.flipcash.wire.messaging.v1.SendMessageRequest
import com.codeinc.flipcash.wire.messaging.v1.SendMessageResponse
import com.codeinc.flipcash.wire.resolver.v1.Identifier
import com.codeinc.flipcash.wire.resolver.v1.ResolveRequest
import com.codeinc.flipcash.wire.resolver.v1.ResolveResponse
import com.flipcash.chat.ContentCodec
import com.flipcash.chat.MessageContent
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.transport.GrpcTransport
import kotlin.time.Clock
import okio.ByteString.Companion.toByteString

/**
 * The calls a bot makes beyond reading its event stream: log in for its user id, start a private
 * group, list a chat's members, resolve a member to the owner key payments go to, and send a
 * message. Each request is signed over its canonical bytes, as [Requests] signs the others.
 *
 * StartChat and SendMessage write to the server. Building their requests sends nothing; only
 * calling [startPrivateGroup] or [sendMessage] does.
 */
class BotCalls(
    private val transport: GrpcTransport,
    private val clock: Clock = Clock.System,
) {

    /** The user id the server holds for [owner]. */
    suspend fun login(owner: Ed25519.KeyPair): Id =
        decodeLogin(transport.unary(BotRequests.LOGIN, BotRequests.login(owner, clock).encodeFlipcash()))

    /**
     * Starts a private group titled [title]. [idempotencyKey] is 16 bytes; a retry with the same
     * key returns the same chat rather than a second one.
     */
    suspend fun startPrivateGroup(owner: Ed25519.KeyPair, title: String, idempotencyKey: ByteArray): Id {
        val request = BotRequests.startPrivateGroup(owner, title, idempotencyKey)
        return decodeStartChat(transport.unary(BotRequests.START_CHAT, request.encodeFlipcash()))
    }

    /** One page of [chatId]'s members, oldest first, from [token] when set. */
    suspend fun getRoster(owner: Ed25519.KeyPair, chatId: Id, token: Id? = null): RosterPage {
        val request = BotRequests.getRoster(owner, chatId, token)
        return decodeGetRoster(transport.unary(BotRequests.GET_ROSTER, request.encodeFlipcash()))
    }

    /** Every member of [chatId], following paging tokens. */
    suspend fun allMembers(owner: Ed25519.KeyPair, chatId: Id): List<Id> = buildList {
        var token: Id? = null
        do {
            val page = getRoster(owner, chatId, token)
            addAll(page.members)
            token = page.pagingToken
        } while (page.hasMore && token != null)
    }

    /** The owner public key (32 bytes) behind [userId]; payments go to that owner's vault. */
    suspend fun resolveOwner(owner: Ed25519.KeyPair, userId: Id): ByteArray {
        val request = BotRequests.resolveUser(owner, userId)
        return decodeResolve(transport.unary(BotRequests.RESOLVE, request.encodeFlipcash()))
    }

    /**
     * Sends [content] to [chatId] and returns the new message's id. [clientMessageId] is 16
     * bytes; the server drops a second send with the same id.
     */
    suspend fun sendMessage(owner: Ed25519.KeyPair, chatId: Id, content: MessageContent, clientMessageId: ByteArray): Long {
        val request = BotRequests.sendMessage(owner, chatId, content, clientMessageId)
        return decodeSendMessage(transport.unary(BotRequests.SEND_MESSAGE, request.encodeFlipcash()))
    }
}

/** A page of a chat's roster: member user ids. */
data class RosterPage(val members: List<Id>, val hasMore: Boolean, val pagingToken: Id?)

/** The server answered a bot call with a result other than OK; [result] names it. */
class BotCallException(val call: String, val result: String) : Exception("$call: $result")

internal object BotRequests {
    const val LOGIN = "/flipcash.account.v1.Account/Login"
    const val START_CHAT = "/flipcash.chat.v1.Chat/StartChat"
    const val GET_ROSTER = "/flipcash.chat.v1.Chat/GetRoster"
    const val RESOLVE = "/flipcash.resolver.v1.Resolver/Resolve"
    const val SEND_MESSAGE = "/flipcash.messaging.v1.Messaging/SendMessage"

    fun login(owner: Ed25519.KeyPair, clock: Clock): LoginRequest {
        val unsigned = LoginRequest(timestamp = clock.now().toWire())
        return unsigned.copy(auth = authFor(unsigned, owner))
    }

    fun startPrivateGroup(owner: Ed25519.KeyPair, title: String, idempotencyKey: ByteArray): StartChatRequest {
        require(idempotencyKey.size == 16) { "idempotency key must be 16 bytes" }
        require(title.length in 1..64) { "chat name must be 1 to 64 characters" }
        val unsigned = StartChatRequest(
            private_group = StartChatRequest.PrivateGroupChatParameters(title = title),
            idempotency_key = IdempotencyKey(value_ = idempotencyKey.toByteString()),
        )
        return unsigned.copy(auth = authFor(unsigned, owner))
    }

    fun getRoster(owner: Ed25519.KeyPair, chatId: Id, token: Id?): GetRosterRequest {
        val unsigned = GetRosterRequest(
            chat_id = ChatId(value_ = chatId.bytes.toByteString()),
            query_options = QueryOptions(limit = 100, descending = false, token = token).toWire(),
        )
        return unsigned.copy(auth = authFor(unsigned, owner))
    }

    fun resolveUser(owner: Ed25519.KeyPair, userId: Id): ResolveRequest {
        val unsigned = ResolveRequest(identifier = Identifier(user_id = UserId(value_ = userId.bytes.toByteString())))
        return unsigned.copy(auth = authFor(unsigned, owner))
    }

    fun sendMessage(owner: Ed25519.KeyPair, chatId: Id, content: MessageContent, clientMessageId: ByteArray): SendMessageRequest {
        require(clientMessageId.size == 16) { "client message id must be 16 bytes" }
        val unsigned = SendMessageRequest(
            chat_id = ChatId(value_ = chatId.bytes.toByteString()),
            // Through flipcash-chat's codec, so content reaches the wire exactly as the app's would.
            content = listOf(Content.ADAPTER.decode(ContentCodec.encode(content))),
            client_message_id = ClientMessageId(value_ = clientMessageId.toByteString()),
        )
        return unsigned.copy(auth = authFor(unsigned, owner))
    }
}

// An unknown result number decodes to the zero value (OK) in Wire, so each decoder checks the raw tag first.

internal fun decodeLogin(bytes: ByteArray): Id {
    val response = LoginResponse.ADAPTER.decode(bytes)
    rawEnum(response.unknownFields, tag = 1)?.let { throw BotCallException("Login", "UNRECOGNIZED($it)") }
    if (response.result != LoginResponse.Result.OK) throw BotCallException("Login", response.result.name)
    val userId = response.user_id?.value_ ?: throw BotCallException("Login", "no user id")
    return Id(userId.toByteArray())
}

internal fun decodeStartChat(bytes: ByteArray): Id {
    val response = StartChatResponse.ADAPTER.decode(bytes)
    rawEnum(response.unknownFields, tag = 1)?.let { throw BotCallException("StartChat", "UNRECOGNIZED($it)") }
    if (response.result != StartChatResponse.Result.OK) throw BotCallException("StartChat", response.result.name)
    val chatId = response.chat?.chat_id?.value_ ?: throw BotCallException("StartChat", "no chat id")
    return Id(chatId.toByteArray())
}

internal fun decodeGetRoster(bytes: ByteArray): RosterPage {
    val response = GetRosterResponse.ADAPTER.decode(bytes)
    rawEnum(response.unknownFields, tag = 1)?.let { throw BotCallException("GetRoster", "UNRECOGNIZED($it)") }
    if (response.result != GetRosterResponse.Result.OK) throw BotCallException("GetRoster", response.result.name)
    return RosterPage(
        members = response.members.mapNotNull { member -> member.user_id?.value_?.let { Id(it.toByteArray()) } },
        hasMore = response.has_more,
        pagingToken = response.paging_token?.value_?.let { Id(it.toByteArray()) },
    )
}

internal fun decodeResolve(bytes: ByteArray): ByteArray {
    val response = ResolveResponse.ADAPTER.decode(bytes)
    rawEnum(response.unknownFields, tag = 1)?.let { throw BotCallException("Resolve", "UNRECOGNIZED($it)") }
    if (response.result != ResolveResponse.Result.OK) throw BotCallException("Resolve", response.result.name)
    val address = response.resolution?.address?.value_?.toByteArray()
    if (address == null || address.size != 32) throw BotCallException("Resolve", "no owner address")
    return address
}

internal fun decodeSendMessage(bytes: ByteArray): Long {
    val response = SendMessageResponse.ADAPTER.decode(bytes)
    rawEnum(response.unknownFields, tag = 1)?.let { throw BotCallException("SendMessage", "UNRECOGNIZED($it)") }
    if (response.result != SendMessageResponse.Result.OK) throw BotCallException("SendMessage", response.result.name)
    return response.message?.message_id?.value_ ?: throw BotCallException("SendMessage", "no message id")
}
