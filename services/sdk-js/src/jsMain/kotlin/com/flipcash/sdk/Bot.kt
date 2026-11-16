package com.flipcash.sdk

import com.flipcash.chat.ChatCrypto
import com.flipcash.chat.GroupKeys
import com.flipcash.chat.MessageContent
import com.flipcash.chat.OpenedContent
import com.flipcash.client.BotCallException
import com.flipcash.client.BotCalls
import com.flipcash.client.ChatMessage
import com.flipcash.client.ChatMutation
import com.flipcash.client.ChatUpdate
import com.flipcash.client.Id
import com.flipcash.client.KeyEnvelopeLookup
import com.flipcash.client.KeyEnvelopeRequests
import com.flipcash.client.KeyEnvelopeResponses
import com.flipcash.client.MessagingClient
import com.flipcash.client.QueryOptions
import com.flipcash.client.ReactionUpdate
import com.flipcash.client.SetKeyEnvelopeResult
import com.getcode.crypt.DerivedKey
import com.getcode.ed25519kmp.Ed25519
import com.getcode.ed25519kmp.KeyPair
import com.getcode.opencode.transport.GrpcTransport
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.promise
import kotlin.js.Promise
import kotlin.random.Random

private val EVENT_NAMES = setOf("message", "reaction", "boost", "payment", "refused", "error")

/** USDF has 6 decimals: 10,000 quarks to the cent. */
private const val USDF_QUARKS_PER_CENT = 10_000L

/** Reseeding after a reconnect asks GetReactors at most this many times. */
private const val MAX_RESEED_LOOKUPS = 50

internal const val SET_KEY_ENVELOPE = "/flipcash.chat.v1.Chat/SetKeyEnvelope"
internal const val GET_KEY_ENVELOPE = "/flipcash.chat.v1.Chat/GetKeyEnvelope"

/**
 * Everything a bot holds, kept off the exported objects. [Bot], [Chats] and every [Chat] map here
 * through [states], a module-private WeakMap, so `util.inspect` or `JSON.stringify` on any of them
 * reaches no key, chat key or transport.
 */
