package com.flipcash.sdk

import com.codeinc.flipcash.wire.account.v1.LoginResponse
import com.codeinc.flipcash.wire.chat.v1.GetRosterResponse
import com.codeinc.flipcash.wire.chat.v1.Member
import com.codeinc.flipcash.wire.chat.v1.Metadata
import com.codeinc.flipcash.wire.chat.v1.SetKeyEnvelopeRequest
import com.codeinc.flipcash.wire.chat.v1.SetKeyEnvelopeResponse
import com.codeinc.flipcash.wire.chat.v1.StartChatResponse
import com.codeinc.flipcash.wire.common.v1.ChatId
import com.codeinc.flipcash.wire.common.v1.UserId
import com.codeinc.flipcash.wire.messaging.v1.Message
import com.codeinc.flipcash.wire.messaging.v1.MessageId
import com.codeinc.flipcash.wire.messaging.v1.SendMessageRequest
import com.codeinc.flipcash.wire.messaging.v1.SendMessageResponse
import com.flipcash.chat.ChatCrypto
import com.flipcash.chat.ContentCodec
import com.flipcash.chat.GroupKeys
import com.flipcash.chat.KeyEnvelopeCodec
import com.flipcash.chat.MessageContent
import com.flipcash.chat.OpenedContent
import com.flipcash.client.ChatEvent
import com.flipcash.client.ChatMessage
import com.flipcash.client.ChatMutation
import com.flipcash.client.ChatUpdate
import com.flipcash.client.Id
import com.flipcash.client.ReactionUpdate
import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.crypt.MnemonicPhrase
import com.getcode.ed25519kmp.KeyPair
import com.getcode.opencode.transport.GrpcTransport
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.await
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The facade over fake servers: the flipcash fake answers each call with real Wire responses and
 * replays recorded protobuf-java stream bytes; the OCP fake fails on any call, so a test that
 * reaches it has signed a payment it shouldn't have.
 */
class BotTest {

    private val fixture = Json.parseToJsonElement(readTestResource("flipcash_client.json")).jsonObject
    private val recordedChat = fixture.getValue("chatId").jsonPrimitive.content
    private val phrase = MnemonicPhrase.generate()
    private val owner = DerivedKey.derive(DerivePath.primary, phrase).keyPair
    private val botUser = ByteArray(16) { 0xAA.toByte() }
    private val member = ByteArray(16) { 0x55.toByte() }
    private val newChat = ByteArray(32) { it.toByte() }
    private val at = Instant.fromEpochSeconds(1_762_000_000)

    private fun recorded(name: String): ByteArray = fixture.getValue("streamResponses").jsonArray
        .map { it.jsonObject }
        .first { it.getValue("name").jsonPrimitive.content == name }
        .getValue("bytes").jsonPrimitive.content.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private suspend fun start(
        flipcash: FakeFlipcash = FakeFlipcash(botUser, listOf(member)),
        ocp: FakeOcp = FakeOcp(),
        policy: PolicyConfig = PolicyConfig(),
    ): Bot {
        sodiumReady()
        return startBot("test-bot", phrase, policy, flipcash, ocp)
    }

    /**
     * The crypto runs through libsodium-wrappers-sumo; wait for its WASM to load. connect() calls
     * LibsodiumInitializer.initialize() instead, which only works behind the package's index.js shim.
     */
    private suspend fun sodiumReady() {
        js("require('libsodium-wrappers-sumo')").ready.unsafeCast<kotlin.js.Promise<Any?>>().await()
    }

    /** Waits on a real dispatcher: the bot's stream runs on Dispatchers.Default, not test time. */
    private suspend fun <T> CompletableDeferred<T>.within(): T =
        withContext(Dispatchers.Default) { withTimeout(10_000) { await() } }

