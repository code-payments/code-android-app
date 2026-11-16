package com.flipcash.sdk

import com.flipcash.client.ChatMessage
import com.flipcash.client.Reactor
import com.flipcash.client.ReactionUpdate

/**
 * Turns BOOSTED updates into amounts. The server sends only running totals (`actor_boost_usd`, the
 * actor's total on the emoji), so a boost's amount is the new total minus the one before it. When
 * the earlier total isn't known the update is recorded and not reported: a guessed amount could
 * let a bot count a $1 entry that paid nothing new.
 *
 * An earlier total is known when the SDK saw the actor in a reaction summary or reactor list, or
 * saw the message with no reactions (posted by the bot, or arriving on the stream) and has watched
 * it since. A total no higher than the known one is a replay and is dropped. After a reconnect
 * nothing is known, since updates in the gap are not replayed; the bot's own messages are
 * reseeded from GetReactors for the emojis seen on them.
 */
internal class BoostTracker(private val maxMessages: Int = 500) {

    private class Message(val botPosted: Boolean) {
        /** No reactions when first seen, and watched without a gap since. */
        var allZero = false

        /** Emojis whose whole reactor list is known, so an unlisted actor has paid nothing. */
        val complete = mutableSetOf<String>()

        /** Known totals in cents, by `emoji\u0000actor`. */
        val totals = mutableMapOf<String, Long>()

        val emojis = mutableSetOf<String>()
    }

    private val messages = LinkedHashMap<String, Message>()

    /** The bot posted [messageId]; it has no reactions yet. */
    fun posted(chatId: String, messageId: Long) {
        put(chatId, messageId, Message(botPosted = true).apply { allZero = true })
    }

    /** [message] arrived on the stream (sent or edited); its reaction summary seeds the totals. */
    fun seen(chatId: String, message: ChatMessage) {
        val state = messages[key(chatId, message.messageId)]
            ?: Message(botPosted = false).also { put(chatId, message.messageId, it) }
        val reactions = message.reactions?.reactions.orEmpty()
        if (reactions.isEmpty()) {
            // A message seen with no reactions has none to account for, unless it was known with some.
            if (state.totals.isEmpty() && state.complete.isEmpty()) state.allZero = true
            return
        }
        for (reaction in reactions) {
            state.emojis += reaction.emoji
            val listed = (listOfNotNull(reaction.selfReactor) + reaction.sampleReactors).distinctBy { it.userId }
            listed.forEach { record(state, reaction.emoji, hex(it.userId.bytes), it.boostCents) }
            if (reaction.count <= listed.size) state.complete += reaction.emoji
        }
    }

    /** [reactors] is every reactor with [emoji] on [messageId], from GetReactors. */
    fun reseed(chatId: String, messageId: Long, emoji: String, reactors: List<Reactor>) {
        val state = messages[key(chatId, messageId)] ?: return
        reactors.forEach { record(state, emoji, hex(it.userId.bytes), it.boostCents) }
        state.complete += emoji
    }

    /** The boost's (amount, total) in cents, or null when the update isn't reported. */
    fun boosted(chatId: String, update: ReactionUpdate): Pair<Long, Long>? {
        val state = messages[key(chatId, update.messageId)]
            ?: Message(botPosted = false).also { put(chatId, update.messageId, it) }
        state.emojis += update.emoji
        val actor = hex(update.actor.bytes)
        val total = update.actorBoostCents
        val prior = state.totals[slot(update.emoji, actor)]
            ?: if (state.allZero || update.emoji in state.complete) 0L else null
        record(state, update.emoji, actor, total)
        if (prior == null || total <= prior) return null
        return (total - prior) to total
    }

    /**
     * The stream reconnected and missed whatever happened in the gap. Forgets every total, and
     * returns the bot's own messages with the emojis seen on them, to reseed.
     */
    fun reset(): List<Triple<String, Long, Set<String>>> {
        val reseed = messages.filterValues { it.botPosted }.map { (key, state) ->
            val (chatId, messageId) = key.split('\u0000')
            Triple(chatId, messageId.toLong(), state.emojis.toSet())
        }
        messages.clear()
        reseed.forEach { (chatId, messageId, emojis) ->
            put(chatId, messageId, Message(botPosted = true).also { it.emojis += emojis })
        }
        return reseed
    }

    private fun record(state: Message, emoji: String, actor: String, cents: Long) {
        val slot = slot(emoji, actor)
        state.totals[slot] = maxOf(state.totals[slot] ?: 0L, cents)
    }

    private fun put(chatId: String, messageId: Long, state: Message) {
        messages[key(chatId, messageId)] = state
        while (messages.size > maxMessages) messages.remove(messages.keys.first())
    }

    private fun key(chatId: String, messageId: Long) = "$chatId\u0000$messageId"

    private fun slot(emoji: String, actor: String) = "$emoji\u0000$actor"
}