internal class BotState(
    val botName: String,
    val authority: DerivedKey,
    val userId: Id,
    val flipcash: GrpcTransport,
    val ocp: GrpcTransport,
    val scope: CoroutineScope,
    val now: () -> Double,
) {
    val owner: Ed25519.KeyPair get() = authority.keyPair
    val userIdHex = hex(userId.bytes)
    val calls = BotCalls(flipcash)
    val messaging = MessagingClient(flipcash)
    val crypto = ChatCrypto()
    val groupKeys = GroupKeys()
    val tracker = BoostTracker()
    val listeners = mutableMapOf<String, MutableList<dynamic>>()

    /** Group keys by chat id (hex); null when the chat's key isn't one the bot trusts. */
    val chatKeys = mutableMapOf<String, ByteArray?>()

    lateinit var payments: Payments
    var events: Job? = null
    var closed = false

    val cipherKeyPair: KeyPair get() = KeyPair(owner.publicKeyBytes, owner.privateKeyBytes)

    fun emit(name: String, event: Any) {
        val handlers = listeners[name]?.toList()
        if (handlers.isNullOrEmpty()) {
            if (name == "error") console.error("flipcash-sdk: ${(event as ErrorEvent).message}")
            return
        }
        for (handler in handlers) {
            try {
                val result: dynamic = handler(event)
                if (result != null && jsTypeOf(result.then) == "function") {
                    result.then(null) { error: dynamic -> handlerFailed(name, error) }
                }
            } catch (error: dynamic) {
                handlerFailed(name, error)
            }
        }
    }

    private fun handlerFailed(name: String, error: dynamic) {
        val text = if (error is Throwable) error.message ?: error::class.simpleName else error?.toString()
        if (name == "error") {
            console.error("flipcash-sdk: an error handler threw: $text")
            return
        }
        emit("error", ErrorEvent("a $name handler threw: $text", fatal = false))
    }

    /** The group key for [chatId]: from [chatKeys], or the bot's own envelope for the chat. */
    suspend fun groupKey(chatId: Id): ByteArray? {
        val key = hex(chatId.bytes)
        if (key in chatKeys) return chatKeys[key]
        val response = flipcash.unary(GET_KEY_ENVELOPE, KeyEnvelopeRequests.getKeyEnvelopeRequest(owner, chatId.bytes))
        // Only an envelope the bot wrapped for itself is trusted: one wrapped by someone else would
        // need the chat's creator checked first, which Android does through GetChat and the Resolver.
        val opened = when (val lookup = KeyEnvelopeResponses.decodeGetKeyEnvelopeResponse(response)) {
            is KeyEnvelopeLookup.Own -> if (lookup.wrappedBy?.contentEquals(userId.bytes) == true) {
                groupKeys.open(cipherKeyPair, owner.publicKeyBytes, chatId.bytes, lookup.envelope)
            } else {
                null
            }
            else -> null
        }
        chatKeys[key] = opened
        return opened
    }

    /** One chat's update, in order: messages first, then reactions, as the server batches them. */
    suspend fun handle(update: ChatUpdate) {
        val chatId = hex(update.chatId.bytes)
        for (event in update.events) {
            for (mutation in event.mutations) {
                if (mutation !is ChatMutation.MessageDeleted) tracker.seen(chatId, mutation.message)
                when (mutation) {
                    is ChatMutation.MessageSent -> message(update.chatId, chatId, mutation.message, edited = false)
                    is ChatMutation.MessageEdited -> message(update.chatId, chatId, mutation.message, edited = true)
                    is ChatMutation.MessageDeleted -> Unit
                }
            }
        }
        update.reactionUpdates.forEach { reaction(chatId, it) }
    }

    private suspend fun message(chat: Id, chatId: String, message: ChatMessage, edited: Boolean) {
        for (content in open(chat, message, message.content)) {
            when (content) {
                is MessageContent.Text -> if (message.senderId != userId) {
                    emit("message", MessageEvent(chatId, message.messageId.toString(), message.senderId?.let { User(hex(it.bytes)) }, content.text, edited))
                }
                is MessageContent.Cash -> if (!edited) emit("payment", payment(chatId, message, content))
                else -> Unit
            }
        }
    }

    /** [contents] with group-sealed items opened and replies flattened; what can't be read is dropped. */
    private suspend fun open(chat: Id, message: ChatMessage, contents: List<MessageContent>): List<MessageContent> = buildList {
        for (content in contents) {
            when (content) {
                is MessageContent.Encrypted -> {
                    if (content.scheme != MessageContent.Encrypted.SCHEME_GROUP) continue
                    val key = try {
                        groupKey(chat)
                    } catch (e: Throwable) {
                        null
                    } ?: continue
                    val opened = crypto.openGroup(content, key, chat.bytes, message.senderId?.bytes)
                    if (opened is OpenedContent.Plaintext) addAll(open(chat, message, listOf(opened.content)))
                }
                is MessageContent.Reply -> addAll(open(chat, message, content.content))
                else -> add(content)
            }
        }
    }

    private fun payment(chatId: String, message: ChatMessage, cash: MessageContent.Cash): PaymentEvent {
        val usdf = cash.mint.contentEquals(Mint.usdf.byteArray)
        fun usd(quarks: Long) = if (usdf && quarks >= 0) Usd(quarks / USDF_QUARKS_PER_CENT) else null
        val parts = when {
            cash.multiReceiver.isNotEmpty() -> cash.multiReceiver.map { PaymentPart(User(hex(it.receiver)), usd(it.quarks), it.nativeAmount) }
            cash.receiver != null -> listOf(PaymentPart(User(hex(cash.receiver!!)), usd(cash.quarks), cash.nativeAmount))
            else -> emptyList()
        }
        return PaymentEvent(
            chatId = chatId,
            messageId = message.messageId.toString(),
            intentId = PublicKey(cash.intentId.toList()).base58(),
            from = message.senderId?.let { User(hex(it.bytes)) },
            to = parts.toTypedArray(),
            amount = usd(cash.quarks),
            nativeAmount = cash.nativeAmount,
            currency = cash.currency,
        )
    }

    private fun reaction(chatId: String, update: ReactionUpdate) {
        val messageId = update.messageId.toString()
        val from = User(hex(update.actor.bytes))
        when (update.action) {
            ReactionUpdate.Action.ADDED -> emit("reaction", ReactionEvent(chatId, messageId, update.emoji, from, "added"))
            ReactionUpdate.Action.REMOVED -> emit("reaction", ReactionEvent(chatId, messageId, update.emoji, from, "removed"))
            ReactionUpdate.Action.BOOSTED -> tracker.boosted(chatId, update)?.let { (amount, total) ->
                emit("boost", BoostEvent(chatId, messageId, update.emoji, from, Usd(amount), Usd(total)))
            }
            ReactionUpdate.Action.UNKNOWN -> Unit
        }
    }

    /** The bot's messages to reseed once the reopened stream delivers its first event. */
    private var pendingReseed: List<Triple<String, Long, Set<String>>>? = null

    /**
     * The stream dropped: forget boost totals now, before the reopened stream delivers anything.
     * The reseed waits for [streamOpened], because a GetReactors snapshot taken while the stream is
     * down could miss a boost made before the stream is back and overstate the next one.
     */
    fun disconnected() {
        pendingReseed = tracker.reset()
    }

    /** The stream delivered an event, so it is open: reload totals for the bot's own messages. */
    fun streamOpened() {
        val messages = pendingReseed ?: return
        pendingReseed = null
        scope.launch {
            var lookups = 0
            for ((chatId, messageId, emojis) in messages.asReversed()) {
                for (emoji in emojis) {
                    if (lookups++ >= MAX_RESEED_LOOKUPS) return@launch
                    val reactors = runCatching { allReactors(Id(idBytes(chatId, "chat")), messageId, emoji) }.getOrNull() ?: continue
                    tracker.reseed(chatId, messageId, emoji, reactors)
                }
            }
        }
    }

    private suspend fun allReactors(chat: Id, messageId: Long, emoji: String) = buildList {
        var token: Id? = null
        repeat(10) {
            val page = messaging.getReactors(owner, chat, messageId, emoji, QueryOptions(limit = 100, token = token))
            addAll(page.reactors)
            token = page.pagingToken
            if (!page.hasMore || token == null) return@buildList
        }
    }

    suspend fun createPrivateGroup(name: String): Chat {
        val chatId = calls.startPrivateGroup(owner, name, Random.nextBytes(16))
        val groupKey = groupKeys.newGroupKey()
        val envelope = groupKeys.wrap(cipherKeyPair, owner.publicKeyBytes, chatId.bytes, groupKey)
        val response = flipcash.unary(SET_KEY_ENVELOPE, KeyEnvelopeRequests.setKeyEnvelopeRequest(owner, chatId.bytes, envelope))
        val result = KeyEnvelopeResponses.decodeSetKeyEnvelopeResponse(response)
        if (result != SetKeyEnvelopeResult.OK) throw BotCallException("SetKeyEnvelope", result.name)
        chatKeys[hex(chatId.bytes)] = groupKey
        return chatFor(hex(chatId.bytes))
    }

    suspend fun openChat(chatId: String): Chat {
        groupKey(Id(idBytes(chatId, "chatId")))
            ?: throw IllegalArgumentException("the bot has no key for chat $chatId: it can post only in groups it created")
        return chatFor(chatId)
    }

    fun chatFor(chatId: String): Chat = Chat(chatId).also { states.set(it, this) }

    suspend fun post(chatId: String, text: String): PostedMessage {
        val chat = Id(idBytes(chatId, "chat id"))
        val key = groupKey(chat) ?: throw IllegalStateException("the bot has no key for chat $chatId")
        val sealed = crypto.sealGroup(MessageContent.Text(text), key, chat.bytes, userId.bytes)
        val messageId = calls.sendMessage(owner, chat, sealed, Random.nextBytes(16))
        tracker.posted(chatId, messageId)
        return PostedMessage(messageId.toString(), chatId)
    }

    fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        flipcash.close()
        ocp.close()
    }
}