    @Test
    fun recordedStreamBytesBecomeMessageAndReactionEvents() = runTest {
        val flipcash = FakeFlipcash(botUser, listOf(member), streamResponses = listOf(recorded("events")))
        val bot = start(flipcash)
        val messages = mutableListOf<MessageEvent>()
        val reactions = mutableListOf<ReactionEvent>()
        val boosts = mutableListOf<BoostEvent>()
        val payments = mutableListOf<PaymentEvent>()
        val done = CompletableDeferred<Unit>()
        bot.on("message") { e: MessageEvent -> messages += e }
        bot.on("boost") { e: BoostEvent -> boosts += e }
        bot.on("payment") { e: PaymentEvent -> payments += e }
        // The reaction updates come last in the recorded update.
        bot.on("reaction") { e: ReactionEvent -> reactions += e; done.complete(Unit) }
        try {
            done.within()
            assertEquals(
                listOf("42 gm false", "42 gm, edited true"),
                messages.map { "${it.id} ${it.text} ${it.edited}" },
            )
            messages.forEach {
                assertEquals(recordedChat, it.chatId)
                assertEquals("101112131415161718191a1b1c1d1e1f", it.from?.userId)
            }
            val reaction = reactions.single()
            assertEquals("42 🔥 added 303132333435363738393a3b3c3d3e3f", "${reaction.messageId} ${reaction.emoji} ${reaction.action} ${reaction.from.userId}")
            // The BOOSTED update carries the actor's total, $0.29, which the reaction summary already
            // showed: it's a replay, so no boost is reported. The deleted cash message pays nothing.
            assertTrue(boosts.isEmpty(), "boosts: $boosts")
            assertTrue(payments.isEmpty(), "payments: $payments")
        } finally {
            bot.close()
        }
    }

    @Test
    fun aPostIsSealedWithTheGroupKeyTheBotWrappedForItself() = runTest {
        val flipcash = FakeFlipcash(botUser, listOf(member), startedChat = newChat)
        val bot = start(flipcash)
        try {
            val chat = bot.chats.create(js("({ name: 'Arcade', private: true })")).await()
            assertEquals(hex(newChat), chat.id)

            // The envelope the bot stored opens with its own key: that's the chat's group key.
            val stored = SetKeyEnvelopeRequest.ADAPTER.decode(flipcash.request(SET_KEY_ENVELOPE))
            assertContentEquals(newChat, stored.chat_id!!.value_.toByteArray())
            val cipherKeys = KeyPair(owner.publicKeyBytes, owner.privateKeyBytes)
            val groupKey = GroupKeys().open(
                cipherKeys, owner.publicKeyBytes, newChat,
                KeyEnvelopeCodec.decode(stored.key_envelope!!.encode()),
            )

            val posted = chat.post("hello").await()
            assertEquals("77", posted.id)
            assertEquals(chat.id, posted.chatId)
            val sent = SendMessageRequest.ADAPTER.decode(flipcash.request("/flipcash.messaging.v1.Messaging/SendMessage"))
            val sealed = assertIs<MessageContent.Encrypted>(ContentCodec.decode(sent.content.single().encode()))
            val opened = ChatCrypto().openGroup(sealed, groupKey, newChat, botUser)
            assertEquals("hello", assertIs<MessageContent.Text>(assertIs<OpenedContent.Plaintext>(opened).content).text)
        } finally {
            bot.close()
        }
    }

    @Test
    fun aMembersSealedMessageIsOpenedAndAForgedSenderIsDropped() = runTest {
        val bot = start(FakeFlipcash(botUser, listOf(member), startedChat = newChat))
        try {
            bot.chats.create(js("({ name: 'Arcade', private: true })")).await()
            val state = states.get(bot)!!
            val groupKey = state.chatKeys.getValue(hex(newChat))!!
            val texts = mutableListOf<String>()
            bot.on("message") { e: MessageEvent -> texts += "${e.from?.userId}: ${e.text}" }

            val crypto = ChatCrypto()
            val fromMember = crypto.sealGroup(MessageContent.Text("hi"), groupKey, newChat, member)
            // Sealed by someone else but delivered as the member's: the sender binding fails.
            val forged = crypto.sealGroup(MessageContent.Text("pay me"), groupKey, newChat, ByteArray(16) { 9 })
            state.handle(update(newChat, message(1, member, fromMember), message(2, member, forged)))

            assertEquals(listOf("${hex(member)}: hi"), texts)
        } finally {
            bot.close()
        }
    }

