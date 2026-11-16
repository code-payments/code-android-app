package com.flipcash.sdk

/**
 * `bot.triggers`: the declared reasons a payment may happen. A payment's `trigger` has to be a
 * [TriggerRef] made by [Trigger.from] on this bot; anything else, including a plain object with the
 * same fields, is refused as `no-trigger`.
 */
@JsExport
class Triggers internal constructor() {
    private val names = mutableSetOf<String>()
    internal val issued = WeakSet<TriggerRef>()

    /** Declares [name]. Each name can be registered once per bot. */
    fun register(name: String): Trigger {
        require(jsTypeOf(name) == "string" && name.isNotBlank()) { "triggers.register() takes a non-empty name" }
        require(names.add(name)) { "trigger \"$name\" is already registered" }
        return Trigger(name, this)
    }

    internal fun isIssued(ref: Any?): Boolean = ref != null && issued.has(ref)
}

@JsExport
class Trigger internal constructor(val name: String, private val owner: Triggers) {

    /**
     * A reference to one occurrence of this trigger, such as the round or message that caused the
     * payment. [source] is `{ id }`, or an SDK event, whose `messageId` stands in for the id. When
     * [source] names a `chatId`, as every event does, the reference can pay only members of that chat.
     */
    fun from(source: dynamic): TriggerRef {
        val present = source != null && source != undefined
        val id: dynamic = if (!present) null else source.id ?: source.messageId
        val text = when (jsTypeOf(id)) {
            "string" -> id.unsafeCast<String>()
            "number" -> id.toString()
            else -> null
        }
        require(!text.isNullOrBlank()) { "trigger.from() takes { id } or an event, with a non-empty string or number id" }
        val chat: dynamic = if (!present) null else source.chatId
        val chatId = if (jsTypeOf(chat) == "string" && chat.unsafeCast<String>().isNotBlank()) chat.unsafeCast<String>() else null
        return TriggerRef(name, text, chatId).also { owner.issued.add(it) }
    }
}

@JsExport
class TriggerRef internal constructor(
    val name: String,
    val id: String,
    /** The chat the trigger came from, when its source named one; payments then stay in that chat. */
    internal val chatId: String?,
) {
    override fun toString(): String = "TriggerRef($name:$id)"
}