internal val states = WeakMap<Any, BotState>()

private fun stateOf(owner: Any): BotState = states.get(owner) ?: throw IllegalStateException("not a connected bot")

/**
 * A connected bot, from [connect]. Listen with [on]; pay with [send] or [sendMany], which the
 * policy gates; [close] when done.
 */
@JsExport
class Bot internal constructor() {
    /** Declare what may lead to a payment: `bot.triggers.register("game-result")`. */
    val triggers: Triggers = Triggers()

    val chats: Chats = Chats()

    /** The bot's own user id. */
    val userId: String get() = stateOf(this).userIdHex

    /** Adds [handler] for [event]: message, reaction, boost, payment, refused or error. */
    fun on(event: String, handler: dynamic): Bot {
        checkListener(event, handler)
        stateOf(this).listeners.getOrPut(event) { mutableListOf() }.add(handler)
        return this
    }

    /** Removes a [handler] added with [on]. */
    fun off(event: String, handler: dynamic): Bot {
        checkListener(event, handler)
        stateOf(this).listeners[event]?.remove(handler)
        return this
    }

    /** Pays one user, if the policy allows. Resolves to the result; a refusal also emits `refused`. */
    fun send(payment: dynamic): Promise<SendResult> {
        val state = stateOf(this)
        val request = PaymentRequest.from(payment, "send()")
        return state.scope.promise { state.payments.send(listOf(request)).single() }
    }