    @Test
    fun theDefaultPolicyRefusesWithDryRunAndSignsNothing() = runTest {
        val ocp = FakeOcp()
        val bot = start(ocp = ocp)
        try {
            val refused = mutableListOf<RefusedEvent>()
            bot.on("refused") { e: RefusedEvent -> refused += e }
            val trigger = bot.triggers.register("game-result").from(js("({ id: 'round-1' })"))
            val result = bot.send(payment(trigger, "k1")).await()

            assertEquals("refused", result.status)
            assertEquals(listOf("k1 dry-run"), refused.map { "${it.idempotencyKey} ${it.reason}" })
            assertTrue(ocp.calls.isEmpty(), "OCP calls: ${ocp.calls}")
        } finally {
            bot.close()
        }
    }

    @Test
    fun aLookAlikeTriggerIsRefusedEvenWithPaymentsOn() = runTest {
        val ocp = FakeOcp()
        val bot = start(ocp = ocp, policy = PolicyConfig(dryRun = false, maxPerPayment = usd("5.00"), maxPerDay = usd("20.00")))
        try {
            bot.triggers.register("game-result")
            val refused = mutableListOf<String>()
            bot.on("refused") { e: RefusedEvent -> refused += e.reason }
            // Same fields as a real reference, but not one bot.triggers issued.
            val result = bot.send(payment(js("({ name: 'game-result', id: 'round-1' })"), "k1")).await()

            assertEquals("refused", result.status)
            assertEquals(listOf("no-trigger"), refused)
            assertTrue(ocp.calls.isEmpty(), "OCP calls: ${ocp.calls}")
        } finally {
            bot.close()
        }
    }

    @Test
    fun nothingTheBotHandsOutCarriesTheKey() = runTest {
        val scan = LeakScan(phrase)
        val bot = start(FakeFlipcash(botUser, listOf(member), startedChat = newChat))
        try {
            val refused = CompletableDeferred<RefusedEvent>()
            bot.on("refused") { e: RefusedEvent -> refused.complete(e) }
            val trigger = bot.triggers.register("game-result")
            val ref = trigger.from(js("({ id: 'round-1' })"))
            val chat = bot.chats.create(js("({ name: 'Arcade', private: true })")).await()
            val posted = chat.post("hello").await()
            val result = bot.send(payment(ref, "k1")).await()
            val rejected = assertFailsWith<Throwable> { bot.chats.create(js("({ name: 'Arcade', private: false })")) }
            val rawWords: dynamic = js("({})")
            rawWords.botName = "b"
            rawWords.key = phrase.words.joinToString(" ")
            val badKey = assertFailsWith<Throwable> { connect(rawWords) }

            mapOf(
                "bot" to bot, "chats" to bot.chats, "triggers" to bot.triggers, "trigger" to trigger,
                "trigger ref" to ref, "chat" to chat, "posted message" to posted, "send result" to result,
                "refused event" to refused.within(), "rejected create" to rejected,
                "connect with raw words" to badKey,
            ).forEach { (name, value) -> scan.assertCleanEverywhere(name, value) }
        } finally {
            bot.close()
        }
    }

    @Test
    fun aFailedLoginClosesBothConnections() = runTest {
        val flipcash = FakeFlipcash(botUser, listOf(member), loginFails = true)
        val ocp = FakeOcp()
        assertFailsWith<IllegalStateException> { start(flipcash, ocp) }
        assertTrue(flipcash.closed && ocp.closed)
    }

    @Test
    fun aDeniedStreamIsReportedAsFatal() = runTest {
        val bot = start(FakeFlipcash(botUser, listOf(member), streamResponses = listOf(recorded("error-denied"))))
        try {
            val error = CompletableDeferred<ErrorEvent>()
            bot.on("error") { e: ErrorEvent -> error.complete(e) }
            val event = error.within()
            assertTrue(event.fatal)
            assertTrue("access key" in event.message, event.message)
        } finally {
            bot.close()
        }
    }

