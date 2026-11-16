package com.flipcash.sdk

import com.flipcash.client.Backoff
import com.flipcash.client.BotCalls
import com.flipcash.client.EventStreamClient
import com.flipcash.client.EventStreamDeniedException
import com.flipcash.client.Id
import com.flipcash.client.StreamEvent
import com.flipcash.client.reconnectingEvents
import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.crypt.MnemonicPhrase
import com.getcode.opencode.client.CurrencyClient
import com.getcode.opencode.client.TransactionClient
import com.getcode.opencode.transport.GrpcTransport
import com.getcode.opencode.transport.NodeGrpcTransport
import com.ionspin.kotlin.crypto.LibsodiumInitializer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.promise
import kotlin.js.Date
import kotlin.js.Promise

internal const val FLIPCASH_HOST = "fc-v2.api.flipcash-infra.net"
internal const val OCP_HOST = "ocp-v2.api.flipcash-infra.net"

private val BOT_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9 ._-]{0,47}""")

/** A roster larger than this many pages (100 members each) is refused rather than read in full. */
private const val MAX_ROSTER_PAGES = 20

/**
 * Connects a bot: `connect({ botName, key: keyFromEnv("FLIPCASH_ACCESS_KEY"), policy })`.
 *
 * [botName] goes in the user agent of every call, as `Flipcash/Bot/<botName>`. `key` must come from
 * [keyFromEnv] or [keyFromFile]. `policy` is optional and defaults to a dry run; see the README for
 * its fields. Connecting logs in and opens the event stream; it signs no payment.
 */
@JsExport
fun connect(options: dynamic): Promise<Bot> {
    // Like every SDK call, bad arguments throw here; only the network work rejects the promise.
    require(options != null && jsTypeOf(options) == "object") { "connect() takes { botName, key, policy }" }
    val unknown = objectKeys(options).filterNot { it in setOf("botName", "key", "policy") }
    require(unknown.isEmpty()) { "connect() has no option ${unknown.joinToString()}" }
    val botName = botNameOf(options.botName)
    val phrase = phraseOf(options.key)
    val policy = PolicyConfig.from(options.policy)
    val userAgent = "Flipcash/Bot/$botName"
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    return GlobalScope.promise {
        // chat-cipher's first call starts libsodium without waiting; Node loads it asynchronously.
        LibsodiumInitializer.initialize()
        startBot(
            botName = botName,
            phrase = phrase,
            policy = policy,
            flipcash = NodeGrpcTransport(FLIPCASH_HOST, userAgent = userAgent),
            ocp = NodeGrpcTransport(OCP_HOST, userAgent = userAgent),
        )
    }
}

internal fun botNameOf(value: dynamic): String {
    require(jsTypeOf(value) == "string") { "connect() needs a botName: it names the bot in every call's user agent" }
    val name = value as String
    require(BOT_NAME.matches(name)) {
        "botName must be 1 to 48 letters, digits, spaces, dots, dashes or underscores, starting with a letter or digit"
    }
    return name
}

/**
 * Builds a connected [Bot] over [flipcash] and [ocp]. [connect] passes Node transports; tests pass
 * fakes. Logs in to learn the bot's user id, then starts the event stream in the bot's scope.
 */
internal suspend fun startBot(
    botName: String,
    phrase: MnemonicPhrase,
    policy: PolicyConfig,
    flipcash: GrpcTransport,
    ocp: GrpcTransport,
    now: () -> Double = { Date.now() },
    backoff: Backoff = Backoff(),
): Bot {
    val authority = DerivedKey.derive(DerivePath.primary, phrase)
    val calls = BotCalls(flipcash)
    val userId = try {
        calls.login(authority.keyPair)
    } catch (e: Throwable) {
        flipcash.close()
        ocp.close()
        throw e
    }

    lateinit var state: BotState
    val failures = CoroutineExceptionHandler { _, error ->
        state.emit("error", ErrorEvent("event handling failed: ${error.message ?: error::class.simpleName}", fatal = false))
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + failures)
    state = BotState(botName, authority, userId, flipcash, ocp, scope, now)

    val bot = Bot()
    states.set(bot, state)
    states.set(bot.chats, state)
    state.payments = Payments(
        config = policy,
        triggers = bot.triggers,
        roster = ChatRoster { chatId -> state.members(chatId) },
        submitter = OcpPaymentSubmitter(authority, calls, CurrencyClient(ocp), TransactionClient(ocp)),
        now = now,
        onRefused = { state.emit("refused", it) },
    )
    state.events = scope.launch { state.collectEvents(backoff) }
    return bot
}

/** Every member of [chatId] but the bot, as user ids in hex. */
private suspend fun BotState.members(chatId: String): Set<String> {
    val chat = Id(idBytes(chatId, "chat"))
    val members = mutableSetOf<String>()
    var token: Id? = null
    repeat(MAX_ROSTER_PAGES) {
        val page = calls.getRoster(owner, chat, token)
        page.members.forEach { members += hex(it.bytes) }
        token = page.pagingToken
        if (!page.hasMore || token == null) return members - userIdHex
    }
    throw IllegalStateException("chat $chatId has more than ${MAX_ROSTER_PAGES * 100} members")
}

private suspend fun BotState.collectEvents(backoff: Backoff) {
    try {
        EventStreamClient(flipcash)
            .reconnectingEvents(owner, backoff, onRetry = { _, _, _ -> disconnected() })
            .collect { event ->
                streamOpened()
                if (event is StreamEvent.ChatUpdates) event.updates.forEach { handle(it) }
            }
        if (!closed) emit("error", ErrorEvent("the event stream ended", fatal = true))
    } catch (e: CancellationException) {
        throw e
    } catch (e: EventStreamDeniedException) {
        emit("error", ErrorEvent("the server refused the event stream: check the access key", fatal = true))
    } catch (e: Throwable) {
        emit("error", ErrorEvent("the event stream failed: ${e.message ?: e::class.simpleName}", fatal = true))
    }
}