    /**
     * Pays up to 10 users in one chat with one intent, so all are paid or none are. The policy checks
     * the whole batch first: one payment it refuses refuses every one.
     */
    fun sendMany(payments: dynamic): Promise<Array<SendResult>> {
        val state = stateOf(this)
        require(js("Array").isArray(payments) as Boolean) { "sendMany() takes an array of payments" }
        val list = (payments as Array<dynamic>).mapIndexed { i, p -> PaymentRequest.from(p, "sendMany()[$i]") }
        return state.scope.promise { state.payments.send(list).toTypedArray() }
    }

    /** Stops the event stream and closes the connections. */
    fun close() {
        stateOf(this).close()
    }

    override fun toString(): String = "Bot(${stateOf(this).botName})"

    private fun checkListener(event: String, handler: dynamic) {
        require(event in EVENT_NAMES) { "unknown event \"$event\"; events are ${EVENT_NAMES.joinToString()}" }
        require(jsTypeOf(handler) == "function") { "the $event handler must be a function" }
    }
}

/** Chats the bot opens or posts in. */
@JsExport
class Chats internal constructor() {
    /** Creates a private group with the bot as its only member, and sets the bot's key for it. */
    fun create(options: dynamic): Promise<Chat> {
        val state = stateOf(this)
        require(options != null && jsTypeOf(options) == "object") { "chats.create() takes { name, private: true }" }
        val unknown = objectKeys(options).filterNot { it in setOf("name", "private") }
        require(unknown.isEmpty()) { "chats.create() has no option ${unknown.joinToString()}" }
        val name: dynamic = options.name
        require(jsTypeOf(name) == "string" && (name as String).isNotBlank() && name.length <= 64) { "chats.create() needs a name of 1 to 64 characters" }
        require(options.private == true) { "chats.create() makes private groups only: pass private: true" }
        return state.scope.promise { state.createPrivateGroup(name as String) }
    }

    /** A group the bot created earlier, by id, to post in. */
    fun open(chatId: String): Promise<Chat> {
        val state = stateOf(this)
        return state.scope.promise { state.openChat(chatId) }
    }
}

/** A private group the bot created. */
@JsExport
class Chat internal constructor(val id: String) {
    /** Posts [text], sealed with the group's key. Resolves to the new message's id. */
    fun post(text: String): Promise<PostedMessage> {
        val state = stateOf(this)
        require(jsTypeOf(text) == "string" && text.isNotEmpty()) { "post() takes non-empty text" }
        return state.scope.promise { state.post(id, text) }
    }

    override fun toString(): String = "Chat($id)"
}

@JsExport
class PostedMessage internal constructor(val id: String, val chatId: String)