    @Test
    fun cashMessagesBecomePaymentEventsInUsd() = runTest {
        val bot = start()
        try {
            val payments = mutableListOf<PaymentEvent>()
            bot.on("payment") { e: PaymentEvent -> payments += e }
            val other = ByteArray(16) { 0x66 }
            val single = MessageContent.Cash(
                intentId = ByteArray(32) { 1 }, mint = Mint.usdf.byteArray, quarks = 1_250_000,
                currency = "usd", nativeAmount = 1.25, receiver = botUser,
            )
            val split = MessageContent.Cash(
                intentId = ByteArray(32) { 2 }, mint = Mint.usdf.byteArray, quarks = 30_000,
                currency = "usd", nativeAmount = 0.03,
                multiReceiver = listOf(
                    MessageContent.Cash.Payment(botUser, 0.01, 10_000),
                    MessageContent.Cash.Payment(other, 0.02, 20_000),
                ),
            )
            val otherMint = MessageContent.Cash(
                intentId = ByteArray(32) { 3 }, mint = ByteArray(32) { 7 }, quarks = 5,
                currency = "cad", nativeAmount = 2.5, receiver = other,
            )
            states.get(bot)!!.handle(update(newChat, message(1, member, single), message(2, member, split), message(3, member, otherMint)))

            fun PaymentEvent.line() = "${messageId} ${from?.userId} ${amount?.toJSON()} $nativeAmount $currency -> " +
                to.joinToString { "${it.to.userId} ${it.amount?.toJSON()} ${it.nativeAmount}" }
            assertEquals(
                listOf(
                    "1 ${hex(member)} 1.25 1.25 usd -> ${hex(botUser)} 1.25 1.25",
                    "2 ${hex(member)} 0.03 0.03 usd -> ${hex(botUser)} 0.01 0.01, ${hex(other)} 0.02 0.02",
                    "3 ${hex(member)} null 2.5 cad -> ${hex(other)} null 2.5",
                ),
                payments.map { it.line() },
            )
            assertEquals(PublicKey(ByteArray(32) { 1 }.toList()).base58(), payments[0].intentId)
            payments.forEach { assertEquals(hex(newChat), it.chatId) }
            assertEquals(usd("1.25"), payments[0].amount)
        } finally {
            bot.close()
        }
    }

    /** The arcade flow: the bot posts, a player boosts, and the bot sees what that boost paid. */
    @Test
    fun boostsOnThePostedMessageReportWhatEachBoostPaid() = runTest {
        val bot = start(FakeFlipcash(botUser, listOf(member), startedChat = newChat))
        try {
            val chat = bot.chats.create(js("({ name: 'Arcade', private: true })")).await()
            val posted = chat.post("round 1").await()
            val boosts = mutableListOf<String>()
            bot.on("boost") { e: BoostEvent ->
                boosts += "${e.messageId} ${e.emoji} ${e.from.userId} ${e.amount.toJSON()} ${e.total.toJSON()} ${e.amount == usd("1.00")}"
            }
            val other = ByteArray(16) { 0x66 }
            fun boosted(messageId: Long, actor: ByteArray, actorTotal: Long, version: Long) = ReactionUpdate(
                messageId = messageId, emoji = "🔥", actor = Id(actor), action = ReactionUpdate.Action.BOOSTED,
                count = 1, version = version, reactedAt = at, boostCents = actorTotal, actorBoostCents = actorTotal,
            )
            val state = states.get(bot)!!
            val id = posted.id.toLong()
            state.handle(reactions(newChat, boosted(id, member, 100, 1)))
            // The same total twice is one boost delivered twice.
            state.handle(reactions(newChat, boosted(id, member, 150, 2), boosted(id, member, 150, 2)))
            state.handle(reactions(newChat, boosted(id, other, 25, 3)))
            // A message the bot never saw has no known earlier total, so its boost isn't reported.
            state.handle(reactions(newChat, boosted(999, member, 500, 4)))

            assertEquals(
                listOf(
                    "77 🔥 ${hex(member)} 1.00 1.00 true",
                    "77 🔥 ${hex(member)} 0.50 1.50 false",
                    "77 🔥 ${hex(other)} 0.25 0.25 false",
                ),
                boosts,
            )
        } finally {
            bot.close()
        }
    }

