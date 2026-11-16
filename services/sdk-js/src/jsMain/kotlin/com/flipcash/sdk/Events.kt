package com.flipcash.sdk

/** A user in an event. [userId] is the id `bot.send({ to })` takes. */
@JsExport
class User internal constructor(val userId: String) {
    override fun toString(): String = "User($userId)"
}

/** `message`: a text message in a chat the bot is in. */
@JsExport
class MessageEvent internal constructor(
    val chatId: String,
    val id: String,
    val from: User?,
    val text: String,
    /** True when the message was edited; [text] is the new text. */
    val edited: Boolean,
)

/** `reaction`: someone added or removed an emoji reaction. */
@JsExport
class ReactionEvent internal constructor(
    val chatId: String,
    val messageId: String,
    val emoji: String,
    val from: User,
    /** `"added"` or `"removed"`. */
    val action: String,
)

/**
 * `boost`: someone paid to boost a reaction. [amount] is what this boost paid; [total] is what
 * [from] has paid on this emoji so far. Reported only when the SDK knows the earlier total, so
 * [amount] is never a guess (see the README on reconnects).
 */
@JsExport
class BoostEvent internal constructor(
    val chatId: String,
    val messageId: String,
    val emoji: String,
    val from: User,
    val amount: Usd,
    val total: Usd,
)

/** One receiver of a [PaymentEvent]. */
@JsExport
class PaymentPart internal constructor(
    val to: User,
    /** In USD; null when the payment was in a currency other than USDF. */
    val amount: Usd?,
    val nativeAmount: Double,
)

/** `payment`: a cash message, a payment someone made in a chat the bot is in. */
@JsExport
class PaymentEvent internal constructor(
    val chatId: String,
    val messageId: String,
    /** The payment's intent id, base58. */
    val intentId: String,
    val from: User?,
    /** The receivers. One for a payment to one person; empty when the message names none. */
    val to: Array<PaymentPart>,
    /** The whole payment in USD; null when it was in a currency other than USDF. */
    val amount: Usd?,
    /** The whole payment in [currency], as the payer entered it. */
    val nativeAmount: Double,
    val currency: String,
)

/** `error`: the event stream stopped for good, or a handler threw. The bot keeps running after a handler error. */
@JsExport
class ErrorEvent internal constructor(
    val message: String,
    /** True when the event stream stopped and no more events will arrive. */
    val fatal: Boolean,
)

internal fun hex(bytes: ByteArray): String =
    bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** Parses an id string from an event; throws naming [field] when it isn't one. */
internal fun idBytes(value: String, field: String): ByteArray {
    require(value.length % 2 == 0 && value.length in 2..128 && value.all { it in '0'..'9' || it in 'a'..'f' }) {
        "$field is not an id from this SDK"
    }
    return ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
