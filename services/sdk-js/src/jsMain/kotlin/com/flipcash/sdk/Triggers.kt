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

    /** A reference to one occurrence of this trigger, such as the round or message that caused the payment. */
    fun from(source: dynamic): TriggerRef {
        val id: dynamic = if (source == null || source == undefined) null else source.id
        val text = when (jsTypeOf(id)) {
            "string" -> id.unsafeCast<String>()
            "number" -> id.toString()
            else -> null
        }
        require(!text.isNullOrBlank()) { "trigger.from() takes { id } with a non-empty string or number id" }
        return TriggerRef(name, text).also { owner.issued.add(it) }
    }
}

@JsExport
class TriggerRef internal constructor(val name: String, val id: String) {
    override fun toString(): String = "TriggerRef($name:$id)"
}