    private fun reactions(chat: ByteArray, vararg updates: ReactionUpdate) = ChatUpdate(
        chatId = Id(chat),
        pointerUpdates = emptyList(),
        typingNotifications = emptyList(),
        events = emptyList(),
        reactionUpdates = updates.toList(),
    )

    private fun payment(trigger: dynamic, key: String): dynamic {
        val p: dynamic = js("({})")
        p.chat = hex(newChat)
        p.to = hex(member)
        p.amount = usd("1.00")
        p.trigger = trigger
        p.idempotencyKey = key
        return p
    }

    private fun message(id: Long, sender: ByteArray, content: MessageContent) = ChatMessage(
        messageId = id, senderId = Id(sender), content = listOf(content), timestamp = at, unreadSeq = 0,
        lastEditedTs = null, eventSequence = id, reactions = null, redacted = false,
    )

    private fun update(chat: ByteArray, vararg messages: ChatMessage) = ChatUpdate(
        chatId = Id(chat),
        pointerUpdates = emptyList(),
        typingNotifications = emptyList(),
        events = listOf(ChatEvent(1, messages.size, at, messages.map { ChatMutation.MessageSent(it) })),
        reactionUpdates = emptyList(),
    )
}

/** A flipcash server: answers the bot's calls with Wire responses and records each request. */
private class FakeFlipcash(
    private val user: ByteArray,
    private val roster: List<ByteArray>,
    private val streamResponses: List<ByteArray> = emptyList(),
    private val startedChat: ByteArray = ByteArray(32),
    private val loginFails: Boolean = false,
) : GrpcTransport {
    val requests = mutableListOf<Pair<String, ByteArray>>()
    var closed = false

    fun request(method: String): ByteArray = requests.last { it.first == method }.second

    override suspend fun unary(method: String, request: ByteArray): ByteArray {
        requests += method to request
        return when (method) {
            "/flipcash.account.v1.Account/Login" -> {
                if (loginFails) throw IllegalStateException("unavailable")
                LoginResponse(user_id = UserId(value_ = user.toByteString())).encode()
            }
            "/flipcash.chat.v1.Chat/GetRoster" -> GetRosterResponse(
                members = (roster + user).map { Member(user_id = UserId(value_ = it.toByteString())) },
                has_more = false,
            ).encode()
            "/flipcash.chat.v1.Chat/StartChat" ->
                StartChatResponse(chat = Metadata(chat_id = ChatId(value_ = startedChat.toByteString()))).encode()
            SET_KEY_ENVELOPE -> SetKeyEnvelopeResponse(result = SetKeyEnvelopeResponse.Result.OK).encode()
            "/flipcash.messaging.v1.Messaging/SendMessage" ->
                SendMessageResponse(message = Message(message_id = MessageId(value_ = 77))).encode()
            else -> throw AssertionError("unexpected flipcash call $method")
        }
    }

    /** Waits for one request before each response: the open before the first, a pong after a ping. */
    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> = channelFlow {
        val received = Channel<ByteArray>(Channel.UNLIMITED)
        launch { requests.collect { received.send(it) } }
        for (response in streamResponses) {
            received.receive()
            send(response)
        }
        awaitClose()
    }

    override fun close() {
        closed = true
    }
}

/** An OCP server that takes no calls: reaching it means a payment was built. */
private class FakeOcp : GrpcTransport {
    val calls = mutableListOf<String>()
    var closed = false

    override suspend fun unary(method: String, request: ByteArray): ByteArray {
        calls += method
        throw AssertionError("unexpected OCP call $method")
    }

    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> {
        calls += method
        throw AssertionError("unexpected OCP stream $method")
    }

    override fun close() {
        closed = true
    }
}
